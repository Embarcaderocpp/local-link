package locallink.mobile.core;

import locallink.mobile.links.Links;
import locallink.mobile.text.Markdown;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** История одного профиля. Операции синхронизированы в пределах экземпляра, время задаёт Clock. */
public final class History {
    public static final int MAX_HOURS = 168;
    public static final class Entry {
        private final UUID id;
        private final String peer, state, url;
        private final boolean incoming, link;
        private final long created, expires;
        public Entry(UUID id, String peer, boolean incoming, boolean link, long created, long expires, String state, String url) {
            this.id=id; this.peer=peer; this.incoming=incoming; this.link=link;
            this.created=created; this.expires=expires; this.state=state; this.url=url;
        }
        public UUID id() { return id; }
        public String peer() { return peer; }
        public String state() { return state; }
        public String url() { return url; }
        public boolean incoming() { return incoming; }
        public boolean link() { return link; }
        public long created() { return created; }
        public long expires() { return expires; }
        Map<String, String> fields() {
            return Data.fields("id", id.toString(), "peer", peer, "direction", incoming ? "in" : "out",
                    "kind", link ? "link" : "text", "created", "" + created, "expires", "" + expires,
                    "state", state, "url", url);
        }
        static Entry from(Properties p) {
            return new Entry(UUID.fromString(p.getProperty("id")), p.getProperty("peer"),
                    "in".equals(p.getProperty("direction")), "link".equals(p.getProperty("kind")),
                    Long.parseLong(p.getProperty("created")), Long.parseLong(p.getProperty("expires")),
                    p.getProperty("state"), p.getProperty("url", ""));
        }
        Entry withState(String next, String linkBody) {
            return new Entry(id, peer, incoming, link, created, expires, next, linkBody);
        }
    }
    public static final class Accepted {
        private final Entry entry;
        private final boolean first;
        public Accepted(Entry entry, boolean first) { this.entry=entry; this.first=first; }
        public Entry entry() { return entry; }
        public boolean first() { return first; }
    }

    private final Path events;
    private final Path markdown;
    private final Clock clock;
    private final Map<UUID, Entry> entries = new HashMap<>();
    private final AtomicLong revision = new AtomicLong();

    /** Восстанавливает индекс из метаданных, удаляет осиротевшие файлы и просроченные тексты. */
    public History(Path root, Clock clock) throws IOException {
        this.clock = clock;
        events = root.resolve("events");
        markdown = root.resolve("markdown");
        Data.privateDirectory(events);
        Data.privateDirectory(markdown);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(events, "*.properties")) {
            for (Path path : files) {
                Entry entry = Entry.from(Data.load(path));
                entries.put(entry.id, entry);
            }
        }
        // A crash between writing the body and committing its metadata may leave an orphan.
        try (DirectoryStream<Path> files = Files.newDirectoryStream(markdown)) {
            for (Path path : files) {
                String filename = path.getFileName().toString();
                if (filename.startsWith(".writing-") && filename.endsWith(".tmp")) {
                    Files.deleteIfExists(path);
                } else if (filename.matches("[0-9a-f-]{36}\\.md")) {
                    Entry entry = entries.get(UUID.fromString(filename.substring(0, 36)));
                    if (entry == null || entry.state.equals("cleared")) Files.deleteIfExists(path);
                }
            }
        }
        purge();
    }

    /** Версия содержимого в текущем процессе. После перезапуска отсчёт начинается заново. */
    public long revision() { return revision.get(); }

    private void commit(Entry entry) throws IOException {
        Data.save(events.resolve(entry.id + ".properties"), entry.fields());
        entries.put(entry.id, entry);
        revision.incrementAndGet();
    }

    private void remove(Entry entry) throws IOException {
        // Keep metadata until the temporary body has been removed, so cleanup can retry.
        Files.deleteIfExists(Markdown.path(markdown, entry.id));
        Files.deleteIfExists(events.resolve(entry.id + ".properties"));
        entries.remove(entry.id);
        revision.incrementAndGet();
    }

    /** Удаляет истёкшие записи и повторяет незавершённую очистку файлов. */
    public synchronized void purge() throws IOException {
        long now = clock.millis();
        for (Entry entry : new ArrayList<>(entries.values())) {
            if ((entry.expires > 0 && entry.expires <= now) || (entry.state.equals("cleared") && !entry.incoming)) {
                remove(entry);
            } else if (entry.state.equals("cleared") && !entry.link) {
                Files.deleteIfExists(Markdown.path(markdown, entry.id));
            }
        }
    }

    private static void validateBody(String body) {
        if (body.trim().isEmpty()) throw new IllegalArgumentException("Сообщение пустое.");
        if (body.getBytes(StandardCharsets.UTF_8).length > Data.MAX_TEXT)
            throw new IllegalArgumentException("Максимальный размер сообщения — 64 КиБ в UTF-8.");
    }

    /**
     * Сохраняет исходящее сообщение со статусом {@code pending} до сетевого запроса.
     * @param peer отпечаток сертификата адресата
     * @param body исходная строка, до 64 КиБ в UTF-8
     * @param hours срок для текста в часах, от 1 до 168
     * @return запись с новым UUID, который следует использовать при повторной доставке
     * @throws IOException при ошибке записи профиля
     */
    public synchronized Entry outgoing(String peer, String body, int hours) throws IOException {
        if (hours < 1 || hours > MAX_HOURS) throw new IllegalArgumentException("Срок хранения: от 1 до 168 часов.");
        validateBody(body);
        long now = clock.millis();
        String url = Links.singleUrl(body).isPresent() ? body.trim() : "";
        return insert(UUID.randomUUID(), peer, false, now,
                url.isEmpty() ? now + Duration.ofHours(hours).toMillis() : 0, url, body);
    }

    /**
     * Регистрирует входящее сообщение до передачи управления браузеру или интерфейсу.
     * @param id UUID, назначенный отправителем
     * @param peer проверенный отпечаток сертификата отправителя
     * @param created время отправки в миллисекундах Unix
     * @param expires абсолютный срок удаления в миллисекундах Unix, для ссылки ноль
     * @param body полное содержимое сообщения
     * @return результат с {@code first() == true} только при первом сохранении
     * @throws IllegalArgumentException при конфликте UUID, неверном времени или содержимом
     * @throws IOException при ошибке сохранения
     */
    public synchronized Accepted receive(UUID id, String peer, long created, long expires, String body) throws IOException {
        validateBody(body);
        long now = clock.millis();
        String url = Links.singleUrl(body).isPresent() ? body.trim() : "";
        if (created <= 0 || created > now + Duration.ofMinutes(5).toMillis())
            throw new IllegalArgumentException("Проверьте время на обоих устройствах.");
        if (url.isEmpty()) {
            if (expires <= now) throw new IllegalArgumentException("Срок хранения текста истёк.");
            if (expires <= created || expires - created > Duration.ofHours(MAX_HOURS).toMillis())
                throw new IllegalArgumentException("Некорректный срок хранения.");
        } else if (expires != 0) {
            throw new IllegalArgumentException("Некорректный срок хранения ссылки.");
        }
        Entry previous = entries.get(id);
        if (previous != null) {
            if (!previous.incoming || !previous.peer.equals(peer))
                throw new IllegalArgumentException("Конфликт идентификаторов сообщений.");
            return new Accepted(previous, false);
        }
        return new Accepted(insert(id, peer, true, created, expires, url, body), true);
    }

    private Entry insert(UUID id, String peer, boolean incoming, long created, long expires,
                         String url, String body) throws IOException {
        boolean link = !url.isEmpty();
        if (!link) Markdown.save(markdown, id, body);
        Entry entry = new Entry(id, peer, incoming, link, created, expires, incoming ? "received" : "pending", url);
        try {
            commit(entry);
        } catch (IOException e) {
            if (!link) Files.deleteIfExists(Markdown.path(markdown, id));
            throw e;
        }
        return entry;
    }

    public synchronized Entry get(UUID id) throws IOException {
        Entry e = entries.get(id);
        if (e == null || e.state.equals("cleared")) throw new IOException("Сообщение отсутствует в истории.");
        if (e.expires > 0 && e.expires <= clock.millis()) {
            remove(e);
            throw new IOException("Срок хранения сообщения истёк.");
        }
        return e;
    }

    public synchronized void state(UUID id, String state) throws IOException {
        Entry e = get(id);
        commit(e.withState(state, e.url));
    }

    /** Читает полный исходный текст из файла либо адрес из метаданных. Проверяет срок хранения. */
    public synchronized String body(UUID id) throws IOException {
        Entry e = get(id);
        return e.link ? e.url : new String(Files.readAllBytes(Markdown.path(markdown, id)), StandardCharsets.UTF_8);
    }

    public synchronized Path file(UUID id) throws IOException {
        if (get(id).link) throw new IOException("Для ссылки нет Markdown-файла.");
        return Markdown.path(markdown, id);
    }

    /**
     * Отбирает страницу от новых записей к старым, затем выводит её в хронологическом порядке.
     * Каждая строка содержит поля в кодировке формы. Для копирования используйте {@link #body(UUID)}.
     */
    public synchronized String rows(String peer, String filter, int limit, int offset) throws IOException {
        purge();
        if (limit < 1 || limit > 100 || offset < 0) throw new IllegalArgumentException("Недопустимый диапазон истории.");
        if (!Arrays.asList("all", "link", "text").contains(filter)) throw new IllegalArgumentException("Неизвестный фильтр.");
        List<Entry> page = entries.values().stream()
                .filter(e -> e.peer.equals(peer) && !e.state.equals("cleared"))
                .filter(e -> filter.equals("all") || e.link == filter.equals("link"))
                .sorted(Comparator.comparingLong(Entry::created).thenComparing(Entry::id).reversed())
                .skip(offset).limit(limit).collect(java.util.stream.Collectors.toList());
        StringJoiner rows = new StringJoiner("\n");
        Collections.reverse(page);
        for (Entry e : page) {
            Map<String, String> row = new HashMap<>(e.fields());
            row.remove("url");
            String body = body(e.id);
            boolean clipped = body.length() > 1600;
            int end = clipped ? 1600 : body.length();
            if (clipped && Character.isHighSurrogate(body.charAt(end - 1))) end--;
            row.put("body", body.substring(0, end));
            row.put("clipped", "" + clipped);
            rows.add(Data.form(row));
        }
        return rows.toString();
    }

    /** Очищает локальный чат с указанным узлом. Входящие UUID сохраняются для защиты от повторов. */
    public synchronized void clear(String peer) throws IOException {
        for (Entry e : new ArrayList<>(entries.values())) {
            if (!e.peer.equals(peer)) continue;
            // Hide the record before removing its body. A crash cannot leave a visible partial message.
            Entry receipt = e.withState("cleared", "");
            commit(receipt);
            if (e.incoming) {
                // A receipt survives clearing; retrying an old link cannot launch a browser again.
                Files.deleteIfExists(Markdown.path(markdown, e.id));
            } else {
                remove(receipt);
            }
        }
    }
}
