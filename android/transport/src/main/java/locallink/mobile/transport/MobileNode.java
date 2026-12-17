package locallink.mobile.transport;

import locallink.mobile.core.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Сетевой узел без зависимостей от Android SDK. Блокирующие операции вызываются вне потока интерфейса. */
public final class MobileNode implements AutoCloseable {
    public interface Listener { void changed(); void received(History.Entry entry, String body); }
    private static final class Peer {
        final String pin, name, host;
        final int port;
        final boolean pending;
        Peer(String pin, String name, String host, int port, boolean pending) {
            this.pin=pin; this.name=name; this.host=host; this.port=port; this.pending=pending;
        }
    }
    public final History history;
    private final Path root;
    private final TlsIdentity identity;
    private final Listener listener;
    private final String name;
    private final Object outbound = new Object();
    private volatile Peer peer;
    private final SSLServerSocket server;
    private final Thread acceptThread;
    private final Set<SSLSocket> clients = ConcurrentHashMap.newKeySet();
    private final Discovery discovery;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(16));
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    public MobileNode(Path root, String name, TlsIdentity identity, int port, Listener listener) throws Exception {
        this.root=root; this.name=Data.label(name); this.identity=identity; this.listener=listener;
        Data.privateDirectory(root);
        history = new History(root, Clock.systemUTC());
        Path saved = root.resolve("peer.properties");
        if (Files.exists(saved)) {
            Properties p = Data.load(saved);
            peer = new Peer(p.getProperty("pin"),p.getProperty("name"),p.getProperty("host"),Integer.parseInt(p.getProperty("port")),Boolean.parseBoolean(p.getProperty("pending")));
        }
        SSLContext ssl = identity.context(() -> { Peer p=peer; return p == null ? null : p.pin; });
        server = (SSLServerSocket)ssl.getServerSocketFactory().createServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(port));
            server.setEnabledProtocols(new String[]{"TLSv1.3"});
            server.setNeedClientAuth(true);
            discovery = new Discovery(InetAddress.getByName("0.0.0.0"), server.getLocalPort(), identity.pin);
        } catch (Exception e) { server.close(); throw e; }
        acceptThread = new Thread(this::accept, "locallink-https");
        acceptThread.setDaemon(true);
        acceptThread.start();
        timer.scheduleWithFixedDelay(() -> {
            try { long old=history.revision(); history.purge(); if (old != history.revision()) listener.changed(); }
            catch (IOException ignored) { /* Retry cleanup on next tick or startup. */ }
        }, 15,15,TimeUnit.SECONDS);
    }

    public String peerName() { Peer p=peer; return p == null ? "" : p.name; }
    public String peerPin() { Peer p=peer; return p == null ? "" : p.pin; }
    public boolean paired() { Peer p=peer; return p != null && !p.pending; }
    public String address() { Peer p=peer; return p == null ? "" : p.host + ":" + p.port; }
    public int port() { return server.getLocalPort(); }

    private synchronized void save(Peer next) throws IOException {
        if (next == null) Files.deleteIfExists(root.resolve("peer.properties"));
        else Data.save(root.resolve("peer.properties"), Data.fields("pin",next.pin,"name",next.name,"host",next.host,"port",""+next.port,"pending",""+next.pending));
        peer=next;
        listener.changed();
    }

    /** Находит ПК по коду и сохраняет проверенный отпечаток до подтверждения привязки. */
    public void pair(String rawCode, String address) throws IOException {
        synchronized (outbound) {
            String code=Discovery.normalize(rawCode);
            Discovery.Found f=Discovery.find(InetAddress.getByName("0.0.0.0"),address,45873,code,null,identity.pin);
            if (peer != null && !peer.pin.equals(f.pin)) throw new IOException("Сначала отключите прежний компьютер.");
            Peer p=new Peer(f.pin,"Компьютер",f.host,f.port,true);
            save(p); // Persist the verified pin before the remote commit, allowing lost-response recovery.
            try {
                Map<String,String> response=post(p,"pair",Data.fields("name",name,"code",code));
                save(new Peer(p.pin,Data.label(Data.required(response,"name")),p.host,p.port,false));
            } catch (Wire.Rejected e) { save(null); throw e; }
            catch (IOException e) {
                try { hello(); } catch (IOException ignored) {}
                if (!paired()) throw new IOException("Нет подтверждения привязки. Нажмите «Проверить соединение».",e);
            }
        }
    }

    /** Проверяет связь с ПК и восстанавливает привязку, если ответ на запрос сопряжения потерялся. */
    public void hello() throws IOException {
        synchronized (outbound) {
            Peer p=requirePeer(false);
            try {
                Map<String,String> response;
                try { response=post(p,"hello",Collections.emptyMap()); }
                catch (Wire.Rejected e) { throw e; }
                catch (IOException e) { p=find(p); response=post(p,"hello",Collections.emptyMap()); }
                save(new Peer(p.pin,Data.label(Data.required(response,"name")),p.host,p.port,false));
            } catch (Wire.Rejected e) {
                if (p.pending && e.status==403) save(null);
                throw e;
            }
        }
    }

    private Peer find(Peer p) throws IOException {
        Discovery.Found f=Discovery.find(InetAddress.getByName("0.0.0.0"),null,p.port,null,p.pin,identity.pin);
        return new Peer(p.pin,p.name,f.host,f.port,p.pending);
    }
    private Peer requirePeer(boolean active) throws IOException {
        Peer p=peer;
        if (p==null || (active && p.pending)) throw new IOException("Сначала подключите компьютер.");
        return p;
    }
    private Map<String,String> post(Peer p, String route, Map<String,String> fields) throws IOException {
        Map<String,String> data=new HashMap<>(fields);
        data.put("port",""+port());
        return Wire.post(p.host,p.port,route,data,identity,p.pin);
    }

    /** Сохраняет исходящий текст или ссылку до очистки поля ввода. Для отправки передайте UUID в {@link #deliver(UUID)}. */
    public History.Entry prepare(String body, int hours) throws IOException {
        synchronized (outbound) {
            History.Entry e=history.outgoing(requirePeer(true).pin,body,hours);
            listener.changed();
            return e;
        }
    }
    /** Доставляет сохранённое сообщение с прежним UUID. При сбое связи оставляет запись для повторной отправки. */
    public String deliver(UUID id) throws IOException {
        synchronized (outbound) {
            Peer p=requirePeer(true);
            History.Entry e=history.get(id);
            if (e.incoming() || !e.peer().equals(p.pin)) throw new IOException("Сообщение относится к другому устройству.");
            if (e.state().equals("sent")) return "Уже доставлено";
            Map<String,String> fields=Data.fields("id",id.toString(),"created",""+e.created(),"expires",""+e.expires(),"body",history.body(id));
            try {
                Map<String,String> reply;
                try { reply=post(p,"message",fields); }
                catch (Wire.Rejected ex) { throw ex; }
                catch (IOException ex) { p=find(p); reply=post(p,"message",fields); save(p); }
                String action=Data.required(reply,"action");
                if (!Arrays.asList("saved","duplicate","browser","browser-unavailable").contains(action)) throw new IOException("Неизвестное подтверждение доставки.");
                history.state(id,"sent");
                if (action.equals("browser-unavailable")) return "Доставлено. Браузер ПК недоступен; ссылка сохранена в чате.";
                return "Доставлено на компьютер";
            } catch (IOException | IllegalArgumentException ex) {
                history.state(id,"failed");
                if (ex instanceof Wire.Rejected) throw new IOException("ПК отклонил сообщение: " + ex.getMessage(),ex);
                throw new IOException("Компьютер недоступен. Сообщение сохранено — нажмите «Повторить».",ex);
            } finally { listener.changed(); }
        }
    }

    public void clear() throws IOException {
        synchronized (outbound) { history.clear(requirePeer(false).pin); listener.changed(); }
    }
    public void forget() throws IOException { synchronized (outbound) { save(null); } }

    private void accept() {
        while (!server.isClosed()) {
            try {
                SSLSocket socket=(SSLSocket)server.accept();
                clients.add(socket);
                try {
                    workers.execute(() -> {
                        try { Wire.serve(socket,this::receive); }
                        finally { clients.remove(socket); }
                    });
                } catch (RejectedExecutionException full) {
                    clients.remove(socket);
                    socket.close();
                }
            } catch (IOException e) { if (server.isClosed()) return; }
        }
    }
    private synchronized Map<String,String> receive(String route, String host, String pin, Map<String,String> fields) throws Exception {
        Peer p=requirePeer(true);
        if (!Data.equal(p.pin,pin)) throw new Wire.Rejected(403,"Устройство отвязано.");
        int remotePort=Integer.parseInt(Data.required(fields,"port"));
        if (remotePort<1 || remotePort>65535) throw new IllegalArgumentException("Некорректный порт.");
        if (!route.equals("/v1/hello") && !route.equals("/v1/message")) throw new Wire.Rejected(404,"Неизвестный запрос.");
        save(new Peer(p.pin,p.name,host,remotePort,false));
        if (route.equals("/v1/hello")) return Data.fields("name",name);
        History.Accepted accepted=history.receive(UUID.fromString(Data.required(fields,"id")),p.pin,
                Long.parseLong(Data.required(fields,"created")),Long.parseLong(Data.required(fields,"expires")),Data.required(fields,"body"));
        listener.changed();
        if (accepted.first()) listener.received(accepted.entry(),history.body(accepted.entry().id()));
        return Data.fields("action",accepted.first() ? "saved" : "duplicate");
    }
    @Override public void close() {
        timer.shutdownNow();
        discovery.close();
        try { server.close(); } catch (IOException ignored) {}
        workers.shutdownNow();
        for (SSLSocket socket : clients) {
            try { socket.close(); } catch (IOException ignored) {}
        }
        // Wait for the blocked accept to release its descriptor before reopening this profile.
        try {
            acceptThread.join(2000);
            workers.awaitTermination(2, TimeUnit.SECONDS);
            timer.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
