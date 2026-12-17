package locallink.transport;

import locallink.core.*;
import locallink.links.Links;
import com.sun.net.httpserver.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Владелец профиля, истории, сетевого приёмника и локального интерфейса команд. */
public final class Node implements AutoCloseable {
    public static final int DEFAULT_PORT = Discovery.DEFAULT_PORT;
    private record Peer(String pin, String name, String host, int port, boolean pending) {
        Map<String,String> fields() {
            return Map.of("pin", pin, "name", name, "host", host, "port", "" + port, "pending", "" + pending);
        }
        static Peer from(Properties p) {
            return new Peer(p.getProperty("pin"), p.getProperty("name"), p.getProperty("host"),
                    Integer.parseInt(p.getProperty("port")), Boolean.parseBoolean(p.getProperty("pending")));
        }
    }

    private final Path root;
    private final Object outbound = new Object();
    private final AtomicLong changes = new AtomicLong();
    private final ExecutorService lanWorkers = Executors.newFixedThreadPool(6);
    private final ExecutorService localWorkers = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final String controlToken = Data.token();
    private final String sessionId = UUID.randomUUID().toString();
    private FileChannel lockChannel;
    private FileLock lock;
    private Identity identity;
    private History history;
    private volatile Peer peer;
    private volatile Discovery.Invite invitation;
    private volatile boolean autoOpen;
    private volatile int hours;
    private String name;
    private int port;
    private InetAddress bind;
    private HttpsServer lan;
    private HttpServer local;
    private Discovery discovery;
    private boolean closed;

    private Node(Path root) { this.root = root; }

    /**
     * Запускает единственный приёмник профиля. Владелец вызывает {@link #close()} при завершении.
     * @param profile папка локальных данных
     * @param name имя устройства или {@code null} для сохранённого имени
     * @param bind адрес локального интерфейса
     * @param port общий порт TCP и UDP, ноль для автоматического выбора
     * @param noOpen отключить автооткрытие ссылок при запуске
     * @return работающий узел
     * @throws Exception при недоступности профиля, ключа или портов
     */
    public static Node start(Path profile, String name, String bind, int port, boolean noOpen) throws Exception {
        Node node = new Node(profile.toAbsolutePath().normalize());
        try {
            node.startup(name, bind, port, noOpen);
            return node;
        } catch (Exception e) {
            node.close();
            if (e instanceof BindException) throw new IOException("Не удалось занять порт " + port
                    + ". Закройте второй приёмник или выберите другой порт через --port.", e);
            throw e;
        }
    }

    private void startup(String suppliedName, String bindAddress, int requestedPort, boolean noOpen) throws Exception {
        Data.privateDirectory(root);
        lockChannel = FileChannel.open(root.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        lock = lockChannel.tryLock();
        if (lock == null) throw new IOException("Приёмник этого профиля уже запущен. CLI работает с ним напрямую.");
        Files.deleteIfExists(root.resolve("control.properties"));
        Path settings = root.resolve("settings.properties");
        Properties config = Files.exists(settings) ? Data.load(settings) : new Properties();
        String fallback = System.getenv().getOrDefault("COMPUTERNAME", System.getenv().getOrDefault("HOSTNAME", "Компьютер"));
        if (suppliedName == null && !config.containsKey("name")) {
            try { fallback = InetAddress.getLocalHost().getHostName(); } catch (UnknownHostException ignored) {}
        }
        name = Data.label(suppliedName == null ? config.getProperty("name", fallback) : suppliedName);
        autoOpen = Boolean.parseBoolean(config.getProperty("autoOpen", "true"));
        hours = hours(config.getProperty("hours", "24"));
        saveConfig();
        if (noOpen) autoOpen = false;
        Path peerFile = root.resolve("peer.properties");
        if (Files.exists(peerFile)) peer = Peer.from(Data.load(peerFile));
        history = new History(root, Clock.systemUTC());
        identity = new Identity(root);
        bind = InetAddress.getByName(bindAddress);
        SSLContext ssl = identity.context(null);
        lan = HttpsServer.create(new InetSocketAddress(bind, requestedPort), 24);
        port = lan.getAddress().getPort();
        lan.setHttpsConfigurator(new HttpsConfigurator(ssl) {
            @Override public void configure(HttpsParameters params) {
                SSLParameters p = ssl.getDefaultSSLParameters();
                p.setProtocols(new String[]{"TLSv1.3"});
                p.setNeedClientAuth(true);
                params.setSSLParameters(p);
            }
        });
        lan.setExecutor(lanWorkers);
        lan.createContext("/v1/", Wire.handler(this::remote));
        discovery = new Discovery(bind, port, identity.pin, () -> invitation);
        local = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        local.setExecutor(localWorkers);
        local.createContext("/control/", Wire.handler(e -> {
            String auth = e.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !Data.equal(auth, "Bearer " + controlToken)) throw new Wire.Rejected(403, "Доступ запрещён.");
            return command(e.getRequestURI().getPath().substring("/control/".length()), Wire.body(e));
        }));
        lan.start();
        local.start();
        Data.save(root.resolve("control.properties"), Map.of("port", "" + local.getAddress().getPort(), "token", controlToken));
        timer.scheduleWithFixedDelay(() -> {
            try { history.purge(); } catch (IOException e) { System.err.println("Очистка истории: " + e.getMessage()); }
            Peer p = peer;
            if (p != null && p.pending) {
                try { recover(p); } catch (IOException ignored) { /* Another attempt follows while the peer is offline. */ }
            }
        }, 1, 15, TimeUnit.SECONDS);
    }

    private static int hours(String raw) {
        int n = Integer.parseInt(raw);
        if (n < 1 || n > History.MAX_HOURS) throw new IllegalArgumentException("Допустимый срок — от 1 до 168 часов.");
        return n;
    }

    private void saveConfig() throws IOException {
        Data.save(root.resolve("settings.properties"), Map.of("name", name, "hours", "" + hours, "autoOpen", "" + autoOpen));
    }

    private synchronized void savePeer(Peer next) throws IOException {
        if (Objects.equals(peer, next)) return;
        if (next != null) {
            if (peer != null && !peer.pin.equals(next.pin)) throw new IOException("Сначала отвяжите текущее устройство.");
            Data.save(root.resolve("peer.properties"), next.fields());
        } else {
            Files.deleteIfExists(root.resolve("peer.properties"));
        }
        peer = next;
        changes.incrementAndGet();
    }

    private Peer paired() throws IOException {
        Peer current = peer;
        if (current == null) throw new IOException("Сначала свяжите два устройства одноразовым кодом.");
        if (current.pending) throw new IOException("Устройство ещё не подтвердило сопряжение.");
        return current;
    }

    public Map<String,String> status() {
        Peer p = peer;
        return Map.of("name", name, "port", "" + port, "peer", p == null ? "" : p.name,
                "peerAddress", p == null ? "" : p.host + ":" + p.port, "pending", "" + (p != null && p.pending),
                "autoOpen", "" + autoOpen, "hours", "" + hours, "revision", sessionId + "/" + (history.revision() + changes.get()));
    }

    private synchronized Map<String,String> invite() throws IOException {
        invitation = Discovery.Invite.create();
        return Map.of("code", invitation.display(), "until", "" + invitation.until(),
                "addresses", Discovery.addresses(bind, port));
    }

    private static int remotePort(Map<String,String> fields) {
        int p = Integer.parseInt(Data.required(fields, "port"));
        if (p < 1 || p > 65535) throw new IllegalArgumentException("Некорректный порт устройства.");
        return p;
    }

    private synchronized Map<String,String> acceptPair(String pin, String host, Map<String,String> fields) throws IOException {
        if (peer != null && !peer.pin.equals(pin)) throw new Wire.Rejected(409, "На устройстве уже есть другая привязка.");
        boolean known = peer != null && !peer.pending && peer.pin.equals(pin);
        if (!known && (invitation == null || !invitation.active()
                || !Data.equal(invitation.code(), fields.getOrDefault("code", ""))))
            throw new Wire.Rejected(403, "Код неверен или истёк.");
        savePeer(new Peer(pin, Data.label(Data.required(fields, "name")), host, remotePort(fields), false));
        invitation = null;
        return Map.of("name", name);
    }

    /** Проверяет клиентский сертификат и обрабатывает запрос с другого устройства. Браузер запускается после сохранения. */
    private Map<String,String> remote(HttpExchange exchange) throws Exception {
        HttpsExchange tls = (HttpsExchange) exchange;
        String pin = Identity.fingerprint((X509Certificate) tls.getSSLSession().getPeerCertificates()[0]);
        String host = tls.getRemoteAddress().getAddress().getHostAddress();
        String path = tls.getRequestURI().getPath();
        if (path.equals("/v1/pair")) return acceptPair(pin, host, Wire.body(tls));
        // Only the stored peer can reach message processing or update its network address.
        synchronized (this) {
            if (peer == null || !peer.pin.equals(pin) || peer.pending) throw new Wire.Rejected(403, "Устройство не привязано.");
        }
        Map<String,String> fields = Wire.body(tls);
        History.Accepted accepted;
        synchronized (this) {
            if (peer == null || !peer.pin.equals(pin) || peer.pending) throw new Wire.Rejected(403, "Устройство отвязано.");
            savePeer(new Peer(pin, peer.name, host, remotePort(fields), false));
            if (path.equals("/v1/hello")) return Map.of("name", name);
            if (!path.equals("/v1/message")) throw new Wire.Rejected(404, "Неизвестный запрос.");
            accepted = history.receive(UUID.fromString(Data.required(fields, "id")), pin,
                    Long.parseLong(Data.required(fields, "created")), Long.parseLong(Data.required(fields, "expires")),
                    Data.required(fields, "body"));
        }
        String action = "saved";
        if (!accepted.first()) action = "duplicate";
        else if (accepted.entry().link() && autoOpen) {
            try { Links.open(accepted.entry().url()); action = "browser"; }
            catch (IOException | RuntimeException e) { action = "browser-unavailable"; }
        }
        return Map.of("action", action);
    }

    private Map<String,String> post(Peer p, String route, Map<String,String> fields) throws IOException {
        try {
            URI uri = new URI("https", null, p.host, p.port, "/v1/" + route, null, null);
            Map<String,String> data = new HashMap<>(fields);
            data.put("port", "" + port);
            return Wire.post(uri, data, identity, p.pin, null, 16384, 4500);
        } catch (URISyntaxException e) { throw new IOException("Некорректный адрес устройства.", e); }
    }

    private Map<String,String> pair(Map<String,String> fields) throws IOException {
        synchronized (outbound) {
            String code = Discovery.normalize(Data.required(fields, "code"));
            Discovery.Found found = Discovery.find(bind, fields.get("address"), DEFAULT_PORT, code, null, identity.pin);
            Peer p = new Peer(found.pin(), "Устройство", found.host(), found.port(), true);
            synchronized (this) {
                if (peer != null && !peer.pin.equals(p.pin)) throw new IOException("Сначала отвяжите текущее устройство.");
                if (peer == null || peer.pending) savePeer(p);
            }
            try {
                String remoteName = Data.label(Data.required(post(p, "pair", Map.of("name", name, "code", code)), "name"));
                synchronized (this) {
                    savePeer(new Peer(p.pin, remoteName, p.host, p.port, false));
                    invitation = null;
                }
                return Map.of("peer", remoteName);
            } catch (Wire.Rejected e) {
                synchronized (this) { if (p.equals(peer)) savePeer(null); }
                throw e;
            } catch (IOException e) {
                // A lost response can follow a successful remote commit. Preserve the verified pin for /hello.
                try { recover(p); } catch (IOException ignored) {}
                if (peer != null && peer.pin.equals(p.pin) && !peer.pending) return Map.of("peer", peer.name);
                throw new IOException("Нет подтверждения привязки. Проверьте доступность TCP-порта " + p.port + ".", e);
            }
        }
    }

    private void recover(Peer p) throws IOException {
        synchronized (outbound) {
            if (!p.equals(peer) || !p.pending) return;
            try {
                String remoteName = Data.label(Data.required(post(p, "hello", Map.of()), "name"));
                synchronized (this) { if (p.equals(peer)) savePeer(new Peer(p.pin, remoteName, p.host, p.port, false)); }
            } catch (Wire.Rejected e) {
                if (e.status == 403) synchronized (this) { if (p.equals(peer)) savePeer(null); }
                throw e;
            }
        }
    }

    /** Отправляет сохранённую запись. После сетевого сбоя повторяет поиск адресата и запрос с тем же UUID. */
    private Map<String,String> deliver(Peer p, History.Entry entry) throws IOException {
        if (entry.incoming() || !entry.peer().equals(p.pin)) throw new IOException("Это не исходящее сообщение этому устройству.");
        if (entry.state().equals("sent")) return Map.of("id", entry.id().toString(), "state", "sent", "note", "Уже доставлено.");
        Map<String,String> data = Map.of("id", entry.id().toString(), "created", "" + entry.created(),
                "expires", "" + entry.expires(), "body", history.body(entry.id()));
        Map<String,String> reply;
        try {
            try {
                reply = post(p, "message", data);
            } catch (Wire.Rejected e) { throw e; }
            catch (IOException original) {
                Discovery.Found f = Discovery.find(bind, null, p.port, null, p.pin, identity.pin);
                Peer moved = new Peer(p.pin, p.name, f.host(), f.port(), false);
                reply = post(moved, "message", data);
                savePeer(moved);
            }
        } catch (IOException e) {
            history.state(entry.id(), "failed");
            return Map.of("id", entry.id().toString(), "state", "failed", "note", "Не доставлено. " + Wire.detail(e));
        }
        history.state(entry.id(), "sent");
        String note = switch (reply.getOrDefault("action", "")) {
            case "browser" -> "Доставлено. Ссылка передана браузеру.";
            case "browser-unavailable" -> "Доставлено. Ссылка в истории, браузер получателя недоступен.";
            default -> "Доставлено.";
        };
        return Map.of("id", entry.id().toString(), "state", "sent", "note", note);
    }

    private History.Entry selected(Map<String,String> args) throws IOException {
        History.Entry e = history.get(UUID.fromString(Data.required(args, "id")));
        if (!e.peer().equals(paired().pin)) throw new IOException("Сообщение относится к другому устройству.");
        return e;
    }

    /** Обрабатывает команды локального клиента после проверки токена профиля. */
    private Map<String,String> command(String command, Map<String,String> args) throws IOException {
        return switch (command) {
            case "status" -> status();
            case "invite" -> invite();
            case "pair" -> pair(args);
            case "send", "retry" -> {
                synchronized (outbound) {
                    Peer p = paired();
                    History.Entry e = command.equals("send")
                            ? history.outgoing(p.pin, Data.required(args, "body"), hours) : selected(args);
                    yield deliver(p, e);
                }
            }
            case "history" -> {
                Peer current = peer;
                String rows = current == null ? "" : history.rows(current.pin, args.getOrDefault("filter", "all"),
                        Integer.parseInt(args.getOrDefault("limit", "50")), Integer.parseInt(args.getOrDefault("offset", "0")));
                yield Map.of("rows", rows);
            }
            case "read" -> {
                History.Entry e = selected(args);
                yield Map.of("kind", e.link() ? "link" : "text", "body", history.body(e.id()),
                        "path", e.link() ? "" : history.file(e.id()).toString());
            }
            case "open" -> {
                History.Entry e = selected(args);
                if (!e.link()) throw new IOException("Выбрано текстовое сообщение.");
                Links.open(e.url());
                yield Map.of();
            }
            case "settings" -> {
                synchronized (this) {
                    int nextHours = hours(args.getOrDefault("hours", "" + hours));
                    String open = args.getOrDefault("autoOpen", "" + autoOpen);
                    if (!Set.of("true", "false").contains(open)) throw new IllegalArgumentException("Некорректная настройка ссылок.");
                    Data.save(root.resolve("settings.properties"), Map.of("name", name, "hours", "" + nextHours, "autoOpen", open));
                    hours = nextHours;
                    autoOpen = Boolean.parseBoolean(open);
                    changes.incrementAndGet();
                }
                yield status();
            }
            case "clear", "forget" -> {
                synchronized (outbound) {
                    synchronized (this) {
                        if (command.equals("clear")) history.clear(paired().pin);
                        else { savePeer(null); invitation = null; }
                    }
                }
                yield Map.of();
            }
            default -> throw new Wire.Rejected(404, "Неизвестная команда.");
        };
    }

    @Override public void close() {
        // Shutdown is called by the owning process, never by a LAN request.
        synchronized (this) { if (closed) return; closed = true; }
        if (local != null) local.stop(0);
        if (discovery != null) discovery.close();
        if (lan != null) lan.stop(0);
        timer.shutdownNow();
        localWorkers.shutdownNow();
        lanWorkers.shutdownNow();
        try {
            for (ExecutorService pool : List.of(timer, localWorkers, lanWorkers)) pool.awaitTermination(6, TimeUnit.SECONDS);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        try {
            if (lock != null) {
                Files.deleteIfExists(root.resolve("control.properties"));
                lock.release();
            }
        } catch (IOException ignored) {}
        try { if (lockChannel != null) lockChannel.close(); } catch (IOException ignored) {}
    }
}
