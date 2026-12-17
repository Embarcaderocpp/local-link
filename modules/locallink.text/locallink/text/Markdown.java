package locallink.text;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Сохраняет исходный Markdown и отдельно строит представление для окна чата. */
public final class Markdown {
    private static final Pattern INLINE = Pattern.compile("(`[^`\\n]+`|\\*\\*[^*\\n]+\\*\\*|\\*[^*\\n]+\\*)");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6}) (.+)$");
    private static final Pattern LIST = Pattern.compile("^\\s*([-*+] |[0-9]{1,6}\\. )(.*)$");

    private Markdown() {}

    public static Path path(Path directory, UUID id) {
        return directory.resolve(id + ".md");
    }

    /** Записывает UTF-8 во временный файл и публикует его под именем из UUID после завершения записи. */
    public static void save(Path directory, UUID id, String body) throws IOException {
        Path temp = Files.createTempFile(directory, ".writing-", ".tmp");
        try {
            Files.writeString(temp, body, StandardCharsets.UTF_8);
            try {
                Files.move(temp, path(directory, id), StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path(directory, id), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String inline(String text) {
        Matcher matches = INLINE.matcher(text);
        StringBuilder html = new StringBuilder();
        int end = 0;
        while (matches.find()) {
            html.append(escape(text.substring(end, matches.start())));
            String token = matches.group();
            boolean bold = token.startsWith("**");
            String tag = bold ? "b" : token.startsWith("`") ? "code" : "i";
            int n = bold ? 2 : 1;
            html.append('<').append(tag).append('>').append(escape(token.substring(n, token.length() - n)))
                    .append("</").append(tag).append('>');
            end = matches.end();
        }
        return html.append(escape(text.substring(end))).toString();
    }

    /** Строит HTML для Swing из подмножества Markdown. Входные HTML-теги выводятся как текст. */
    public static String render(String source) {
        StringBuilder html = new StringBuilder();
        boolean code = false;
        String list = "";
        for (String line : source.split("\\R", -1)) {
            Matcher item = LIST.matcher(line);
            String nextList = !code && item.matches()
                    ? (Character.isDigit(item.group(1).charAt(0)) ? "ol" : "ul") : "";
            if (!nextList.equals(list)) {
                if (!list.isEmpty()) html.append("</").append(list).append('>');
                if (!nextList.isEmpty()) html.append('<').append(nextList).append('>');
                list = nextList;
            }
            if (line.stripLeading().startsWith("```")) {
                html.append(code ? "</pre>" : "<pre>");
                code = !code;
            } else if (code) {
                html.append(escape(line)).append('\n');
            } else if (!list.isEmpty()) {
                html.append("<li>").append(inline(item.group(2))).append("</li>");
            } else {
                Matcher heading = HEADING.matcher(line);
                if (heading.matches()) {
                    int level = Math.min(heading.group(1).length() + 1, 6);
                    html.append("<h").append(level).append('>').append(inline(heading.group(2)))
                            .append("</h").append(level).append('>');
                } else {
                    html.append(inline(line)).append("<br>");
                }
            }
        }
        if (code) html.append("</pre>");
        if (!list.isEmpty()) html.append("</").append(list).append('>');
        return html.toString();
    }
}
