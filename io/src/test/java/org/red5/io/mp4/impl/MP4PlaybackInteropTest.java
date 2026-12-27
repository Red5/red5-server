package org.red5.io.mp4.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.red5.io.ITag;

/**
 * Decodes the tags MP4Reader produces with FFmpeg, and compares the result with FFmpeg decoding the MP4 itself. Skipped if FFmpeg is not
 * installed.
 */
public class MP4PlaybackInteropTest {

    private static final File H264 = new File("target/test-classes/fixtures/mov_h264.mp4");

    private static final File H265 = new File("target/test-classes/fixtures/mov_h265.mp4");

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testH264DecodesToTheSamePictures() throws Exception {
        assertSameDecodedFrames(H264, "0:v:0");
    }

    @Test
    public void testH265DecodesToTheSamePictures() throws Exception {
        assertSameDecodedFrames(H265, "0:v:0");
    }

    @Test
    public void testAudioDecodesToTheSameSamples() throws Exception {
        assertSameDecodedFrames(H264, "0:a:0");
    }

    private void assertSameDecodedFrames(File mp4, String stream) throws Exception {
        File flv = tmp.newFile("playback.flv");
        writeFlv(mp4, flv);
        // MP4Reader does not apply edit lists, which here trim the priming samples of the audio encoder
        List<String> expected = decode(mp4, stream, "-ignore_editlist", "1");
        assertFalse("nothing decoded from the MP4", expected.isEmpty());
        assertEquals(expected, decode(flv, stream));
    }

    /** Stores the tags as they are; FLVWriter would add metadata of its own. */
    private static void writeFlv(File mp4, File file) throws IOException {
        MP4Reader reader = new MP4Reader(mp4);
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
            out.write(new byte[] { 'F', 'L', 'V', 1, 5, 0, 0, 0, 9, 0, 0, 0, 0 });
            while (reader.hasMoreTags()) {
                ITag tag = reader.readTag();
                byte[] body = new byte[tag.getBody().limit()];
                tag.getBody().position(0);
                tag.getBody().get(body);
                int timestamp = tag.getTimestamp();
                out.writeInt(tag.getDataType() << 24 | body.length);
                out.writeInt(timestamp << 8 | timestamp >>> 24);
                out.write(new byte[3]);
                out.write(body);
                out.writeInt(body.length + 11);
            }
        } finally {
            reader.close();
        }
    }

    /** Returns the checksum of each decoded frame. */
    private List<String> decode(File file, String stream, String... inputOptions) throws Exception {
        String ffmpeg = ffmpeg();
        assumeTrue("ffmpeg is not installed", ffmpeg != null);
        File out = tmp.newFile();
        File err = tmp.newFile();
        List<String> command = new ArrayList<>(List.of(ffmpeg, "-nostdin", "-v", "error"));
        command.addAll(List.of(inputOptions));
        command.addAll(List.of("-i", file.getAbsolutePath(), "-map", stream, "-fps_mode", "passthrough", "-f", "framemd5", "-"));
        Process process = new ProcessBuilder(command).redirectOutput(out).redirectError(err).start();
        try {
            assertTrue("ffmpeg did not finish", process.waitFor(60, TimeUnit.SECONDS));
        } finally {
            process.destroyForcibly();
        }
        assertEquals("ffmpeg reported errors for " + file.getName(), "", Files.readString(err.toPath(), StandardCharsets.UTF_8));
        assertEquals(0, process.exitValue());
        return Files.readAllLines(out.toPath()).stream().filter(line -> !line.startsWith("#")).map(line -> line.substring(line.lastIndexOf(',') + 1).trim()).toList();
    }

    private static String ffmpeg() {
        for (String candidate : new String[] { "/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg" }) {
            if (new File(candidate).canExecute()) {
                return candidate;
            }
        }
        return null;
    }
}
