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
 * Bouncy Castle becomes the TLS provider, key exchange is limited to ML-KEM-1024, its P-384 hybrid and P-384, and only AES-256-GCM
 * suites stay enabled. It is not a CNSA 2.0 compliance claim: ML-DSA-87 certificates do not work yet.
 * </p>
 */
public final class CnsaProfile {

    /** System property selecting a TLS profile; the only value is "cnsa". */
    public static final String PROPERTY = "red5.tls.profile";

    /** Key exchange groups in order of preference; secp384r1 is the classical fallback, and the only one TLS 1.2 can use. */
    private static final String NAMED_GROUPS = "MLKEM1024,SecP384r1MLKEM1024,secp384r1";

    private static final String DISABLED = "TLS_AES_128_GCM_SHA256, TLS_CHACHA20_POLY1305_SHA256, TLS_AES_128_CCM_SHA256, TLS_AES_128_CCM_8_SHA256, AES_128_GCM, AES_128_CBC, AES_256_CBC, CHACHA20_POLY1305";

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
            throw new IllegalArgumentException("Unknown " + PROPERTY + ": " + profile);
        }
        apply();
        return true;
    }

    private static void apply() {
        Security.setProperty("jdk.tls.disabledAlgorithms", Security.getProperty("jdk.tls.disabledAlgorithms") + ", " + DISABLED);
        // an operator's own list wins
        if (System.getProperty("jdk.tls.namedGroups") == null) {
            System.setProperty("jdk.tls.namedGroups", NAMED_GROUPS);
        }
        Security.insertProviderAt(new BouncyCastleJsseProvider(new BouncyCastleProvider()), 1);
        // Bouncy Castle asks key managers for types such as "EC/secp384r1", which SunX509 does not understand
        Security.setProperty("ssl.KeyManagerFactory.algorithm", "PKIX");
        log.info("CNSA TLS profile applied, named groups: {}", System.getProperty("jdk.tls.namedGroups"));
    }

}
