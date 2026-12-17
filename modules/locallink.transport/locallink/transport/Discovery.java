package locallink.transport;

import locallink.core.Data;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;

/** Обнаружение по UDP. При привязке ответ проверяется по коду, при повторном поиске — по отпечатку. */
final class Discovery implements AutoCloseable {
    static final int DEFAULT_PORT = 45873;
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String QUERY = "LOCALLINK/1 FIND ";
    private static final String OFFER = "LOCALLINK/1 OFFER ";
    record Invite(String code, long until) {
        boolean active() { return System.currentTimeMillis() < until; }
        static Invite create() {
            StringBuilder code = new StringBuilder();
            for (byte b : Data.random(16)) code.append(ALPHABET.charAt(b & 31));
            return new Invite(code.toString(), System.currentTimeMillis() + Duration.ofMinutes(5).toMillis());
        }
        String display() { return String.join("-", code.substring(0, 4), code.substring(4, 8),
                code.substring(8, 12), code.substring(12)); }
    }
    record Found(String host, int port, String pin) {}
    private final DatagramSocket socket;
    private final String pin;
    private final Supplier<Invite> invitation;

    Discovery(InetAddress bind, int port, String pin, Supplier<Invite> invitation) throws IOException {
        this.pin = pin;
        this.invitation = invitation;
        socket = new DatagramSocket(new InetSocketAddress(bind, port));
        Thread.ofPlatform().daemon().name("locallink-discovery").start(this::listen);
    }

    static String normalize(String value) {
        String code = value.toUpperCase(Locale.ROOT).replaceAll("[\\s-]", "").replace('O','0').replace('I','1').replace('L','1');
        if (code.length() != 16 || !code.chars().allMatch(c -> ALPHABET.indexOf(c) >= 0))
            throw new IllegalArgumentException("Введите 16 символов кода с другого устройства.");
        return code;
    }

    private static String proof(String code, String nonce, String pin) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(code.getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("LocalLink invitation v1\n" + nonce + "\n" + pin)
                    .getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private void listen() {
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(new byte[256], 256);
            try {
                socket.receive(packet);
                String query = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.US_ASCII);
                if (!query.startsWith(QUERY)) continue;
                String nonce = query.substring(QUERY.length());
                if (!nonce.matches("[0-9a-f]{24}")) continue;
                Invite inv = invitation.get();
                String signature = inv != null && inv.active() ? proof(inv.code, nonce, pin) : "-";
                byte[] result = (OFFER + nonce + " " + pin + " " + signature).getBytes(StandardCharsets.US_ASCII);
                socket.send(new DatagramPacket(result, result.length, packet.getSocketAddress()));
            } catch (IOException ignored) {
                if (socket.isClosed()) return;
            }
        }
    }

    private static List<InterfaceAddress> interfaces() throws SocketException {
        List<InterfaceAddress> result = new ArrayList<>();
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (nic.isUp() && !nic.isLoopback()) {
                for (InterfaceAddress a : nic.getInterfaceAddresses())
                    if (a.getAddress() instanceof Inet4Address) result.add(a);
            }
        }
        return result;
    }

    static String addresses(InetAddress bind, int port) throws SocketException {
        if (!bind.isAnyLocalAddress()) return bind.getHostAddress() + ":" + port;
        StringJoiner joined = new StringJoiner(", ");
        for (InterfaceAddress a : interfaces()) joined.add(a.getAddress().getHostAddress() + ":" + port);
        return joined.length() == 0 ? "127.0.0.1:" + port : joined.toString();
    }

    static Found find(InetAddress bind, String address, int port, String code, String expectedPin, String self) throws IOException {
        Set<InetSocketAddress> destinations = new LinkedHashSet<>();
        if (address != null && !address.isBlank()) {
            String[] parts = address.strip().split(":", -1);
            if (parts.length > 2 || parts[0].isBlank()) throw new IllegalArgumentException("Укажите IPv4-адрес или имя и порт.");
            if (parts.length == 2) port = Integer.parseInt(parts[1]);
            if (port < 1 || port > 65535) throw new IllegalArgumentException("Порт должен быть от 1 до 65535.");
            destinations.add(new InetSocketAddress(InetAddress.getByName(parts[0]), port));
        } else {
            if (!bind.isLoopbackAddress()) {
                for (InterfaceAddress a : interfaces()) {
                    if ((bind.isAnyLocalAddress() || a.getAddress().equals(bind)) && a.getBroadcast() != null)
                        destinations.add(new InetSocketAddress(a.getBroadcast(), port));
                }
                if (bind.isAnyLocalAddress()) destinations.add(new InetSocketAddress("255.255.255.255", port));
            }
            destinations.add(new InetSocketAddress("127.0.0.1", port));
        }
        String nonce = HexFormat.of().formatHex(Data.random(12));
        byte[] query = (QUERY + nonce).getBytes(StandardCharsets.US_ASCII);
        String prefix = OFFER + nonce + " ";
        try (DatagramSocket probe = new DatagramSocket(new InetSocketAddress(bind, 0))) {
            probe.setBroadcast(true);
            for (int attempt = 0; attempt < 2; attempt++) {
                for (InetSocketAddress dest : destinations) {
                    try { probe.send(new DatagramPacket(query, query.length, dest)); }
                    catch (IOException e) { if (destinations.size() == 1) throw e; }
                }
                long deadline = System.nanoTime() + Duration.ofMillis(900).toNanos();
                while (System.nanoTime() < deadline) {
                    probe.setSoTimeout((int) Math.max(1, (deadline - System.nanoTime()) / 1_000_000L));
                    DatagramPacket reply = new DatagramPacket(new byte[256], 256);
                    try { probe.receive(reply); } catch (SocketTimeoutException e) { break; }
                    String offer = new String(reply.getData(), 0, reply.getLength(), StandardCharsets.US_ASCII);
                    if (!offer.startsWith(prefix)) continue;
                    String[] fields = offer.substring(prefix.length()).split(" ");
                    if (fields.length != 2 || !fields[0].matches("[0-9a-f]{64}") || fields[0].equals(self)) continue;
                    boolean matches = code != null ? Data.equal(proof(code, nonce, fields[0]), fields[1])
                            : fields[0].equals(expectedPin);
                    if (matches) return new Found(reply.getAddress().getHostAddress(), reply.getPort(), fields[0]);
                }
            }
        }
        throw new IOException("Устройство не найдено. Проверьте код, адрес и доступ по локальной сети.");
    }

    @Override public void close() { socket.close(); }
}
