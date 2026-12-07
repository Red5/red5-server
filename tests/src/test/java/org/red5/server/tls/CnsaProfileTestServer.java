package org.red5.server.tls;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;

import javax.net.ssl.SSLContext;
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

    public static void main(String[] args) throws Exception {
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
        System.out.println("PORTS " + connector.getLocalPort() + " " + rtmps.getLocalAddress().getPort());
        // run until the test closes our input
        System.in.read();
        System.exit(0);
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
