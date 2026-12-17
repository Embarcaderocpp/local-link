package locallink.transport;

import locallink.core.Data;
import com.sun.net.httpserver.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Map;

/** Кодирует HTTP-запросы и ответы, ограничивает размер тела и различает отказ узла и сбой связи. */
final class Wire {
    static class Rejected extends IOException {
        final int status;
        Rejected(int status, String message) { super(message); this.status = status; }
    }

    static Map<String,String> post(URI uri, Map<String,String> data, Identity identity,
                                   String pin, String bearer, int maxResponse, int timeout) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
        try {
            if (conn instanceof HttpsURLConnection tls) {
                if (identity == null || pin == null) throw new IOException("Отсутствует идентификатор устройства.");
                try { tls.setSSLSocketFactory(identity.context(pin).getSocketFactory()); }
                catch (java.security.GeneralSecurityException e) { throw new IOException(e); }
                // The hostname can change on DHCP. Device identity is the exact certificate pinned during pairing.
                tls.setHostnameVerifier((host, session) -> {
                    try { return pin.equals(Identity.fingerprint((X509Certificate) session.getPeerCertificates()[0])); }
                    catch (Exception e) { return false; }
                });
            }
            conn.setConnectTimeout(1800);
            conn.setReadTimeout(timeout);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer " + bearer);
            byte[] body = Data.form(data).getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = conn.getOutputStream()) { out.write(body); }
            int status = conn.getResponseCode();
            InputStream response = status == 200 ? conn.getInputStream() : conn.getErrorStream();
            if (response == null) throw new Rejected(status, "Ответ устройства: HTTP " + status);
            try (response) {
                Map<String,String> fields = Data.parse(Data.read(response, maxResponse));
                if (status != 200) throw new Rejected(status, fields.getOrDefault("error", "HTTP " + status));
                return fields;
            }
        } finally { conn.disconnect(); }
    }

    static void respond(HttpExchange e, int status, Map<String,String> fields) throws IOException {
        byte[] bytes = Data.form(fields).getBytes(StandardCharsets.UTF_8);
        e.getResponseHeaders().set("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        e.getResponseHeaders().set("Cache-Control", "no-store");
        e.sendResponseHeaders(status, bytes.length);
        e.getResponseBody().write(bytes);
    }

    interface Handler { Map<String,String> apply(HttpExchange exchange) throws Exception; }

    static HttpHandler handler(Handler handler) {
        return e -> {
            try {
                if (!e.getRequestMethod().equals("POST")) throw new Rejected(405, "Требуется POST.");
                Map<String,String> result = handler.apply(e);
                respond(e, 200, result);
            } catch (Rejected ex) {
                respond(e, ex.status, Map.of("error", ex.getMessage()));
            } catch (IllegalArgumentException ex) {
                respond(e, 400, Map.of("error", detail(ex)));
            } catch (Exception ex) {
                respond(e, 409, Map.of("error", detail(ex)));
            } finally { e.close(); }
        };
    }

    static String detail(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    static Map<String,String> body(HttpExchange e) throws IOException {
        return Data.parse(Data.read(e.getRequestBody(), Data.MAX_TEXT * 3 + 4096));
    }
}
