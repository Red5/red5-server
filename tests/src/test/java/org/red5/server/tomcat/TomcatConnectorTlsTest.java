package org.red5.server.tomcat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.apache.catalina.connector.Connector;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Verifies the TLS versions and cipher suites a {@link TomcatConnector} accepts.
 */
public class TomcatConnectorTlsTest {

    private File dir;

    private File certFile;

    private File keyFile;

    private Connector connector;

    @Before
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("tomcat-tls").toFile();
        certFile = new File(dir, "cert.pem");
        keyFile = new File(dir, "key.pem");
        Process p = new ProcessBuilder("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-subj", "/CN=localhost", "-keyout", keyFile.getAbsolutePath(), "-out", certFile.getAbsolutePath()).redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        assumeTrue("openssl not available to generate a test certificate", p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0);
    }

    @After
    public void tearDown() throws Exception {
        stopConnector();
        for (File f : dir.listFiles()) {
            f.delete();
        }
        dir.delete();
    }

    @Test
    public void testDefaultAcceptsTls13() throws Exception {
        assertTrue(handshake(props(), "TLSv1.3"));
    }

    @Test
    public void testDefaultAcceptsTls12() throws Exception {
        assertTrue(handshake(props(), "TLSv1.2"));
    }

    @Test
    public void testDefaultEnablesOnly12And13() throws Exception {
        start(props());
        assertEquals(Set.of("TLSv1.2", "TLSv1.3"), Set.of(connector.getProtocolHandler().findSslHostConfigs()[0].getEnabledProtocols()));
    }

    @Test
    public void testProtocolsPropertyRestricts() throws Exception {
        Map<String, String> props = props("protocols", "TLSv1.3");
        assertFalse(handshake(props, "TLSv1.2"));
        assertTrue(handshake(props, "TLSv1.3"));
    }

    @Test
    public void testProtocolsWithSpaces() throws Exception {
        Map<String, String> props = props("protocols", "TLSv1.2, TLSv1.3");
        assertTrue(handshake(props, "TLSv1.2"));
        assertTrue(handshake(props, "TLSv1.3"));
    }

    @Test
    public void testCiphersRestrictTls12() throws Exception {
        Map<String, String> props = props("ciphers", "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384");
        assertFalse(handshake(props, "TLSv1.2", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"));
        assertTrue(handshake(props, "TLSv1.2", "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384"));
        assertTrue(handshake(props, "TLSv1.3"));
    }

    @Test
    public void testTls13NameInCiphersKeepsTls13() throws Exception {
        assertTrue(handshake(props("ciphers", "TLS_AES_256_GCM_SHA384"), "TLSv1.3"));
    }

    @Test
    public void testUnusableTls12CiphersAreReported() throws Exception {
        for (String ciphers : new String[] { "TLS_AES_256_GCM_SHA384", "TLS_RSA_WITH_AES_128_CBC_SHA256", "NOT_A_SUITE" }) {
            assertEquals(ciphers, 1, cipherErrors(props("ciphers", ciphers)));
        }
    }

    @Test
    public void testUsableOrIrrelevantCiphersAreNotReported() throws Exception {
        assertEquals(0, cipherErrors(props()));
        assertEquals(0, cipherErrors(props("ciphers", "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384")));
        Map<String, String> tls13Only = props("ciphers", "TLS_AES_256_GCM_SHA384");
        tls13Only.put("protocols", "TLSv1.3");
        assertEquals(0, cipherErrors(tls13Only));
    }

    /**
     * Starts a connector and counts the errors logged about its cipher list.
     */
    private long cipherErrors(Map<String, String> props) throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(TomcatConnector.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            start(props);
            return appender.list.stream().filter(e -> e.getLevel() == Level.ERROR && e.getFormattedMessage().contains("TLSv1.2 clients cannot connect")).count();
        } finally {
            logger.detachAppender(appender);
        }
    }

    private Map<String, String> props() {
        Map<String, String> props = new HashMap<>();
        props.put("certificateFile", certFile.getAbsolutePath());
        props.put("certificateKeyFile", keyFile.getAbsolutePath());
        return props;
    }

    private Map<String, String> props(String key, String value) {
        Map<String, String> props = props();
        props.put(key, value);
        return props;
    }

    private void start(Map<String, String> props) throws Exception {
        stopConnector();
        TomcatConnector tc = new TomcatConnector();
        tc.setProtocol("org.apache.coyote.http11.Http11Nio2Protocol");
        tc.setAddress("127.0.0.1:0");
        tc.setSecure(true);
        tc.setConnectionProperties(props);
        connector = tc.getConnector();
        connector.init();
        connector.start();
        assertTrue("connector did not bind", connector.getLocalPort() > 0);
    }

    private void stopConnector() throws Exception {
        if (connector != null) {
            connector.stop();
            connector.destroy();
            connector = null;
        }
    }

    /**
     * Starts a connector and reports whether a client limited to one protocol, and optionally to some suites, can handshake.
     */
    private boolean handshake(Map<String, String> props, String clientProtocol, String... clientSuites) throws Exception {
        start(props);
        // trust anything, only protocol and suite negotiation is under test
        TrustManager[] trustAll = new TrustManager[] { new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        } };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, trustAll, null);
        try (SSLSocket socket = (SSLSocket) ctx.getSocketFactory().createSocket(InetAddress.getByName("127.0.0.1"), connector.getLocalPort())) {
            socket.setSoTimeout(10000);
            socket.setEnabledProtocols(new String[] { clientProtocol });
            if (clientSuites.length > 0) {
                socket.setEnabledCipherSuites(clientSuites);
            }
            socket.startHandshake();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

}
