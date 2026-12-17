package locallink.mobile.transport;

import locallink.mobile.core.Data;
import java.net.Socket;
import java.security.*;
import java.security.cert.*;
import java.util.function.Supplier;
import javax.net.ssl.*;

/** Platform supplies a persistent key; Android keeps its private key in AndroidKeyStore. */
public final class TlsIdentity {
    public final String pin;
    private final X509Certificate certificate;
    private final PrivateKey key;

    public TlsIdentity(PrivateKey key, X509Certificate certificate) throws GeneralSecurityException {
        this.key = key;
        this.certificate = certificate;
        pin = fingerprint(certificate);
    }

    public static String fingerprint(X509Certificate certificate) throws CertificateException {
        try { return Data.hex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded())); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    public SSLContext context(Supplier<String> expectedPin) throws GeneralSecurityException {
        X509ExtendedKeyManager keys = new X509ExtendedKeyManager() {
            public String[] getClientAliases(String type, Principal[] issuers) { return aliases(type); }
            public String[] getServerAliases(String type, Principal[] issuers) { return aliases(type); }
            private String[] aliases(String type) { return type.startsWith(key.getAlgorithm()) ? new String[]{"device"} : null; }
            public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) {
                for (String type : types) if (aliases(type) != null) return "device";
                return null;
            }
            public String chooseServerAlias(String type, Principal[] issuers, Socket socket) { return aliases(type) == null ? null : "device"; }
            public String chooseEngineClientAlias(String[] types, Principal[] issuers, SSLEngine engine) { return chooseClientAlias(types, issuers, null); }
            public String chooseEngineServerAlias(String type, Principal[] issuers, SSLEngine engine) { return chooseServerAlias(type, issuers, null); }
            public X509Certificate[] getCertificateChain(String alias) { return new X509Certificate[]{certificate}; }
            public PrivateKey getPrivateKey(String alias) { return key; }
        };
        X509TrustManager trust = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException { verify(chain); }
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException { verify(chain); }
            private void verify(X509Certificate[] chain) throws CertificateException {
                String expected = expectedPin.get();
                if (chain == null || chain.length != 1 || expected == null || !Data.equal(expected, fingerprint(chain[0])))
                    throw new CertificateException("Сертификат не соответствует привязанному устройству.");
                chain[0].checkValidity();
            }
        };
        SSLContext ssl = SSLContext.getInstance("TLSv1.3");
        ssl.init(new KeyManager[]{keys}, new TrustManager[]{trust}, null);
        return ssl;
    }
}
