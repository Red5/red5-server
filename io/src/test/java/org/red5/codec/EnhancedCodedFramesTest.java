package org.red5.codec;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Supplier;

import org.apache.mina.core.buffer.IoBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;
import org.red5.codec.IVideoStreamCodec.FrameData;

/**
 * Caching of enhanced CodedFrames packets, which carry a composition time. New subscribers are sent the cached packets as they are.
 */
@RunWith(Parameterized.class)
public class EnhancedCodedFramesTest {

    private static final int KEYFRAME = 0x91, INTERFRAME = 0xa1;

    private final String fourcc;

    private final AbstractVideo video;

    public EnhancedCodedFramesTest(String fourcc, Supplier<AbstractVideo> codec) {
        this.fourcc = fourcc;
        this.video = codec.get();
    }

    @Parameters(name = "{0}")
    public static List<Object[]> codecs() {
        return List.of(codec("avc1", AVCVideo::new), codec("hvc1", HEVCVideo::new), codec("vvc1", VVCVideo::new));
    }

    private static Object[] codec(String fourcc, Supplier<AbstractVideo> codec) {
        return new Object[] { fourcc, codec };
    }

    @Test
    public void testKeyframeIsCachedWhole() {
        byte[] keyframe = packet(KEYFRAME, 80, 1);
        assertTrue(video.addData(IoBuffer.wrap(keyframe), 1000));
        assertArrayEquals(keyframe, video.getKeyframes()[0].getFrameBytes());
    }

    @Test
    public void testNewKeyframeReplacesTheCachedFrames() {
        video.setBufferInterframes(true);
        video.addData(IoBuffer.wrap(packet(KEYFRAME, 80, 1)), 1000);
        video.addData(IoBuffer.wrap(packet(INTERFRAME, 80, 2)), 1040);
        byte[] keyframe = packet(KEYFRAME, 80, 3);
        video.addData(IoBuffer.wrap(keyframe), 2000);
        FrameData[] keyframes = video.getKeyframes();
        assertEquals(1, keyframes.length);
        assertArrayEquals(keyframe, keyframes[0].getFrameBytes());
        assertEquals(0, video.getNumInterframes());
    }

    @Test
    public void testInterframeIsBufferedWhole() {
        video.setBufferInterframes(true);
        byte[] interframe = packet(INTERFRAME, 80, 2);
        video.addData(IoBuffer.wrap(packet(KEYFRAME, 80, 1)), 1000);
        video.addData(IoBuffer.wrap(interframe), 1040);
        assertArrayEquals(interframe, video.getInterframe(0).getFrameBytes());
    }

    @Test
    public void testCompositionTimeIsSigned24Bit() {
        int timestamp = 1000;
        for (int compositionTime : new int[] { 0, 33, 200, 40000, -40 }) {
            video.addData(IoBuffer.wrap(packet(KEYFRAME, compositionTime, 1)), timestamp);
            timestamp += 1000;
            FrameData[] keyframes = video.getKeyframes();
            assertEquals(compositionTime, keyframes[keyframes.length - 1].getCompTimeOffset());
        }
    }

    private byte[] packet(int flags, int compositionTime, int payload) {
        ByteBuffer packet = ByteBuffer.allocate(12);
        packet.put((byte) flags).put(fourcc.getBytes(StandardCharsets.US_ASCII));
        packet.put((byte) (compositionTime >> 16)).put((byte) (compositionTime >> 8)).put((byte) compositionTime);
        packet.putInt(payload);
        return packet.array();
    }
}
