/*
 * RED5 Open Source Media Server - https://github.com/Red5/ Copyright 2006-2023 by respective authors (see below). All rights reserved. Licensed under the Apache License, Version
 * 2.0 (the "License"); you may not use this file except in compliance with the License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0 Unless
 * required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language governing permissions and limitations under the License.
 */

package org.red5.codec;

import java.util.concurrent.CopyOnWriteArrayList;

import org.apache.mina.core.buffer.IoBuffer;

/**
 * Handling of enhanced packets shared by the NALU based codecs HEVC and VVC, whose CodedFrames packets carry a composition time.
 */
public abstract class AbstractNaluVideo extends AbstractVideo implements IEnhancedRTMPVideoCodec {

    /**
     * Packet holding the video decoder configuration record that starts the sequence.
     */
    protected FrameData decoderConfiguration;

    /** {@inheritDoc} */
    @Override
    public void handleFrame(VideoPacketType packetType, VideoFrameType frameType, IoBuffer data, int timestamp) {
        switch (packetType) {
            case SequenceStart:
                if (frameType == VideoFrameType.KEYFRAME) {
                    decoderConfiguration = new FrameData(data);
                    // new sequence, clear keyframe and interframe collections
                    softReset();
                }
                break;
            case CodedFramesX: // no composition time, it is zero
                cacheFrame(frameType, data, timestamp, 0);
                break;
            case CodedFrames:
                cacheFrame(frameType, data, timestamp, readCompositionTime(data, bodyPosition));
                break;
            default:
                // not handled
                break;
        }
        data.rewind();
    }

    /**
     * Stores the whole packet, since it is sent to new subscribers as it is.
     */
    private void cacheFrame(VideoFrameType frameType, IoBuffer data, int timestamp, int compositionTime) {
        if (isDebug) {
            log.debug("{} - timestamp: {} composition time: {}", frameType, timestamp, compositionTime);
        }
        if (frameType == VideoFrameType.KEYFRAME) {
            // packets with the same timestamp belong to the same keyframe
            if (timestamp != keyframeTimestamp) {
                keyframeTimestamp = timestamp;
                softReset();
            }
            keyframes.add(new FrameData(data, compositionTime));
        } else if (frameType == VideoFrameType.INTERFRAME && bufferInterframes) {
            if (interframes == null) {
                interframes = new CopyOnWriteArrayList<>();
            }
            interframes.add(new FrameData(data, compositionTime));
            numInterframes.incrementAndGet();
        }
    }

    /** {@inheritDoc} */
    @Override
    public IoBuffer getDecoderConfiguration() {
        return decoderConfiguration != null ? decoderConfiguration.getFrame() : null;
    }

}
