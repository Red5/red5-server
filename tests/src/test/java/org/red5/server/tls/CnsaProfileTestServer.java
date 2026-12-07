package org.red5.server.tls;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import org.apache.catalina.connector.Connector;
import org.apache.mina.core.service.IoHandlerAdapter;
import org.apache.mina.filter.ssl.SslFilter;
import org.apache.mina.transport.socket.nio.NioSocketAcceptor;
import org.red5.io.tls.TLSFactory;
import org.red5.server.tomcat.TomcatConnector;

/**
 * Child JVM for {@link CnsaProfileTest}: applies the profile, then serves HTTPS the way Tomcat is set up and TLS the way RTMPS is.
 * Arguments are the PKCS12 keystore, the password of both stores, and the PKCS12 truststore.
 */
public class CnsaProfileTestServer {

    public static void main(String[] args) {
        try {
            serve(args);
        } catch (Throwable t) {
            // listener threads would otherwise keep a failed server alive and leave the test waiting
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static void serve(String[] args) throws Exception {
        CnsaProfile.applyFromSystemProperty();
        TomcatConnector https = new TomcatConnector();
        https.setProtocol("org.apache.coyote.http11.Http11Nio2Protocol");
        https.setAddress("127.0.0.1:0");
        https.setSecure(true);
        // the shipped configuration also names a truststore, which must hold a trusted certificate
        https.setConnectionProperties(Map.of("keystoreFile", args[0], "keystorePass", args[1], "keystoreType", "PKCS12", "truststoreFile", args[2], "truststorePass", args[1], "truststoreType", "PKCS12"));
        Connector connector = https.getConnector();
        connector.init();
        connector.start();
        SSLContext context = TLSFactory.getTLSContext("PKCS12", args[1], args[0], args[1], args[2]);
        SslFilter filter = new SslFilter(context);
        filter.setEnabledProtocols("TLSv1.2");
        NioSocketAcceptor rtmps = new NioSocketAcceptor();
        rtmps.getFilterChain().addLast("ssl", filter);
        rtmps.setHandler(new IoHandlerAdapter());
        rtmps.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        System.out.println("OUTBOUND " + outbound(connector.getLocalPort()));
        System.out.println("SUITES " + offeredSuites());
        printSignatureSchemes(args);
        System.out.println("PORTS " + connector.getLocalPort() + " " + rtmps.getLocalAddress().getPort());
        // run until the test closes our input
        System.in.read();
        System.exit(0);
    }

    /**
     * Handshakes with client authentication requested, so that each side receives the signature schemes the other one offers. Bouncy
     * Castle only reports them in its log: "[server ...] peer signature_algorithms: ..." is what the client offered.
     */
    private static void printSignatureSchemes(String[] args) throws Exception {
        Map<String, String> received = new ConcurrentHashMap<>();
        Logger bc = Logger.getLogger("org.bouncycastle.jsse");
        bc.setLevel(Level.ALL);
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                String message = String.valueOf(record.getMessage());
                int at = message.indexOf(" peer signature_algorithms: ");
                if (at > 0) {
                    String offeredBy = message.startsWith("[server ") ? "CLIENT" : "SERVER";
                    received.put(offeredBy, message.substring(at + " peer signature_algorithms: ".length()));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        capture.setLevel(Level.ALL);
        bc.addHandler(capture);
        SSLContext context = TLSFactory.getTLSContext("PKCS12", args[1], args[0], args[1], args[2]);
        try (SSLServerSocket listener = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            listener.setWantClientAuth(true);
            listener.setEnabledProtocols(new String[] { "TLSv1.2" });
            CompletableFuture<Void> accept = CompletableFuture.runAsync(() -> {
                try (SSLSocket accepted = (SSLSocket) listener.accept()) {
                    accepted.startHandshake();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            });
            try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(InetAddress.getLoopbackAddress(), listener.getLocalPort())) {
                socket.startHandshake();
                accept.get(10, TimeUnit.SECONDS);
            }
        }
        bc.removeHandler(capture);
        bc.setLevel(null);
        System.out.println("SERVER-SCHEMES " + received.getOrDefault("SERVER", "none"));
        System.out.println("CLIENT-SCHEMES " + received.getOrDefault("CLIENT", "none"));
    }

    /**
     * Suite ids in the ClientHello of a client that has every supported suite switched on, which is what survives the restrictions.
     */
    private static String offeredSuites() throws Exception {
        SSLEngine engine = SSLContext.getDefault().createSSLEngine("localhost", 443);
        engine.setUseClientMode(true);
        engine.setEnabledCipherSuites(engine.getSupportedCipherSuites());
        ByteBuffer hello = ByteBuffer.allocate(65536);
        engine.wrap(ByteBuffer.allocate(0), hello);
        hello.flip();
        // record header, handshake header, version and random come before the session id
        hello.position(5 + 4 + 2 + 32);
        hello.position(hello.position() + 1 + (hello.get(hello.position()) & 0xff));
        List<String> ids = new ArrayList<>();
        for (int left = hello.getShort() & 0xffff; left > 0; left -= 2) {
            ids.add(String.format("%04x", hello.getShort() & 0xffff));
        }
        return String.join(",", ids);
    }

    /**
     * Connects with the JVM's default client settings, trusting the store named by javax.net.ssl.trustStore.
     */
    private static String outbound(int port) {
        try (SSLSocket socket = (SSLSocket) SSLSocketFactory.getDefault().createSocket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(10000);
            socket.startHandshake();
            return "ok " + socket.getSession().getProtocol();
        } catch (Exception e) {
            return "failed " + e;
        }
    }

}
