package locallink.transport;

import locallink.core.Data;
import javax.net.ssl.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.*;

/** Загружает ключ устройства и формирует TLS-контексты. На сервере право доступа проверяет Node. */
final class Identity {
    final String pin;
    private final KeyManager[] keys;

    Identity(Path root) throws Exception {
        Path secrets = root.resolve("identity.properties");
        if (!Files.exists(secrets)) Data.save(secrets, Map.of("password", Data.token()));
        String password = Data.load(secrets).getProperty("password");
        Path store = root.resolve("identity.p12");
        if (!Files.exists(store)) generate(root, store, password);
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) { ks.load(in, password.toCharArray()); }
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(ks, password.toCharArray());
        keys = factory.getKeyManagers();
        pin = fingerprint((X509Certificate) ks.getCertificate("locallink"));
    }

    private static void generate(Path root, Path target, String password) throws Exception {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool");
        if (!Files.isRegularFile(keytool)) throw new IOException("Для первого запуска нужен JDK 21+ с утилитой keytool.");
        Path staging = Files.createTempDirectory(root, ".identity-");
        Path store = staging.resolve("device.p12");
        try {
            ProcessBuilder pb = new ProcessBuilder(keytool.toString(), "-genkeypair", "-noprompt",
                    "-alias", "locallink", "-storetype", "PKCS12", "-keystore", store.toString(),
                    "-storepass:env", "LOCALLINK_KEY_PASSWORD", "-keypass:env", "LOCALLINK_KEY_PASSWORD",
                    "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=LocalLink",
                    "-validity", "3650", "-ext", "KU=digitalSignature", "-ext", "EKU=serverAuth,clientAuth");
            pb.environment().put("LOCALLINK_KEY_PASSWORD", password);
            Process process = pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (process.waitFor() != 0) throw new IOException("Не удалось создать сертификат устройства через keytool.");
            Files.move(store, target);
        } finally {
            Files.deleteIfExists(store);
            Files.deleteIfExists(staging);
        }
    }

    static String fingerprint(X509Certificate certificate) throws CertificateException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    SSLContext context(String expectedServer) throws GeneralSecurityException {
        X509TrustManager trust = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }

            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                // Authentication of the pinned client for each route is performed before reading the message.
                if (chain == null || chain.length != 1) throw new CertificateException("Ожидался сертификат устройства.");
                chain[0].checkValidity();
                try { chain[0].verify(chain[0].getPublicKey()); }
                catch (GeneralSecurityException e) { throw new CertificateException(e); }
            }

            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length != 1 || expectedServer == null
                        || !Data.equal(expectedServer, fingerprint(chain[0])))
                    throw new CertificateException("Сертификат не соответствует привязанному устройству.");
                chain[0].checkValidity();
            }
        };
        SSLContext context = SSLContext.getInstance("TLSv1.3");
        context.init(keys, new TrustManager[]{trust}, null);
        return context;
    }
}
