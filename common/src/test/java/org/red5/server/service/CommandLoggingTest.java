package org.red5.server.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.List;
import java.util.Map;

import org.apache.mina.core.buffer.IoBuffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.red5.io.amf.Output;
import org.red5.io.object.Serializer;
import org.red5.io.utils.ConversionUtils;
import org.red5.server.AttributeStore;
import org.red5.server.net.rtmp.StubRTMPConnection;
import org.red5.server.net.rtmp.codec.RTMPProtocolDecoder;
import org.red5.server.net.rtmp.event.Invoke;
import org.red5.server.net.rtmp.message.Constants;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Stream keys and credentials arrive as arguments of RTMP commands, so arguments must not be logged at any level.
 */
public class CommandLoggingTest {

    private static final String SECRET = "hunter2";

    private final Logger logger = (Logger) LoggerFactory.getLogger("org.red5");

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private Level level;

    /** Target of the calls */
    public static class Service {

        public void publish(String name, String mode) {
            // only looked up, never called
        }
    }

    @Before
    public void setUp() {
        level = logger.getLevel();
        logger.setLevel(Level.TRACE);
        appender.start();
        logger.addAppender(appender);
    }

    @After
    public void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(level);
    }

    @Test
    public void testCallDescribesArgumentsByType() {
        Call call = new Call("publish", new Object[] { "s1?key=" + SECRET, 5, null });
        assertEquals("Service: null Method: publish Num Params: 3 0: java.lang.String 1: java.lang.Integer 2: null", call.toString());
    }

    @Test
    public void testDecodedCommandsAreNotLogged() {
        decode("connect", 1, Map.of("app", "live?token=" + SECRET, "tcUrl", "rtmp://localhost/live?token=" + SECRET), "user", SECRET);
        Invoke publish = decode("publish", 2, null, "s1?key=" + SECRET, "live");
        assertEquals("s1?key=" + SECRET, publish.getCall().getArguments()[0]);
        assertNothingLeaked();
    }

    @Test
    public void testUndecodableBufferIsNotLogged() {
        StubRTMPConnection conn = new StubRTMPConnection("broken");
        // a chunk that claims to be larger than any packet allowed
        IoBuffer in = IoBuffer.allocate(64);
        in.put(new byte[] { 3, 0, 0, 0, (byte) 0xff, (byte) 0xff, (byte) 0xff, 20, 0, 0, 0, 0 }).put(SECRET.getBytes()).flip();
        new RTMPProtocolDecoder().decodeBuffer(conn, in);
        assertNothingLeaked();
    }

    @Test
    public void testServiceLookupDoesNotLogArguments() {
        Call call = new Call("publish", new Object[] { "s1?key=" + SECRET, "live" });
        ReflectionUtils.findMethod(new StubRTMPConnection("lookup"), call, new Service(), "publish");
        ReflectionUtils.findMethod(new Service(), "missing", List.of(SECRET));
        ConversionUtils.convert("s1?key=" + SECRET, String.class);
        assertNothingLeaked();
    }

    @Test
    public void testAttributeValuesAreNotLogged() {
        AttributeStore store = new AttributeStore();
        store.setAttribute("key", SECRET);
        store.setAttribute("key", SECRET + "-new");
        assertNothingLeaked();
    }

    private static Invoke decode(String method, Object... values) {
        IoBuffer buf = IoBuffer.allocate(256).setAutoExpand(true);
        Output out = new Output(buf);
        out.writeString(method);
        for (Object value : values) {
            Serializer.serialize(out, value);
        }
        buf.flip();
        int size = buf.limit();
        // one chunk on channel 3 with a full header
        IoBuffer in = IoBuffer.allocate(size + 12);
        in.put(new byte[] { 3, 0, 0, 0, 0, (byte) (size >> 8), (byte) size, Constants.TYPE_INVOKE, 0, 0, 0, 0 }).put(buf).flip();
        StubRTMPConnection conn = new StubRTMPConnection(method);
        conn.getState().setReadChunkSize(4096);
        return (Invoke) new RTMPProtocolDecoder().decodePacket(conn, conn.getDecoderState(), in).getMessage();
    }

    private void assertNothingLeaked() {
        assertFalse("nothing was logged", appender.list.isEmpty());
        // buffers are logged as hex
        StringBuilder hex = new StringBuilder();
        SECRET.chars().forEach(c -> hex.append(Integer.toHexString(c)));
        assertEquals(List.of(), appender.list.stream().filter(e -> e.getFormattedMessage().contains(SECRET) || e.getFormattedMessage().contains(hex)).map(e -> e.getLevel() + " " + e.getLoggerName() + ": " + e.getMessage()).distinct().toList());
    }
}
