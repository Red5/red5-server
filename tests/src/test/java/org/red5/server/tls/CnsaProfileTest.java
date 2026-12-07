package org.red5.server.tls;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.Provider;
import java.security.Security;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Verifies what the opt-in CNSA TLS profile accepts. The profile changes JVM wide security settings, so the server runs in a child
 * JVM and this JVM stays untouched.
 */
public class CnsaProfileTest {

    private static final String PASSWORD = "changeit";

    private static final String AES256_13 = "TLS_AES_256_GCM_SHA384";

    private static final String AES256_12 = "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384";

    private static Path keystore, truststore;

    private static Server profile;

    @BeforeClass
    public static void startServer() throws Exception {
        keystore = Files.createTempDirectory("cnsa").resolve("ec384.p12");
        Process keytool = new ProcessBuilder(java("keytool"), "-genkeypair", "-alias", "server", "-keyalg", "EC", "-groupname", "secp384r1", "-sigalg", "SHA384withECDSA", "-validity", "2", "-dname", "CN=localhost", "-keystore", keystore.toString(), "-storetype", "PKCS12", "-storepass", PASSWORD).redirectErrorStream(true).start();
        String output = new String(keytool.getInputStream().readAllBytes());
        assertEquals("keytool failed: " + output, 0, keytool.waitFor());
        truststore = keystore.resolveSibling("truststore.p12");
        KeyStore ks = load(keystore);
        KeyStore ts = KeyStore.getInstance("PKCS12");
        ts.load(null, null);
        ts.setCertificateEntry("server", ks.getCertificate("server"));
        try (OutputStream out = Files.newOutputStream(truststore)) {
            ts.store(out, PASSWORD.toCharArray());
        }
        profile = new Server("-Dred5.tls.profile=cnsa", "-Djavax.net.ssl.trustStore=" + truststore, "-Djavax.net.ssl.trustStorePassword=" + PASSWORD, "-Djavax.net.ssl.trustStoreType=PKCS12");
    }

    @AfterClass
    public static void stopServer() throws Exception {
        if (profile != null) {
            profile.stop();
        }
    }

    @Test
    public void testOutboundConnectionsWork() {
        assertEquals("ok TLSv1.3", profile.outbound);
    }

    @Test
    public void testAcceptsPureMlKem1024() throws Exception {
        assertTrue(bouncyCastle(profile.https, "TLSv1.3", AES256_13, "MLKEM1024"));
    }

    @Test
    public void testAcceptsHybridSecP384r1MlKem1024() throws Exception {
        assertTrue(jdk(profile.https, "TLSv1.3", AES256_13, "SecP384r1MLKEM1024"));
    }

    @Test
    public void testRefusesClientWithoutCnsaGroup() throws Exception {
        assertFalse(jdk(profile.https, "TLSv1.3", AES256_13, "X25519MLKEM768", "x25519"));
    }

    @Test
    public void testRefusesAes128OnTls13() throws Exception {
        assertFalse(jdk(profile.https, "TLSv1.3", "TLS_AES_128_GCM_SHA256", "secp384r1"));
    }

    @Test
    public void testTls12KeepsOnlyAes256Gcm() throws Exception {
        assertTrue(jdk(profile.https, "TLSv1.2", AES256_12, "secp384r1"));
        assertFalse(jdk(profile.https, "TLSv1.2", "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256", "secp384r1"));
    }

    @Test
    public void testOnlyAes256GcmSuitesAreOffered() {
        // TLS_AES_256_GCM_SHA384, the ECDHE ECDSA and RSA AES-256-GCM suites, and the renegotiation marker
        Set<String> allowed = Set.of("1302", "c02c", "c030", "00ff");
        Set<String> extra = new TreeSet<>(profile.suites);
        extra.removeAll(allowed);
        assertEquals("suite ids that should be disabled", Set.of(), extra);
        assertTrue(profile.suites.containsAll(Set.of("1302", "c02c", "c030")));
    }

    @Test
    public void testRefusesChaChaAndOtherCiphers() throws Exception {
        for (int port : new int[] { profile.https, profile.rtmps }) {
            assertFalse(jdk(port, "TLSv1.2", "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256", "secp384r1"));
            assertFalse(bouncyCastle(port, "TLSv1.2", "TLS_ECDHE_ECDSA_WITH_AES_128_CCM", "secp384r1"));
            assertFalse(bouncyCastle(port, "TLSv1.2", "TLS_ECDHE_ECDSA_WITH_CAMELLIA_256_CBC_SHA384", "secp384r1"));
        }
        assertFalse(jdk(profile.https, "TLSv1.3", "TLS_CHACHA20_POLY1305_SHA256", "secp384r1"));
    }

    @Test
    public void testSignaturesBelowSha384AreNotOffered() {
        for (String offered : List.of(profile.clientSchemes, profile.serverSchemes)) {
            assertTrue(offered, offered.contains("SHA384withECDSA"));
            assertFalse(offered, offered.contains("SHA1") || offered.contains("SHA224") || offered.contains("SHA256"));
        }
    }

    @Test
    public void testOperatorSignatureSchemesAreKept() throws Exception {
        Server server = new Server("-Dred5.tls.profile=cnsa", "-Djdk.tls.server.SignatureSchemes=ecdsa_secp384r1_sha384,ecdsa_secp256r1_sha256");
        try {
            assertTrue(server.serverSchemes, server.serverSchemes.contains("SHA256withECDSA"));
        } finally {
            server.stop();
        }
    }

    @Test
    public void testRtmpsContextUsesTheProfile() throws Exception {
        assertTrue(jdk(profile.rtmps, "TLSv1.2", AES256_12, "secp384r1"));
        assertFalse(jdk(profile.rtmps, "TLSv1.2", "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256", "secp384r1"));
    }

    @Test
    public void testOperatorNamedGroupsAreKept() throws Exception {
        Server server = new Server("-Dred5.tls.profile=cnsa", "-Djdk.tls.namedGroups=secp384r1");
        try {
            assertTrue(jdk(server.https, "TLSv1.3", AES256_13, "secp384r1"));
            assertFalse(bouncyCastle(server.https, "TLSv1.3", AES256_13, "MLKEM1024"));
        } finally {
            server.stop();
        }
    }

    @Test
    public void testNothingChangesWithoutTheProperty() {
        assertFalse(CnsaProfile.applyFromSystemProperty());
        assertNull(Security.getProvider("BCJSSE"));
    }

    @Test
    public void testUnknownProfileIsRejected() {
        System.setProperty(CnsaProfile.PROPERTY, "cnsa2");
        try {
            CnsaProfile.applyFromSystemProperty();
            fail("a misspelled profile must not be ignored");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("cnsa2"));
        } finally {
            System.clearProperty(CnsaProfile.PROPERTY);
        }
    }

    private static boolean jdk(int port, String protocol, String suite, String... groups) throws Exception {
        return handshake(SSLContext.getInstance("TLS"), TrustManagerFactory.getInstance("PKIX"), port, protocol, suite, groups);
    }

    /**
     * Client using Bouncy Castle without registering it, for the groups the JDK lacks.
     */
    private static boolean bouncyCastle(int port, String protocol, String suite, String... groups) throws Exception {
        Provider provider = new BouncyCastleJsseProvider(new BouncyCastleProvider());
        return handshake(SSLContext.getInstance("TLS", provider), TrustManagerFactory.getInstance("PKIX", provider), port, protocol, suite, groups);
    }

    private static boolean handshake(SSLContext context, TrustManagerFactory trust, int port, String protocol, String suite, String... groups) throws Exception {
        trust.init(load(truststore));
        context.init(null, trust.getTrustManagers(), null);
        try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(10000);
            SSLParameters params = socket.getSSLParameters();
            params.setProtocols(new String[] { protocol });
            params.setCipherSuites(new String[] { suite });
            params.setNamedGroups(groups);
            socket.setSSLParameters(params);
            socket.startHandshake();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static KeyStore load(Path store) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) {
            ks.load(in, PASSWORD.toCharArray());
        }
        return ks;
    }

    private static String java(String tool) {
        return System.getProperty("java.home") + File.separator + "bin" + File.separator + tool;
    }

    private static final class Server {

        private final Process process;

        private int https, rtmps;

        private String outbound;

        private Set<String> suites = Set.of();

        private String clientSchemes, serverSchemes;

        Server(String... options) throws Exception {
            List<String> command = new ArrayList<>(List.of(java("java")));
            command.addAll(List.of(options));
            command.addAll(List.of("-cp", System.getProperty("java.class.path"), CnsaProfileTestServer.class.getName(), keystore.toString(), PASSWORD, truststore.toString()));
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            BufferedReader out = new BufferedReader(new InputStreamReader(process.getInputStream()));
            StringBuilder seen = new StringBuilder();
            for (String line = out.readLine(); line != null; line = out.readLine()) {
                if (line.startsWith("OUTBOUND ")) {
                    outbound = line.substring("OUTBOUND ".length());
                }
                if (line.startsWith("SUITES ")) {
                    suites = Set.of(line.substring("SUITES ".length()).split(","));
                }
                if (line.startsWith("CLIENT-SCHEMES ")) {
                    clientSchemes = line.substring("CLIENT-SCHEMES ".length());
                }
                if (line.startsWith("SERVER-SCHEMES ")) {
                    serverSchemes = line.substring("SERVER-SCHEMES ".length());
                }
                if (line.startsWith("PORTS ")) {
                    String[] ports = line.split(" ");
                    https = Integer.parseInt(ports[1]);
                    rtmps = Integer.parseInt(ports[2]);
                    // keep draining so the child never blocks on a full pipe
                    Thread drain = new Thread(() -> out.lines().forEach(l -> {
                    }));
                    drain.setDaemon(true);
                    drain.start();
                    return;
                }
                seen.append(line).append('\n');
            }
            throw new IllegalStateException("test server did not start:\n" + seen);
        }

        void stop() throws Exception {
            process.getOutputStream().close();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        }

    }

}
