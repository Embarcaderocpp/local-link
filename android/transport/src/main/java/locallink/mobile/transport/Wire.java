package locallink.mobile.transport;

import locallink.mobile.core.Data;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.net.ssl.*;
import java.security.cert.X509Certificate;

final class Wire {
    static final class Rejected extends IOException {
        final int status;
        Rejected(int status, String message) { super(message); this.status=status; }
    }
    static Map<String,String> post(String host, int port, String route, Map<String,String> fields,
                                   TlsIdentity identity, String pin) throws IOException {
        HttpsURLConnection conn = null;
        try {
            URI uri = new URI("https", null, host, port, "/v1/" + route, null, null);
            conn = (HttpsURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
            conn.setSSLSocketFactory(identity.context(() -> pin).getSocketFactory());
            // DHCP changes names and addresses; the pinned certificate is the device identity.
            conn.setHostnameVerifier((hostname, session) -> {
                try { return Data.equal(pin, TlsIdentity.fingerprint((X509Certificate)session.getPeerCertificates()[0])); }
                catch (Exception e) { return false; }
            });
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(4500);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            byte[] body = Data.form(fields).getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = conn.getOutputStream()) { out.write(body); }
            int status = conn.getResponseCode();
            InputStream response = status == 200 ? conn.getInputStream() : conn.getErrorStream();
            if (response == null) throw new Rejected(status, "HTTP " + status);
            try (InputStream input = response) {
                Map<String,String> reply = Data.parse(Data.read(input, 16384));
                if (status != 200) throw new Rejected(status, reply.getOrDefault("error", "HTTP " + status));
                return reply;
            }
        } catch (java.security.GeneralSecurityException | URISyntaxException e) { throw new IOException(e); }
        finally { if (conn != null) conn.disconnect(); }
    }

    interface Handler { Map<String,String> apply(String route, String host, String pin, Map<String,String> fields) throws Exception; }

    /** A deliberately small HTTP/1.1 endpoint: one bounded POST, Content-Length, then close. */
    static void serve(SSLSocket socket, Handler handler) {
        try (SSLSocket client = socket) {
            client.setSoTimeout(5000);
            client.startHandshake(); // mTLS pin checked before consuming any application data.
            InputStream input = new BufferedInputStream(client.getInputStream());
            OutputStream output = client.getOutputStream();
            int status = 200;
            Map<String,String> response;
            try {
                int[] budget = {8192};
                String[] request = line(input, budget).split(" ", -1);
                if (request.length != 3 || !request[0].equals("POST") || !request[2].equals("HTTP/1.1"))
                    throw new Rejected(400, "Требуется POST HTTP/1.1.");
                Map<String,String> headers = new HashMap<>();
                for (String header; !(header = line(input, budget)).isEmpty();) {
                    int at = header.indexOf(':');
                    if (at < 1 || headers.put(header.substring(0, at).toLowerCase(Locale.ROOT), header.substring(at+1).trim()) != null)
                        throw new Rejected(400, "Некорректные заголовки.");
                }
                if (headers.containsKey("transfer-encoding")) throw new Rejected(400, "Требуется Content-Length.");
                int length = Integer.parseInt(headers.getOrDefault("content-length", "-1"));
                if (length < 0 || length > Data.MAX_TEXT * 9 + 4096) throw new Rejected(413, "Недопустимый размер запроса.");
                byte[] body = new byte[length];
                for (int offset=0; offset < length;) {
                    int count = input.read(body, offset, length-offset);
                    if (count < 0) throw new EOFException();
                    offset += count;
                }
                String form = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body)).toString();
                String pin = TlsIdentity.fingerprint((X509Certificate)client.getSession().getPeerCertificates()[0]);
                response = handler.apply(request[1], client.getInetAddress().getHostAddress(), pin, Data.parse(form));
            } catch (Rejected e) { status=e.status; response=Data.fields("error", e.getMessage()); }
            catch (Exception e) { status=400; response=Data.fields("error", detail(e)); }
            byte[] body = Data.form(response).getBytes(StandardCharsets.UTF_8);
            output.write(("HTTP/1.1 " + status + (status == 200 ? " OK" : " Error") + "\r\nContent-Type: application/x-www-form-urlencoded; charset=UTF-8\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            output.write(body);
            output.flush();
        } catch (IOException ignored) { /* A disconnected or unauthenticated caller receives no acknowledgement. */ }
    }

    private static String line(InputStream input, int[] budget) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (;;) {
            if (--budget[0] < 0) throw new Rejected(431, "Слишком большие заголовки.");
            int c = input.read();
            if (c < 0) throw new EOFException();
            if (c == '\n') {
                byte[] line = bytes.toByteArray();
                if (line.length == 0 || line[line.length-1] != '\r') throw new Rejected(400, "Некорректная строка HTTP.");
                return new String(line, 0, line.length-1, StandardCharsets.US_ASCII);
            }
            bytes.write(c);
        }
    }
    static String detail(Throwable e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
}
