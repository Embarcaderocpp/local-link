package locallink.pairing;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** QR codes carry the existing short-lived desktop invitation. UDP still proves the TLS pin. */
public final class Invitation {
    private static final Pattern FORMAT = Pattern.compile(
            "LOCALLINK/1 PAIR ([0-9A-HJKMNP-TV-Z]{4}(?:-[0-9A-HJKMNP-TV-Z]{4}){3}) " +
            "((?:[0-9]{1,3}\\.){3}[0-9]{1,3}):([0-9]{1,5})");
    public final String code;
    public final String address;

    private Invitation(String code, String address) {
        this.code = code;
        this.address = address;
    }

    public static Invitation parse(String value) {
        Matcher m = FORMAT.matcher(value == null ? "" : value);
        if (!m.matches()) throw invalid();
        for (String part : m.group(2).split("\\.")) {
            if (Integer.parseInt(part) > 255 || (part.length() > 1 && part.startsWith("0"))) throw invalid();
        }
        int port = Integer.parseInt(m.group(3));
        if (port < 1 || port > 65535) throw invalid();
        return new Invitation(m.group(1), m.group(2) + ":" + port);
    }

    public static String encode(String code, String address) {
        String text = "LOCALLINK/1 PAIR " + code + " " + address;
        parse(text);
        return text;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Нужен QR-код подключения Local Link.");
    }
}
