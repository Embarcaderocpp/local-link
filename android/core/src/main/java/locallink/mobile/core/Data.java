package locallink.mobile.core;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;

public final class Data {
    public static final int MAX_TEXT = 64 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Data() {}

    public static Path defaultProfile() {
        String home = System.getProperty("user.home");
        if (System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows")) {
            return Paths.get(System.getenv().getOrDefault("LOCALAPPDATA", home), "LocalLink");
        }
        return Paths.get(System.getenv().getOrDefault("XDG_DATA_HOME", Paths.get(home, ".local", "share").toString()), "locallink");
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
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = in.read(buffer, 0, Math.min(buffer.length, maxBytes + 1 - out.size()))) > 0) {
            out.write(buffer, 0, count);
            if (out.size() > maxBytes) throw new IOException("Превышен допустимый размер данных.");
        }
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString();
    }

    public static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }

    public static Map<String,String> fields(String... pairs) {
        Map<String,String> result = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put(pairs[i], pairs[i+1]);
        return result;
    }

    private static String encode(String text) {
        try { return URLEncoder.encode(text, "UTF-8"); }
        catch (UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }
    private static String decode(String text) {
        try { return URLDecoder.decode(text, "UTF-8"); }
        catch (UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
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
        values.forEach((key, value) -> joined.add(encode(key)
                + "=" + encode(value)));
        return joined.toString();
    }

    public static Map<String, String> parse(String form) {
        Map<String, String> map = new HashMap<>();
        if (form.isEmpty()) return map;
        for (String pair : form.split("&", -1)) {
            int pos = pair.indexOf('=');
            if (pos < 1 || map.size() >= 32) throw new IllegalArgumentException("Некорректные поля запроса.");
            String key = decode(pair.substring(0, pos));
            String value = decode(pair.substring(pos + 1));
            if (map.put(key, value) != null) throw new IllegalArgumentException("Повторяющееся поле запроса.");
        }
        return map;
    }

    public static String required(Map<String, String> fields, String key) {
        String value = fields.get(key);
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException("Отсутствует поле " + key);
        return value;
    }

    public static String label(String label) {
        String clean = label.replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        if (clean.trim().isEmpty() || clean.length() > 80) throw new IllegalArgumentException("Имя устройства должно содержать от 1 до 80 символов.");
        return clean;
    }
}
