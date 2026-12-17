package locallink.links;

import java.awt.Desktop;
import java.io.IOException;
import java.net.IDN;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;

/** Проверяет одиночные HTTP(S)-адреса и передаёт их системному обработчику браузера. */
public final class Links {
    private Links() {}

    /** Возвращает проверенный URI с ASCII-именем хоста. Пустой результат направляет сообщение в модуль текста. */
    public static Optional<URI> singleUrl(String text) {
        try {
            String value = text.strip();
            URI uri = URI.create(value);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
                return Optional.empty();
            String authority = uri.getRawAuthority();
            if (authority == null || authority.contains("@") || authority.endsWith(":")) return Optional.empty();
            if (uri.getHost() == null && !authority.startsWith("[")) {
                int portAt = authority.lastIndexOf(':');
                String host = portAt < 0 ? authority : authority.substring(0, portAt);
                String port = portAt < 0 ? "" : authority.substring(portAt);
                String suffix = value.substring(uri.getScheme().length() + 3 + authority.length());
                uri = URI.create(uri.getScheme() + "://" + IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) + port + suffix);
            }
            uri = uri.parseServerAuthority();
            if (uri.getHost() != null && uri.getPort() <= 65535 && uri.getPort() != 0) {
                return Optional.of(uri);
            }
        } catch (IllegalArgumentException | java.net.URISyntaxException ignored) {
            // A paragraph or an unsupported URI belongs to the text module.
        }
        return Optional.empty();
    }

    /** Проверяет адрес повторно и запрашивает открытие в браузере. Загрузка страницы не отслеживается. */
    public static void open(String text) throws IOException {
        URI uri = singleUrl(text).orElseThrow(() -> new IOException("Открывать можно только HTTP(S)-ссылки."));
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(uri);
                return;
            }
        } catch (java.awt.AWTError | UnsupportedOperationException e) {
            // Some Linux sessions expose a default URI handler through xdg-open only.
        }
        if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("linux")
                && (System.getenv("DISPLAY") != null || System.getenv("WAYLAND_DISPLAY") != null)) {
            Process process = new ProcessBuilder("xdg-open", uri.toASCIIString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (process.waitFor(750, java.util.concurrent.TimeUnit.MILLISECONDS) && process.exitValue() != 0) {
                    throw new IOException("Система не смогла открыть браузер.");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Открытие прервано.", e);
            }
            return;
        }
        throw new IOException("В этом сеансе недоступен браузер по умолчанию.");
    }
}
