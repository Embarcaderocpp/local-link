package locallink.android;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import locallink.mobile.transport.TlsIdentity;
import java.math.BigInteger;
import java.security.*;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;
import javax.security.auth.x500.X500Principal;

final class DeviceIdentity {
    static TlsIdentity load() throws Exception {
        String alias="locallink-device-v1";
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(alias)) {
            KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    // Conscrypt hashes the TLS transcript itself and signs it with NONEwithECDSA.
                    .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                    .setCertificateSubject(new X500Principal("CN=LocalLink Android"))
                    .setCertificateSerialNumber(new BigInteger(128,new SecureRandom()).add(BigInteger.ONE))
                    .setCertificateNotBefore(new Date(System.currentTimeMillis()-86400000L))
                    .setCertificateNotAfter(new Date(System.currentTimeMillis()+3650L*86400000L))
                    .build());
            generator.generateKeyPair();
        }
        return new TlsIdentity((PrivateKey)store.getKey(alias,null),(X509Certificate)store.getCertificate(alias));
    }
}
