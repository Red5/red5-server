package org.red5.io.flv.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Field;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.apache.mina.core.buffer.IoBuffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * An interrupted lock acquisition must not release a hold that the failed call never obtained, whether that hold belongs to
 * another thread or to a caller further up the same thread's stack.
 */
public class FLVReaderLockTest {

    // FLV signature, version 1, audio + video, header length 9, first previous-tag-size
    private static final byte[] HEADER = { 'F', 'L', 'V', 1, 5, 0, 0, 0, 9, 0, 0, 0, 0 };

    private FLVReader reader;

    private ReentrantLock lock;

    private ExecutorService executor;

    @Before
    public void setUp() throws Exception {
        // a buffer-backed reader does not analyze key frames up front, so analyzeKeyFrames() still has to take the lock
        reader = new FLVReader(IoBuffer.wrap(HEADER), false);
        Field field = FLVReader.class.getDeclaredField("lock");
        field.setAccessible(true);
        lock = (ReentrantLock) field.get(reader);
        executor = Executors.newSingleThreadExecutor();
    }

    @After
    public void tearDown() {
        executor.shutdownNow();
        reader.close();
    }

    @Test
    public void hasMoreTagsInterruptedWhileAnotherThreadHoldsLock() throws Exception {
        assertEquals(Boolean.FALSE, callInterruptedWhileLockedHere(reader::hasMoreTags));
    }

    @Test
    public void readTagInterruptedWhileAnotherThreadHoldsLock() throws Exception {
        assertNull(callInterruptedWhileLockedHere(reader::readTag));
    }

    @Test
    public void analyzeKeyFramesInterruptedWhileAnotherThreadHoldsLock() throws Exception {
        assertNull(callInterruptedWhileLockedHere(reader::analyzeKeyFrames));
    }

    @Test
    public void hasMoreTagsInterruptedKeepsCallersHold() throws Exception {
        assertEquals(1, holdsAfterInterruptedNestedCall(reader::hasMoreTags));
    }

    @Test
    public void readTagInterruptedKeepsCallersHold() throws Exception {
        assertEquals(1, holdsAfterInterruptedNestedCall(reader::readTag));
    }

    @Test
    public void analyzeKeyFramesInterruptedKeepsCallersHold() throws Exception {
        assertEquals(1, holdsAfterInterruptedNestedCall(reader::analyzeKeyFrames));
    }

    /** Runs the call on an interrupted worker thread while this thread holds the reader's lock. */
    private <T> T callInterruptedWhileLockedHere(Callable<T> call) throws Exception {
        lock.lock();
        try {
            return executor.submit(() -> {
                Thread.currentThread().interrupt();
                return call.call();
            }).get(10, TimeUnit.SECONDS);
        } finally {
            lock.unlock();
        }
    }

    /** Runs the call on an interrupted worker that already holds the lock and returns its remaining hold count. */
    private int holdsAfterInterruptedNestedCall(Callable<?> call) throws Exception {
        return executor.submit(() -> {
            lock.lock();
            try {
                Thread.currentThread().interrupt();
                call.call();
                return lock.getHoldCount();
            } finally {
                while (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }).get(10, TimeUnit.SECONDS);
    }

}
