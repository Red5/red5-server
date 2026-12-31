package org.red5.io.object;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.mina.core.buffer.IoBuffer;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.red5.io.AllowClasses;
import org.red5.io.PropertyExpressionBean;
import org.red5.io.amf.Input;
import org.red5.io.utils.ConversionUtils;

/**
 * Verifies that member names received from a client are only used as plain property names and never as commons-beanutils property
 * expressions, which can call two-argument setters and walk through nested objects.
 */
public class PropertyNameFilterTest {

    private static final String[] EXPRESSIONS = { "entry(x)", "entry(x.y)", "item[0]", "child.name" };

    /** no allow-list: these tests are about the protection that is left when it admits a class */
    @Rule
    public AllowClasses allowClasses = new AllowClasses();

    @Before
    public void setUp() {
        PropertyExpressionBean.CALLS.clear();
    }

    @Test
    public void testAmf0() {
        assertOnlyPlainNamesApplied(decode(amf0Object()));
    }

    @Test
    public void testAmf3SealedMembers() {
        assertOnlyPlainNamesApplied(decode(amf3Object(true)));
    }

    @Test
    public void testAmf3DynamicMembers() {
        assertOnlyPlainNamesApplied(decode(amf3Object(false)));
    }

    @Test
    public void testMapToBean() {
        Map<String, Object> source = new LinkedHashMap<>();
        for (String name : EXPRESSIONS) {
            source.put(name, "bad");
        }
        source.put("name", "good");
        assertOnlyPlainNamesApplied(ConversionUtils.convertMapToBean(source, PropertyExpressionBean.class));
    }

    @Test
    public void testExpressionLanguageClassesAreDenied() {
        for (String name : new String[] { "jakarta.el.ELProcessor", "jakarta.el.ELManager", "jakarta.servlet.jsp.el.ImportELResolver" }) {
            assertFalse(String.format("Class creation should NOT be allowed: '%s'", name), Deserializer.classAllowed(name));
        }
    }

    @Test
    public void testBundledLibraryClassesAreDenied() {
        for (String name : new String[] { "com.github.benmanes.caffeine.cache.stats.ConcurrentStatsCounter", "com.google.gson.Gson", "io.micrometer.observation.ObservationTextPublisher", "net.minidev.json.parser.JSONParser", "net.sourceforge.jaad.aac.SampleBuffer", "org.jcodec.api.transcode.TranscodeMain", "org.objectweb.asm.ByteVector" }) {
            assertFalse(String.format("Class creation should NOT be allowed: '%s'", name), Deserializer.classAllowed(name));
        }
    }

    private static void assertOnlyPlainNamesApplied(Object result) {
        assertEquals(PropertyExpressionBean.class, result.getClass());
        assertEquals("Property expressions must not be evaluated", Collections.emptyList(), PropertyExpressionBean.CALLS);
        // the members after the refused ones are still read from the right position and applied
        assertEquals("good", ((PropertyExpressionBean) result).getName());
    }

    private static Object decode(IoBuffer buf) {
        return Deserializer.deserialize(new Input(buf), Object.class);
    }

    private static IoBuffer amf0Object() {
        IoBuffer buf = IoBuffer.allocate(256).setAutoExpand(true);
        buf.put((byte) 0x10);
        putAmf0String(buf, PropertyExpressionBean.class.getName());
        for (String name : EXPRESSIONS) {
            putAmf0String(buf, name);
            buf.put((byte) 0x02);
            putAmf0String(buf, "bad");
        }
        putAmf0String(buf, "name");
        buf.put((byte) 0x02);
        putAmf0String(buf, "good");
        buf.put(new byte[] { 0, 0, 9 });
        return buf.flip();
    }

    /** AMF3 object behind the AMF0 avmplus-object marker, with either only sealed or only dynamic members. */
    private static IoBuffer amf3Object(boolean sealed) {
        IoBuffer buf = IoBuffer.allocate(256).setAutoExpand(true);
        buf.put((byte) 0x11).put((byte) 0x0a);
        // U29O-traits: sealed member count, dynamic flag, inline traits, inline object
        buf.put((byte) (sealed ? ((EXPRESSIONS.length + 1) << 4 | 0x03) : 0x0b));
        putAmf3String(buf, PropertyExpressionBean.class.getName());
        if (sealed) {
            for (String name : EXPRESSIONS) {
                putAmf3String(buf, name);
            }
            putAmf3String(buf, "name");
        }
        for (String name : EXPRESSIONS) {
            putAmf3Member(buf, sealed ? null : name, "bad");
        }
        putAmf3Member(buf, sealed ? null : "name", "good");
        if (!sealed) {
            buf.put((byte) 0x01);
        }
        return buf.flip();
    }

    private static void putAmf3Member(IoBuffer buf, String name, String value) {
        if (name != null) {
            putAmf3String(buf, name);
        }
        buf.put((byte) 0x06);
        putAmf3String(buf, value);
    }

    private static void putAmf0String(IoBuffer buf, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        buf.putShort((short) bytes.length).put(bytes);
    }

    private static void putAmf3String(IoBuffer buf, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        // all strings here are shorter than 64 bytes, so the U29 length takes one byte
        buf.put((byte) (bytes.length << 1 | 1)).put(bytes);
    }

}
