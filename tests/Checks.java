package locallink.app;

import locallink.core.History;
import locallink.links.Links;
import locallink.text.Markdown;
import locallink.transport.Control;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.*;
import java.util.List;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.*;

/** Storage, Markdown and Swing checks with a simulated clock and no network or graphical session. */
public class Checks {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    static class TestClock extends Clock {
        Instant now = Instant.parse("2026-01-01T10:00:00Z");
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("--live")) {
            live(Path.of(args[1]), Path.of(args[2]));
            return;
        }
        Path tmp = Files.createTempDirectory("locallink-check-");
        try {
            var clock = new TestClock();
            History sender = new History(tmp.resolve("sender"), clock);
            History receiver = new History(tmp.resolve("receiver"), clock);
            String body = "## Задачи\n\n- **Проверить** ссылку\n- Сохранить `UTF-8`\n\n<img src='https://invalid.test/image'>\n";
            var out = sender.outgoing("receiver", body, 24);
            var in = receiver.receive(out.id(), "sender", out.created(), out.expires(), body);
            check(in.first() && !in.entry().link(), "text routing");
            Path a = sender.file(out.id()), b = receiver.file(out.id());
            check(Files.readString(a).equals(body) && Files.readString(b).equals(body), "raw Markdown");
            check(!receiver.receive(out.id(), "sender", out.created(), out.expires(), body).first(), "duplicate text");
            String html = Markdown.render(body);
            check(html.contains("<li><b>Проверить</b>") && html.contains("<code>UTF-8</code>")
                    && html.contains("&lt;img") && !html.contains("<img"), "inert rich preview");

            String url = "https://пример.рф:443/путь?q=да#часть";
            check(Links.singleUrl(url).orElseThrow().getHost().startsWith("xn--"), "international domain");
            for (String invalid : List.of("file:///tmp/x", "javascript:alert(1)", "https://example.org\nпояснение",
                    "https://a.org https://b.org", "https://bad.test:65536/", "http://user:pass@example.org"))
                check(Links.singleUrl(invalid).isEmpty(), "reject as single URL: " + invalid);
            var link = sender.outgoing("receiver", url, 24);
            check(link.link() && link.expires() == 0 && sender.body(link.id()).equals(url), "preserve displayed URL");
            receiver.receive(link.id(), "sender", link.created(), 0, url);

            clock.now = clock.now.plus(Duration.ofHours(24));
            sender.purge();
            receiver = new History(tmp.resolve("receiver"), clock);
            check(!Files.exists(a) && !Files.exists(b), "live and restart expiry");
            check(!sender.rows("receiver", "all", 10, 0).contains(out.id().toString()), "expiry from history");
            check(receiver.get(link.id()).link(), "link survives TTL");
            try {
                receiver.receive(out.id(), "sender", out.created(), out.expires(), body);
                throw new AssertionError("expired packet accepted");
            } catch (IllegalArgumentException expected) {}
            receiver.clear("sender");
            var reopened = new History(tmp.resolve("receiver"), clock);
            check(!reopened.receive(link.id(), "sender", link.created(), 0, url).first(), "receipt survives clear and restart");
            check(reopened.rows("sender", "all", 10, 0).isEmpty(), "hidden receipt");
            System.out.println("PASS  Routing, safe Markdown, expiry and durable receipts");
            SwingUtilities.invokeAndWait(() -> {
                try { render(tmp, args.length > 0 ? Path.of(args[0]) : null); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            System.out.println("PASS  Swing chat, filters and composer layout");
        } finally {
            try (var files = Files.walk(tmp)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void live(Path local, Path other) throws Exception {
        var editor = new java.util.concurrent.atomic.AtomicReference<ChatWindow>();
        SwingUtilities.invokeAndWait(() -> {
            var window = new ChatWindow(new Control(local));
            editor.set(window);
            window.content().setSize(1000,680);
            layout(window.content());
            findButton(window.content(),"Все сообщения").doClick();
        });
        JPanel view = editor.get().content();
        awaitUi(() -> find(view,JEditorPane.class) != null);
        String text = "Из поля ввода Swing\n\n**Вторая строка**";
        SwingUtilities.invokeAndWait(() -> {
            find(view,JTextArea.class).setText(text);
            findButton(view,"Отправить").doClick();
        });
        awaitUi(() -> find(view,JTextArea.class).getText().isEmpty());
        var remote = new Control(other).call("history",Map.of("filter","text"));
        check(remote.get("rows").lines().map(locallink.core.Data::parse)
                .anyMatch(row -> text.equals(row.get("body")) && "in".equals(row.get("direction"))), "GUI delivery");
        SwingUtilities.invokeAndWait(() -> findButton(view,"Ссылки").doClick());
        awaitUi(() -> {
            List<JEditorPane> visible = new ArrayList<>();
            collectEditors(view,visible);
            return visible.size()==1 && visible.getFirst().getText().contains("href=\"open\"");
        });
        System.out.println("PASS  Live Swing composer and link filtering via the running receiver");
    }

    private static void awaitUi(BooleanSupplier assertion) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            var task = new FutureTask<>(assertion::getAsBoolean);
            SwingUtilities.invokeAndWait(task);
            if (task.get()) return;
            Thread.sleep(30);
        }
        throw new AssertionError("Swing state did not update");
    }

    private static void collectEditors(Container root, List<JEditorPane> found) {
        for (Component child : root.getComponents()) {
            if (child instanceof JEditorPane pane) found.add(pane);
            else if (child instanceof Container box) collectEditors(box,found);
        }
    }

    private static Map<String,String> row(int minutes, boolean incoming, boolean link, String body) {
        Instant instant = LocalDate.now().atTime(12, minutes).atZone(ZoneId.systemDefault()).toInstant();
        return Map.of("id", UUID.randomUUID().toString(), "created", "" + instant.toEpochMilli(),
                "state", incoming ? "received" : "sent", "kind", link ? "link" : "text",
                "direction", incoming ? "in" : "out", "body", body, "clipped", "false");
    }

    private static void render(Path tmp, Path output) throws Exception {
        var window = new ChatWindow(new Control(tmp));
        JPanel view = window.content();
        view.setSize(1000,680);
        Map<String,String> status = new HashMap<>(Map.of("name","Рабочий ПК","peer","","pending","false",
                "revision","1","autoOpen","true","hours","24","peerAddress","192.168.1.24:45873"));
        window.display(status,List.of());
        layout(view);
        check(findButton(view,"Создать код").isShowing() || findButton(view,"Создать код").getWidth()>0, "pair action");
        check(!findButton(view,"Отправить").isEnabled(), "unpaired send");
        if (output != null) snapshot(view, output.resolve("pair.png"));
        status = new HashMap<>(status);
        status.put("peer","Ноутбук"); status.put("revision","2");
        window.display(status,List.of(
                row(18,true,true,"https://docs.oracle.com/en/java/javase/21/"),
                row(20,false,false,"## Заметки к встрече\n\n- Сверить **макет** интерфейса\n- Обсудить экспорт в `Markdown`"),
                row(22,true,false,"Принято, посмотрю до обеда.")
        ));
        layout(view);
        JTextArea input = find(view,JTextArea.class);
        input.setText("Черновик");
        check(findButton(view,"Отправить").isEnabled(), "paired composer");
        input.setText("");
        check(input.getWidth()>160 && findButton(view,"Тексты").getWidth()>60, "composer and filters");
        if (output != null) snapshot(view, output.resolve("chat.png"));
    }

    private static void snapshot(JPanel view, Path image) throws Exception {
        Files.createDirectories(image.getParent());
        BufferedImage bitmap = new BufferedImage(view.getWidth(),view.getHeight(),BufferedImage.TYPE_INT_RGB);
        Graphics2D g=bitmap.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        view.printAll(g); g.dispose(); ImageIO.write(bitmap,"png",image.toFile());
    }

    private static void layout(Container c) {
        c.doLayout();
        for (Component child : c.getComponents()) if (child instanceof Container box) layout(box);
    }
    private static JButton findButton(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof JButton b && text.equals(b.getText())) return b;
            if (child instanceof Container c) {
                var found = findButton(c,text);
                if (found != null) return found;
            }
        }
        return null;
    }
    private static <T> T find(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container c) {
                var found = find(c,type);
                if (found != null) return found;
            }
        }
        return null;
    }
}
