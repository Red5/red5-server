package org.red5.server.net.rtmps;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;
import org.red5.io.tls.TLSFactory;

/**
 * Verifies the TLS versions RTMPS offers by default.
 */
public class RTMPSTlsDefaultsTest {

    @Test
    public void testDefaultProtocols() {
        assertArrayEquals(new String[] { "TLSv1.3", "TLSv1.2" }, new RTMPSMinaIoHandler().getProtocols());
    }

    @Test
    public void testContextProtocol() {
        assertEquals("TLS", TLSFactory.PROTOCOL_VERSION);
    }

}
