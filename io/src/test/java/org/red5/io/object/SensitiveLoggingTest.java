package org.red5.io.object;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Vector;

import org.apache.mina.core.buffer.IoBuffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Values passing through AMF can be passwords or tokens, so they must not be logged at any level.
 */
public class SensitiveLoggingTest {

    private static final String SECRET = "hunter2-secret";

    private static final double SECRET_NUMBER = 73190246.5;

    private final Logger logger = (Logger) LoggerFactory.getLogger("org.red5.io");

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    // has a level of its own in the test configuration
    private final Logger objectLogger = (Logger) LoggerFactory.getLogger("org.red5.io.object");

    private Level level, objectLevel;

    public static class Credentials {

        public String password = SECRET;

        @Override
        public String toString() {
            return "Credentials " + password;
        }
    }

    @Before
    public void setUp() {
        level = logger.getLevel();
        objectLevel = objectLogger.getLevel();
        logger.setLevel(Level.TRACE);
        objectLogger.setLevel(Level.TRACE);
        appender.start();
        logger.addAppender(appender);
    }

    @After
    public void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(level);
        objectLogger.setLevel(objectLevel);
    }

    @Test
    public void testAmf0ValuesAreNotLogged() {
        for (Object value : values()) {
            IoBuffer buf = IoBuffer.allocate(256).setAutoExpand(true);
            Serializer.serialize(new org.red5.io.amf.Output(buf), value);
            buf.flip();
            Deserializer.deserialize(new org.red5.io.amf.Input(buf), Object.class);
        }
        assertNothingLeaked();
    }

    @Test
    public void testAmf3ValuesAreNotLogged() {
        for (Object value : values()) {
            IoBuffer buf = IoBuffer.allocate(256).setAutoExpand(true);
            org.red5.io.amf3.Output out = new org.red5.io.amf3.Output(buf);
            out.enforceAMF3();
            Serializer.serialize(out, value);
            buf.flip();
            org.red5.io.amf3.Input in = new org.red5.io.amf3.Input(buf);
            in.enforceAMF3();
            Deserializer.deserialize(in, Object.class);
        }
        Vector<Double> numbers = new Vector<>(List.of(SECRET_NUMBER));
        new org.red5.io.amf3.Output(IoBuffer.allocate(256).setAutoExpand(true)).writeVectorNumber(numbers);
        assertNothingLeaked();
    }

    private static List<Object> values() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("password", SECRET);
        map.put("nested", new LinkedHashMap<>(Map.of("token", SECRET, "pin", SECRET_NUMBER)));
        return Arrays.asList(SECRET, SECRET_NUMBER, map, List.of(SECRET), new Object[] { SECRET }, new String[] { SECRET }, new double[] { SECRET_NUMBER }, new Vector<Object>(List.of(SECRET)), new Credentials());
    }

    private void assertNothingLeaked() {
        assertFalse("nothing was logged", appender.list.isEmpty());
        String number = String.valueOf(SECRET_NUMBER);
        List<String> leaks = appender.list.stream().filter(e -> e.getFormattedMessage().contains(SECRET) || e.getFormattedMessage().contains(number)).map(e -> e.getLoggerName() + ": " + e.getMessage()).distinct().toList();
        assertEquals(List.of(), leaks);
    }
}
