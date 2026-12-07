package org.red5.io.tls;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * The trust validator must only change when a TLS profile asks for it.
 */
public class TLSFactoryAlgorithmTest {

    @Test
    public void testTrustValidatorUnchangedWithoutProfile() {
        assertEquals("SunX509", TLSFactory.trustAlgorithm());
    }

    @Test
    public void testTrustValidatorFollowsTheJvmDefaultWithProfile() {
        System.setProperty("red5.tls.profile", "cnsa");
        try {
            assertEquals("PKIX", TLSFactory.trustAlgorithm());
        } finally {
            System.clearProperty("red5.tls.profile");
        }
    }

}
