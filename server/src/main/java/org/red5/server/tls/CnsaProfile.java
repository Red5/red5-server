package org.red5.server.tls;

import java.security.Security;

import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opt-in TLS settings that follow CNSA 2.0 as closely as the available libraries allow. The settings apply to every TLS connection
 * in the JVM, outbound ones included, and must be applied before the first one is set up.
 * <p>
 * Bouncy Castle becomes the TLS provider, key exchange is limited to ML-KEM-1024, its P-384 hybrid and P-384, only AES-256-GCM
 * suites with an ephemeral key exchange stay enabled and signatures need SHA-384 or stronger. Code that names another TLS provider is
 * not affected. Certificate key sizes are not enforced, nor is the signature hash of the server's own certificate. It is not a CNSA 2.0 compliance claim: ML-DSA-87 certificates do not work
 * yet.
 * </p>
 */
public final class CnsaProfile {

    /** System property selecting a TLS profile; the only value is "cnsa". */
    public static final String PROPERTY = "red5.tls.profile";

    /** Key exchange groups in order of preference; secp384r1 is the classical fallback, and the only one TLS 1.2 can use. */
    private static final String NAMED_GROUPS = "MLKEM1024,SecP384r1MLKEM1024,secp384r1";

    /** Signature schemes using SHA-384 or stronger; certificate chains received from peers must be signed with them too. */
    private static final String SIGNATURE_SCHEMES = "mldsa87,ecdsa_secp384r1_sha384,ecdsa_secp521r1_sha512,rsa_pss_rsae_sha384,rsa_pss_rsae_sha512,rsa_pss_pss_sha384,rsa_pss_pss_sha512,rsa_pkcs1_sha384,rsa_pkcs1_sha512";

    /**
     * Everything that is not AES-256-GCM with an ephemeral key exchange. Bouncy Castle matches these names, not the JDK's wildcards.
     */
    private static final String DISABLED = "AES_128_GCM, AES_128_CBC, AES_256_CBC, AES_128_CCM, AES_128_CCM_8, AES_256_CCM, AES_256_CCM_8, ChaCha20-Poly1305, 3DES_EDE_CBC, NULL, " + "ARIA_128_CBC, ARIA_256_CBC, ARIA_128_GCM, ARIA_256_GCM, CAMELLIA_128_CBC, CAMELLIA_256_CBC, CAMELLIA_128_GCM, CAMELLIA_256_GCM, SEED_CBC, SM4_CBC, SM4_CCM, SM4_GCM, "
            + "TLS_AES_128_GCM_SHA256, TLS_AES_128_CCM_SHA256, TLS_AES_128_CCM_8_SHA256, TLS_CHACHA20_POLY1305_SHA256, TLS_SM4_GCM_SM3, TLS_SM4_CCM_SM3, " + "TLS_RSA_WITH_AES_256_GCM_SHA384, TLS_DHE_RSA_WITH_AES_256_GCM_SHA384, TLS_DHE_DSS_WITH_AES_256_GCM_SHA384";

    private static Logger log = LoggerFactory.getLogger(CnsaProfile.class);

    private CnsaProfile() {
    }

    /**
     * Applies the profile named by {@link #PROPERTY}.
     *
     * @return true if a profile was applied
     * @throws IllegalArgumentException if the property names an unknown profile
     */
    public static boolean applyFromSystemProperty() {
        String profile = System.getProperty(PROPERTY);
        if (profile == null || profile.isBlank()) {
            return false;
        }
        if (!"cnsa".equalsIgnoreCase(profile.trim())) {
            // the launcher reports startup failures only on the console, so put the reason in the log too
            log.error("Unknown {}: {}, not starting", PROPERTY, profile);
            throw new IllegalArgumentException("Unknown " + PROPERTY + ": " + profile);
        }
        apply();
        return true;
    }

    private static void apply() {
        Security.setProperty("jdk.tls.disabledAlgorithms", Security.getProperty("jdk.tls.disabledAlgorithms") + ", " + DISABLED);
        // an operator's own lists win
        setIfAbsent("jdk.tls.namedGroups", NAMED_GROUPS);
        setIfAbsent("jdk.tls.client.SignatureSchemes", SIGNATURE_SCHEMES);
        setIfAbsent("jdk.tls.server.SignatureSchemes", SIGNATURE_SCHEMES);
        // Bouncy Castle supplies TLS and the algorithms Java lacks. It goes last as a crypto provider, so that record encryption stays
        // on Java's hardware accelerated AES-GCM; handing it to the TLS provider instead is more than ten times slower
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        Security.insertProviderAt(new BouncyCastleJsseProvider(), 1);
        // Bouncy Castle asks key managers for types such as "EC/secp384r1", which SunX509 does not understand
        Security.setProperty("ssl.KeyManagerFactory.algorithm", "PKIX");
        log.info("CNSA TLS profile applied, named groups: {}", System.getProperty("jdk.tls.namedGroups"));
    }

    private static void setIfAbsent(String name, String value) {
        if (System.getProperty(name) == null) {
            System.setProperty(name, value);
        }
    }

}
