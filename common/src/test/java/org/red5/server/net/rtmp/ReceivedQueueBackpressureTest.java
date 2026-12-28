package org.red5.server.net.rtmp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.red5.server.net.rtmp.codec.RTMP;
import org.red5.server.net.rtmp.message.Header;
import org.red5.server.net.rtmp.message.Packet;

/**
 * Verifies that a slow packet handler bounds the received packet backlog through read suspension and a hard limit (issue #479).
 */
public class ReceivedQueueBackpressureTest {

    private static class TrackingConnection extends StubRTMPConnection {

        final AtomicInteger suspends = new AtomicInteger(), resumes = new AtomicInteger();

        TrackingConnection() {
            super("backpressure");
        }

        @Override
        protected void suspendReceive() {
            suspends.incrementAndGet();
        }

        @Override
        protected void resumeReceive() {
            resumes.incrementAndGet();
        }
    }

    private static class BlockingHandler implements IRTMPHandler {

        final CountDownLatch release = new CountDownLatch(1);

        final AtomicInteger handled = new AtomicInteger();

        @Override
        public void connectionOpened(RTMPConnection conn) {
        }

        @Override
        public void messageReceived(RTMPConnection conn, Packet packet) throws Exception {
            release.await(10, TimeUnit.SECONDS);
            handled.incrementAndGet();
        }

        @Override
        public void messageSent(RTMPConnection conn, Packet packet) {
        }

        @Override
        public void connectionClosed(RTMPConnection conn) {
        }
    }

    @Test
    public void testSlowHandlerSuspendsAndResumesReads() throws Exception {
        TrackingConnection conn = new TrackingConnection();
        BlockingHandler handler = new BlockingHandler();
        conn.setHandler(handler);
        conn.setReceivedQueueHighWatermark(10_000);
        conn.setReceivedQueueLowWatermark(2_000);
        conn.setReceivedQueueMaxBytes(0);
        for (int i = 0; i < 50; i++) {
            conn.handleMessageReceived(packet(1_000));
        }
        // the handler is stuck on the first packet, the rest are queued
        assertTrue(conn.getReceivedQueueBytes() > 10_000);
        assertEquals("reads must be suspended once above the high watermark", 1, conn.suspends.get());
        assertEquals(0, conn.resumes.get());
        handler.release.countDown();
        for (int i = 0; i < 100 && handler.handled.get() < 50; i++) {
            Thread.sleep(20);
        }
        assertEquals(50, handler.handled.get());
        assertEquals(0, conn.getReceivedQueueBytes());
        assertEquals("reads must resume once drained below the low watermark", 1, conn.resumes.get());
        conn.close();
    }

    @Test
    public void testBacklogAboveMaximumClosesConnection() throws Exception {
        TrackingConnection conn = new TrackingConnection();
        BlockingHandler handler = new BlockingHandler();
        conn.setHandler(handler);
        conn.setReceivedQueueHighWatermark(0);
        conn.setReceivedQueueMaxBytes(20_000);
        for (int i = 0; i < 30 && !conn.isClosedByHandler(); i++) {
            conn.handleMessageReceived(packet(1_000));
        }
        assertTrue("a backlog above the maximum must close the connection", conn.isClosedByHandler());
        assertEquals(0, conn.suspends.get());
        handler.release.countDown();
    }

    @Test
    public void testFastHandlerNeverSuspends() throws Exception {
        TrackingConnection conn = new TrackingConnection();
        BlockingHandler handler = new BlockingHandler();
        handler.release.countDown();
        conn.setHandler(handler);
        for (int i = 0; i < 200; i++) {
            conn.handleMessageReceived(packet(1_000));
        }
        for (int i = 0; i < 100 && handler.handled.get() < 200; i++) {
            Thread.sleep(20);
        }
        assertEquals(200, handler.handled.get());
        assertEquals(0, conn.suspends.get());
        assertFalse(conn.isClosedByHandler());
        conn.close();
    }

    @Test
    public void testEmptyPacketsSuspendAndResumeReads() throws Exception {
        TrackingConnection conn = new TrackingConnection();
        BlockingHandler handler = new BlockingHandler();
        conn.setHandler(handler);
        conn.setReceivedQueueHighPackets(100);
        for (int i = 0; i < 200; i++) {
            conn.handleMessageReceived(packet(0));
        }
        assertEquals(0, conn.getReceivedQueueBytes());
        assertEquals("empty packets must count towards suspension", 1, conn.suspends.get());
        assertEquals(0, conn.resumes.get());
        handler.release.countDown();
        for (int i = 0; i < 100 && handler.handled.get() < 200; i++) {
            Thread.sleep(20);
        }
        assertEquals("packets must not be dropped", 200, handler.handled.get());
        assertEquals(1, conn.resumes.get());
        conn.close();
    }

    @Test
    public void testPacketCountAboveMaximumClosesConnection() throws Exception {
        TrackingConnection conn = new TrackingConnection();
        BlockingHandler handler = new BlockingHandler();
        conn.setHandler(handler);
        conn.setReceivedQueueMaxPackets(100);
        int sent = 0;
        while (sent < 1_000 && !conn.isClosedByHandler()) {
            conn.handleMessageReceived(packet(1));
            sent++;
        }
        assertTrue("a packet count above the maximum must close the connection", conn.isClosedByHandler());
        // one more than the limit, and one more again if the handler already took the first
        assertTrue("closed after " + sent, sent <= 102);
        handler.release.countDown();
    }

    @Test
    public void testReadsAreNeverLeftSuspended() throws Exception {
        TrackingConnection conn = new TrackingConnection();
        BlockingHandler handler = new BlockingHandler();
        handler.release.countDown();
        conn.setHandler(handler);
        // suspends and drains on nearly every packet, so a suspend that lands after its resume shows up
        conn.setReceivedQueueHighPackets(1);
        conn.setReceivedQueueMaxPackets(0);
        for (int i = 0; i < 50_000; i++) {
            conn.handleMessageReceived(packet(1));
        }
        for (int i = 0; i < 500 && handler.handled.get() < 50_000; i++) {
            Thread.sleep(20);
        }
        assertEquals(50_000, handler.handled.get());
        for (int i = 0; i < 50 && conn.receiveSuspended.get(); i++) {
            Thread.sleep(20);
        }
        assertFalse("reads must resume once the queue is empty", conn.receiveSuspended.get());
        assertEquals(conn.suspends.get(), conn.resumes.get());
        conn.close();
    }

    @Test
    public void testCloseReleasesQueuedPackets() throws Exception {
        RTMPMinaConnection conn = new RTMPMinaConnection();
        BlockingHandler handler = new BlockingHandler();
        conn.setHandler(handler);
        conn.setStateCode(RTMP.STATE_CONNECTED);
        for (int i = 0; i < 50; i++) {
            conn.handleMessageReceived(packet(1_000));
        }
        assertFalse(conn.receivedPacketQueue.isEmpty());
        conn.close();
        assertTrue("queued packets must be released while the handler is still busy", conn.receivedPacketQueue.isEmpty());
        handler.release.countDown();
    }

    private static Packet packet(int size) {
        Header header = new Header();
        header.setSize(size);
        return new Packet(header);
    }

}
