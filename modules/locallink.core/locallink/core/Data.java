package locallink.core;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;

/** Форматы локальных свойств и сетевых полей, ограничения ввода и служебные операции профиля. */
public final class Data {
    public static final int MAX_TEXT = 64 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Data() {}

    public static Path defaultProfile() {
        String home = System.getProperty("user.home");
        if (System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows")) {
            return Path.of(System.getenv().getOrDefault("LOCALAPPDATA", home), "LocalLink");
        }
        return Path.of(System.getenv().getOrDefault("XDG_DATA_HOME", Path.of(home, ".local", "share").toString()), "locallink");
    }

    public static void privateDirectory(Path path) throws IOException {
        if (Files.isDirectory(path)) return;
        try {
            Files.createDirectories(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } catch (UnsupportedOperationException e) {
            Files.createDirectories(path);
        }
    }

    public static byte[] random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    public static String token() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random(32));
    }

    public static boolean equal(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    public static String read(InputStream in, int maxBytes) throws IOException {
        byte[] bytes = in.readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) throw new IOException("Превышен допустимый размер данных.");
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }

    public static Properties load(Path path) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { p.load(r); }
        return p;
    }

    public static void save(Path path, Map<String, String> values) throws IOException {
        Properties p = new Properties();
        p.putAll(values);
        Path temp = Files.createTempFile(path.getParent(), ".writing-", ".tmp");
        try {
            try (Writer out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) { p.store(out, null); }
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static String form(Map<String, String> values) {
        StringJoiner joined = new StringJoiner("&");
        values.forEach((key, value) -> joined.add(URLEncoder.encode(key, StandardCharsets.UTF_8)
                + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)));
        return joined.toString();
    }

    public static Map<String, String> parse(String form) {
        Map<String, String> map = new HashMap<>();
        if (form.isEmpty()) return map;
        for (String pair : form.split("&", -1)) {
            int pos = pair.indexOf('=');
            if (pos < 1 || map.size() >= 32) throw new IllegalArgumentException("Некорректные поля запроса.");
            String key = URLDecoder.decode(pair.substring(0, pos), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(pos + 1), StandardCharsets.UTF_8);
            if (map.put(key, value) != null) throw new IllegalArgumentException("Повторяющееся поле запроса.");
        }
        return map;
    }

    public static String required(Map<String, String> fields, String key) {
        String value = fields.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Отсутствует поле " + key);
        return value;
    }

    public static String label(String label) {
        String clean = label.replaceAll("[\\p{Cc}\\p{Cf}]", "").strip();
        if (clean.isBlank() || clean.length() > 80) throw new IllegalArgumentException("Имя устройства должно содержать от 1 до 80 символов.");
        return clean;
    }
}
