package org.red5.io.mp4.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.Test;
import org.red5.io.ITag;
import org.red5.io.IoConstants;
import org.red5.io.flv.IKeyFrameDataAnalyzer.KeyFrameMeta;
import org.red5.io.mp4.MP4Frame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;

public class MP4ReaderTest {

    private static Logger log = LoggerFactory.getLogger(MP4ReaderTest.class);

    @Test
    public void testReadH264Aac() throws Exception {
        // avc1 h264 video / aac audio
        File file = new File("target/test-classes/fixtures/mov_h264.mp4");
        assertTrue("Missing fixture: " + file, file.isFile());
        MP4Reader reader = new MP4Reader(file);
        try {
            KeyFrameMeta meta = reader.analyzeKeyFrames();
            log.debug("Meta: {}", meta);
            assertNotNull(meta);
            assertFalse(meta.audioOnly);
            assertTrue("no keyframe positions", meta.positions.length > 0);
            assertEquals(meta.positions.length, meta.timestamps.length);
            assertTrue("duration should be positive", meta.duration > 0);
            Set<Byte> types = new HashSet<>();
            int lastTimestamp = -1;
            ITag first = reader.readTag();
            assertNotNull(first);
            assertEquals("first tag should be metadata", IoConstants.TYPE_METADATA, first.getDataType());
            types.add(first.getDataType());
            for (int t = 1; t < 32; t++) {
                assertTrue("ran out of tags at " + t, reader.hasMoreTags());
                ITag tag = reader.readTag();
                log.debug("Tag: {}", tag);
                assertNotNull("tag " + t + " is null", tag);
                assertNotNull("tag " + t + " has no body", tag.getBody());
                assertTrue("timestamps must not go backwards at " + t, tag.getTimestamp() >= lastTimestamp);
                lastTimestamp = tag.getTimestamp();
                types.add(tag.getDataType());
            }
            assertTrue("expected video tags", types.contains(IoConstants.TYPE_VIDEO));
            assertTrue("expected audio tags", types.contains(IoConstants.TYPE_AUDIO));
        } finally {
            reader.close();
        }
    }

    @Test
    public void testTraceLoggingKeepsCompositionOffsets() throws Exception {
        ch.qos.logback.classic.Logger readerLog = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(MP4Reader.class);
        Level level = readerLog.getLevel();
        try {
            readerLog.setLevel(Level.INFO);
            List<Integer> expected = compositionOffsets();
            assertTrue("fixture has no composition offsets", expected.stream().anyMatch(o -> o != 0));
            readerLog.setLevel(Level.TRACE);
            assertEquals(expected, compositionOffsets());
        } finally {
            readerLog.setLevel(level);
        }
    }

    @Test
    public void testVideoTagsCarryCompositionTime() throws Exception {
        // pts - dts of the first video packets as ffprobe reports them, in ms; the frames are stored out of display order
        assertEquals(List.of(80, 80, 200, 80, 0, 40, 200), compositionTimes("mov_h265.mp4", 7));
        // without a ctts box frames are displayed in the order they are decoded
        assertEquals(List.of(0, 0, 0, 0, 0, 0, 0), compositionTimes("sample.mp4", 7));
    }

    @Test
    public void testDecoderConfigurationTags() throws Exception {
        // the decoder configurations stored in the file, as ffprobe reports them
        String avcC = "0164001effe100196764001eacd940a02fb011000003000100000300320f162d96010006" + "68ebe3cb22c0fdf8f800";
        String aac = "119056e500";
        MP4Reader reader = new MP4Reader(new File("target/test-classes/fixtures/mov_h264.mp4"));
        try {
            assertEquals(IoConstants.TYPE_METADATA, reader.readTag().getDataType());
            assertEquals("1700000000" + avcC, body(reader.readTag()));
            assertEquals("af00" + aac, body(reader.readTag()));
        } finally {
            reader.close();
        }
    }

    private static String body(ITag tag) {
        byte[] body = new byte[tag.getBody().limit()];
        tag.getBody().position(0);
        tag.getBody().get(body);
        return HexFormat.of().formatHex(body);
    }

    /** Reads the signed 24-bit composition time from the first video frames of a file. */
    private static List<Integer> compositionTimes(String fixture, int count) throws Exception {
        List<Integer> times = new ArrayList<>();
        MP4Reader reader = new MP4Reader(new File("target/test-classes/fixtures/" + fixture));
        try {
            while (times.size() < count && reader.hasMoreTags()) {
                ITag tag = reader.readTag();
                // skip the decoder configuration, whose packet type is 0
                if (tag.getDataType() == IoConstants.TYPE_VIDEO && tag.getBody().get(1) == 1) {
                    times.add((tag.getBody().get(2) << 16) | ((tag.getBody().get(3) & 0xff) << 8) | (tag.getBody().get(4) & 0xff));
                }
            }
        } finally {
            reader.close();
        }
        return times;
    }

    @SuppressWarnings("unchecked")
    private static List<Integer> compositionOffsets() throws Exception {
        MP4Reader reader = new MP4Reader(new File("target/test-classes/fixtures/mov_h265.mp4"));
        try {
            Field frames = MP4Reader.class.getDeclaredField("frames");
            frames.setAccessible(true);
            return ((List<MP4Frame>) frames.get(reader)).stream().map(MP4Frame::getTimeOffset).collect(Collectors.toList());
        } finally {
            reader.close();
        }
    }

    @Test
    public void testBigEndianConversions() {
        byte[] width = { 0x00, 0x40, (byte) 0x94, 0x00, 0x00, 0x00, 0x00, 0x00 };
        assertEquals(0x0040940000000000L, bytesToLong(width));
        byte[] arr = { 0, 0, 0x10, 0 };
        assertEquals(0x1000, bytesToInt(arr));
        assertEquals((short) 0x0102, bytesToShort(new byte[] { 0x01, 0x02 }));
        assertEquals((byte) 0x7f, bytesToByte(new byte[] { 0x7f }));
    }

    public static long bytesToLong(byte[] data) {
        ByteBuffer buf = ByteBuffer.allocate(8);
        buf.put(data);
        buf.order(ByteOrder.BIG_ENDIAN);
        buf.flip();
        return buf.getLong();
    }

    public static int bytesToInt(byte[] data) {
        ByteBuffer buf = ByteBuffer.allocate(4);
        buf.put(data);
        buf.order(ByteOrder.BIG_ENDIAN);
        buf.flip();
        return buf.getInt();
    }

    public static short bytesToShort(byte[] data) {
        ByteBuffer buf = ByteBuffer.allocate(2);
        buf.put(data);
        buf.flip();
        return buf.getShort();
    }

    public static byte bytesToByte(byte[] data) {
        ByteBuffer buf = ByteBuffer.allocate(1);
        buf.put(data);
        buf.flip();
        return buf.get();
    }

}
