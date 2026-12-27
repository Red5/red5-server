package org.red5.codec;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.red5.io.amf.Input;
import org.red5.io.object.Deserializer;

import org.apache.mina.core.buffer.IoBuffer;
import org.red5.io.IoConstants;
import org.red5.util.ByteNibbler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Abstract video codec implementation.
 *
 * @author mondain
 */
public class AbstractVideo implements IVideoStreamCodec {

    /** Logger for this instance, bound to the runtime class. */
    protected Logger log = LoggerFactory.getLogger(getClass());

    /** Cached results of {@code log.isTraceEnabled()} and {@code log.isDebugEnabled()}, checked before logging at those levels. */
    protected boolean isTrace = log.isTraceEnabled(), isDebug = log.isDebugEnabled();

    // tracks for multitrack video, if size = 1, theres only one track
    /** Per-track codec instances for multitrack video; a size of 1 means there is only one track. */
    protected ConcurrentMap<Integer, IVideoStreamCodec> tracks = new ConcurrentSkipListMap<>();

    // multitrack flag
    /** Whether this stream carries more than one video track. */
    protected boolean multitrack;

    // track codec - this is temporary when used for multitrack video
    /** Temporary holder for the codec of the track currently being handled during multitrack video processing. */
    protected IVideoStreamCodec trackCodec;

    // codec enum
    /** The video codec in use for this instance. */
    protected VideoCodec codec;

    // whether or not to employ enhanced codec handling
    /** Whether to employ Enhanced RTMP codec handling. */
    protected boolean enhanced;

    /** The multitrack arrangement (one track, many tracks, or many tracks with many codecs) in use. */
    protected AvMultitrackType multitrackType;

    /** The video frame type (key frame, interframe, etc.) of the frame currently being processed. */
    protected VideoFrameType frameType;

    /** The Enhanced RTMP video packet type of the packet currently being processed. */
    protected VideoPacketType packetType;

    /** Current timestamp for the stored keyframe */
    protected int keyframeTimestamp;

    /**
     * Storage for key frames
     */
    protected final CopyOnWriteArrayList<FrameData> keyframes = new CopyOnWriteArrayList<>();

    /**
     * Storage for frames buffered since last key frame
     */
    protected CopyOnWriteArrayList<FrameData> interframes;

    /**
     * Number of frames buffered since last key frame
     */
    protected final AtomicInteger numInterframes = new AtomicInteger(0);

    /**
     * Whether or not to buffer interframes. Default is false.
     */
    protected boolean bufferInterframes;

    // track id
    /** Identifier of the track currently being handled. */
    protected int trackId = 0;

    // track length in bytes
    /** Length in bytes of the track data currently being handled. */
    protected int trackSize = 0;

    /**
     * Position in the enhanced packet at which its body starts, after the fourcc and any modifiers.
     */
    protected int bodyPosition;

    // video codec specific attributes
    /** Codec-specific attributes, keyed by name. */
    protected transient ConcurrentMap<String, String> attributes = new ConcurrentHashMap<>();

    /** {@inheritDoc} */
    @Override
    public VideoCodec getCodec() {
        return codec;
    }

    /** {@inheritDoc} */
    @Override
    public String getName() {
        return codec.name();
    }

    /** {@inheritDoc} */
    @Override
    public void setTrackId(int trackId) {
        this.trackId = trackId;
    }

    /** {@inheritDoc} */
    @Override
    public int getTrackId() {
        return trackId;
    }

    /** {@inheritDoc} */
    @Override
    public void reset() {
    }

    /**
     * Reads the composition time (SI24) at the start of a CodedFrames body, without moving the buffer's position.
     *
     * @param data
     *            packet data
     * @param position
     *            position of the composition time
     * @return composition time in milliseconds, or 0 if the data is too short
     */
    protected static int readCompositionTime(IoBuffer data, int position) {
        if (data.limit() - position < 3) {
            return 0;
        }
        // the first byte carries the sign
        return data.get(position) << 16 | (data.get(position + 1) & 0xff) << 8 | data.get(position + 2) & 0xff;
    }

    /**
     * Soft reset, clears keyframes and interframes, but does not reset the codec.
     */
    protected void softReset() {
        keyframes.clear();
        if (interframes != null) {
            interframes.clear();
        }
        numInterframes.set(0);
    }

    /** {@inheritDoc} */
    @Override
    public boolean canDropFrames() {
        return false;
    }

    /** {@inheritDoc} */
    @Override
    public boolean canHandleData(IoBuffer data) {
        boolean result = false;
        if (data != null && data.limit() > 5) {// header + 4cc, and maybe +1 for multitrack , OR legacy 1 or 2 byte header and 3 byte offset + data[]
            // get the first byte
            byte flg = data.get();
            // determine if we've got an enhanced codec
            enhanced = ByteNibbler.isBitSet(flg, 7); // network order so its rtl
            // for frame type we need get 3 bits
            int ft = ((flg & 0b01110000) >> 4);
            frameType = VideoFrameType.valueOf(ft);
            // the codec id for enhanced is handled via addData
            if (enhanced) {
                packetType = VideoPacketType.valueOf(flg & IoConstants.MASK_VIDEO_CODEC);
                if (packetType != VideoPacketType.Metadata && frameType == VideoFrameType.COMMAND_FRAME) {
                    result = true; //no fourCC on commands, and assuming canHandledata is not called with a command frame.
                } else if (packetType == VideoPacketType.Multitrack) {
                    ByteNibbler nibbler = new ByteNibbler(data.get());
                    multitrackType = AvMultitrackType.valueOf((byte) nibbler.nibble(4));
                    if (multitrackType != AvMultitrackType.ManyTracksManyCodecs) {
                        Integer fourcc = data.getInt();
                        result = (this.getCodec().getFourcc() == fourcc);
                    }
                } else {
                    //all other frametypes and metadata have fourcc here
                    Integer fourcc = data.getInt();
                    result = (this.getCodec().getFourcc() == fourcc);
                }
                log.info("Codec is enhanced, codec id is determined via subsequent addData calls, frame type: {}", frameType);

            } else {
                log.info("Codec is not enhanced, codec id: {} frame type: {}", codec.getId(), frameType);
                result = ((flg & IoConstants.MASK_VIDEO_CODEC) == codec.getId());
            }
            data.rewind();
        }
        return result;
    }

    /** {@inheritDoc} */
    @Override
    public boolean addData(IoBuffer data) {
        // not an ideal implementation, but it works when there's no timestamp supplied
        return addData(data, (keyframeTimestamp + 1));
    }

    /** {@inheritDoc} */
    @Override
    public boolean addData(IoBuffer data, int timestamp) {
        //Starting true, since null data or un-rewound data may be an accident.
        boolean result = true;
        if (data != null && data.hasRemaining()) {
            //data must prove itself.
            result = false;
            boolean processVideoBody = false;
            VideoCommand command = null;
            // mark
            data.mark();
            // get the first byte
            byte flg = data.get();
            // determine if we've got an enhanced codec
            enhanced = ByteNibbler.isBitSet(flg, 7); // network order so its rtl
            // for frame type we need get 3 bits
            int ft = ((flg & 0b01110000) >> 4);
            frameType = VideoFrameType.valueOf(ft);
            log.debug("Frame type: {}", frameType);
            if (enhanced) {
                // we are going to process the video body only if we're enhanced
                processVideoBody = true;
                // The UB[4] bits are interpreted as VideoPacketType instead of codec id
                packetType = VideoPacketType.valueOf(flg & IoConstants.MASK_VIDEO_CODEC);
                if (isTrace) {
                    log.trace("Enhanced codec handling, packet type: {}", packetType);
                }
                if (packetType != VideoPacketType.Metadata && frameType == VideoFrameType.COMMAND_FRAME) {
                    // get the command
                    command = VideoCommand.valueOf(data.get());
                    // should be no body to process from here
                    processVideoBody = false;
                } else if (packetType == VideoPacketType.Multitrack) {
                    // set the multitrack flag
                    multitrack = true;
                    // set up for reading more bits
                    ByteNibbler nibbler = new ByteNibbler(data.get());
                    multitrackType = AvMultitrackType.valueOf((byte) nibbler.nibble(4));
                    // Fetch VideoPacketType for all video tracks in the message
                    // This fetch MUST not result in a AudioPacketType.Multitrack
                    packetType = VideoPacketType.valueOf(nibbler.nibble(4));
                    if (multitrackType != AvMultitrackType.ManyTracksManyCodecs) {
                        // The tracks are encoded with the same codec identified by the FOURCC
                        trackCodec = getTrackCodec(data);
                        if (trackCodec == null) {
                            data.rewind();
                            return false;
                        }
                    }
                } else {
                    trackCodec = getTrackCodec(data);
                    if (trackCodec == null) {
                        data.rewind();
                        return false;
                    }
                    // ModEx unwrap loop: peel off modifier layers until a non-ModEx packet type is reached
                    while (packetType == VideoPacketType.ModEx) {
                        // Determine the size of the ModEx data (UI8 + 1, range 1-256)
                        int modExDataSize = (data.get() & 0xff) + 1;
                        // If maximum 8-bit size (256), use 16-bit value instead
                        if (modExDataSize == 256) {
                            modExDataSize = ((data.get() & 0xff) << 8 | (data.get() & 0xff)) + 1;
                        }
                        // Read the ModEx data
                        byte[] modExData = new byte[modExDataSize];
                        data.get(modExData);
                        // Next byte: upper nibble = ModExType, lower nibble = updated PacketType
                        ByteNibbler modExNibbler = new ByteNibbler(data.get());
                        VideoPacketModExType modExType = VideoPacketModExType.valueOf(modExNibbler.nibble(4));
                        packetType = VideoPacketType.valueOf(modExNibbler.nibble(4));
                        if (modExType == VideoPacketModExType.TimestampOffsetNano && modExData.length >= 3) {
                            // UI24 nanosecond offset within the current millisecond
                            int nanoOffset = (modExData[0] & 0xff) << 16 | (modExData[1] & 0xff) << 8 | (modExData[2] & 0xff);
                            if (isTrace) {
                                log.trace("ModEx TimestampOffsetNano: {} ns", nanoOffset);
                            }
                        }
                    }
                }
                if (isTrace)
                    log.trace("Multitrack: {} multitrackType: {} packetType: {}", multitrack, multitrackType, packetType);
                // read all the data
                while (processVideoBody && data.hasRemaining()) {
                    // handle multiple tracks
                    if (multitrack) {
                        // handle tracks that each have their own codec
                        if (multitrackType == AvMultitrackType.ManyTracksManyCodecs) {
                            // The tracks are encoded with their own codec identified by the FOURCC
                            trackCodec = getTrackCodec(data);
                            if (trackCodec == null) {
                                data.rewind();
                                return false;
                            }
                        }
                        // track ordering
                        // For identifying the highest priority (a.k.a., default track) or highest quality track, it is RECOMMENDED
                        // to use trackId set to zero. For tracks of lesser priority or quality, use multiple instances of trackId
                        // with ascending numerical values. The concept of priority or quality can have multiple interpretations,
                        // including but not limited to bitrate, resolution, default angle, and language. This recommendation
                        // serves as a guideline intended to standardize track numbering across various applications.
                        trackId = data.get();
                        if (multitrackType != AvMultitrackType.OneTrack) {
                            // The 'sizeOfVideoTrack' specifies the size in bytes of the current track that is being processed.
                            // This size starts counting immediately after the position where the 'sizeOfVideoTrack' value is
                            // located. You can use this value as an offset to locate the next video track in a multitrack system.
                            // The data pointer is positioned immediately after this field. Depending on the MultiTrack type, the
                            // offset points to either a 'fourCc' or a 'trackId.'
                            trackSize = (data.get() & 0xff) << 16 | (data.get() & 0xff) << 8 | data.get() & 0xff;
                        }
                        // we're multitrack and multicodec so update track id
                        if (multitrackType == AvMultitrackType.ManyTracksManyCodecs && trackCodec != null) {
                            trackCodec.setTrackId(trackId);
                        }
                    } else if (packetType == VideoPacketType.Metadata) {
                        // The body contains AMF-encoded metadata as [name, value] pairs.
                        // Currently defined: ["colorInfo", Object] for HDR information.
                        if (data.hasRemaining()) {
                            try {
                                Input amfInput = new Input(data);
                                Map<String, Object> metadata = new LinkedHashMap<>();
                                while (data.hasRemaining()) {
                                    String name = Deserializer.deserialize(amfInput, String.class);
                                    Object value = Deserializer.deserialize(amfInput, Object.class);
                                    metadata.put(name, value);
                                }
                                if (this instanceof IEnhancedRTMPVideoCodec) {
                                    ((IEnhancedRTMPVideoCodec) this).onVideoMetadata(metadata);
                                }
                            } catch (Exception e) {
                                log.warn("Failed to parse video metadata", e);
                            }
                        }
                        break;
                    }
                    // check for multiple tracks
                    if (multitrack && trackSize > 0) {
                        data.skip(trackSize);
                        continue;
                    }
                    // break out of the loop
                    break;
                }
                // handlers get the whole packet, so keep where its body starts
                bodyPosition = data.position();
                data.rewind();
                if (command != null && trackCodec == null) {
                    result = true;
                } else {
                    result = multitrack ? true : (trackCodec != null && codec == trackCodec.getCodec());
                }
                if (result && this instanceof IEnhancedRTMPVideoCodec) {
                    IEnhancedRTMPVideoCodec enhancedCodec = IEnhancedRTMPVideoCodec.class.cast(this);
                    if (command != null) {
                        enhancedCodec.onVideoCommand(command, data, timestamp);
                    } else {
                        switch (packetType) {
                            case Metadata:
                                // Metadata was already parsed and dispatched in the loop above
                                break;
                            case Multitrack:
                                enhancedCodec.onMultiTrackParsed(getMultitrackType(), data, timestamp);
                                break;
                            case MPEG2TSSequenceStart: // start of MPEG2TS sequence
                                break;
                            // CodedFramesX pass coded data without comp time offset
                            // CodedFrames pass coded data, avc and hevc with U24 offset
                            // SequenceStartstart of sequence
                            // SequenceEnd end of sequence
                            default:
                                enhancedCodec.handleFrame(packetType, frameType, data, timestamp);
                                break;
                        }
                    }
                }
            } else {
                // read the first byte verify the codec matches
                result = ((flg & IoConstants.MASK_VIDEO_CODEC) == codec.getId());
                if (result) {
                    if (this instanceof IEnhancedRTMPVideoCodec) {
                        IEnhancedRTMPVideoCodec enhancedCodec = IEnhancedRTMPVideoCodec.class.cast(this);
                        data.rewind();
                        enhancedCodec.handleNonEnhanced(frameType, data, timestamp);
                    }
                }
            }
            // Using rewind because mark might not be valid after calling sub classes.
            data.rewind();
        }
        if (!result && data != null && data.hasRemaining()) {
            byte[] peek = new byte[Math.min(8, data.remaining())];
            data.get(peek);
            data.rewind();
            log.warn("AbstractVideo rejected - codec: {} first bytes: {} enhanced: {} frameType: {} packetType: {} class: {}", codec, ByteNibbler.toHexString(peek), enhanced, frameType, packetType, getClass().getSimpleName());
        }
        return result;
    }

    /**
     * Get the track codec for the given data.
     *
     * @param data a {@link org.apache.mina.core.buffer.IoBuffer} object
     * @return Video codec
     */
    protected IVideoStreamCodec getTrackCodec(IoBuffer data) {
        Integer fourcc = data.getInt();
        if (isTrace) {
            log.trace("Fourcc: {} pos: {}", fourcc, data.position());
        }
        if (!tracks.containsKey(fourcc)) {
            VideoCodec trakCodec = VideoCodec.valueOfByFourCc(fourcc);
            if (trakCodec == null) {
                log.warn("Unknown video fourcc: {}", fourcc);
                return null;
            }
            // create a new codec instance
            trackCodec = trakCodec.newInstance();
            tracks.put(fourcc, trackCodec);
        } else {
            trackCodec = tracks.get(fourcc);
        }
        if (isTrace) {
            log.trace("Track codec: {}", trackCodec.getCodec().toString());
        }
        return trackCodec;
    }

    /** {@inheritDoc} */
    @Override
    public boolean addData(IoBuffer data, int timestamp, boolean amf) {
        return false;
    }

    /** {@inheritDoc} */
    @Override
    public IoBuffer getDecoderConfiguration() {
        return null;
    }

    /** {@inheritDoc} */
    @Override
    public IoBuffer getKeyframe() {
        if (keyframes.isEmpty()) {
            return null;
        }
        return keyframes.get(0).getFrame();
    }

    /** {@inheritDoc} */
    @Override
    public FrameData[] getKeyframes() {
        return keyframes.toArray(new FrameData[0]);
    }

    /** {@inheritDoc} */
    @Override
    public int getNumInterframes() {
        return numInterframes.get();
    }

    /** {@inheritDoc} */
    @Override
    public FrameData getInterframe(int index) {
        int interframeCount = numInterframes.get();
        log.trace("Interframe count: {} index: {}", interframeCount, index);
        if (interframes != null && index < interframeCount) {
            return interframes.get(index);
        }
        return null;
    }

    /**
     * <p>isBufferInterframes.</p>
     *
     * @return a boolean
     */
    public boolean isBufferInterframes() {
        return bufferInterframes;
    }

    /**
     * <p>Setter for the field <code>bufferInterframes</code>.</p>
     *
     * @param bufferInterframes a boolean
     */
    public void setBufferInterframes(boolean bufferInterframes) {
        this.bufferInterframes = bufferInterframes;
        if (bufferInterframes && interframes == null) {
            interframes = new CopyOnWriteArrayList<>();
        }
    }

    /** {@inheritDoc} */
    @Override
    public boolean isEnhanced() {
        return enhanced;
    }

    /** {@inheritDoc} */
    @Override
    public AvMultitrackType getMultitrackType() {
        return multitrackType;
    }

    /** {@inheritDoc} */
    @Override
    public VideoFrameType getFrameType() {
        return frameType;
    }

    /** {@inheritDoc} */
    @Override
    public VideoPacketType getPacketType() {
        return packetType;
    }

    /**
     * Sets an attribute directly on the codec instance.
     *
     * @param key a {@link java.lang.String} object
     * @param value a {@link java.lang.String} object
     */
    public void setAttribute(String key, String value) {
        attributes.put(key, value);
    }

    /**
     * Returns the attribute for a given key.
     *
     * @param key a {@link java.lang.String} object
     * @return String value
     */
    public String getAttribute(String key) {
        return attributes.get(key);
    }

    /**
     * Returns a track codec for the given track index. This is only good for a single track as it will return the
     * first codec found. In a multi-track scenario, the proper look-up should be done by the track's fourcc.
     *
     * @param trackIndex a int
     * @return Video codec at the index or null if no track exist
     */
    public VideoCodec getTrackCodec(int trackIndex) {
        VideoCodec result = null;
        if (!tracks.isEmpty()) {
            for (Entry<Integer, IVideoStreamCodec> trakCodec : tracks.entrySet()) {
                result = trakCodec.getValue().getCodec();
                break;
            }
        }
        return result;
    }

    /** {@inheritDoc} */
    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + ((codec == null) ? 0 : codec.hashCode());
        result = prime * result + trackId;
        return result;
    }

    /** {@inheritDoc} */
    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null)
            return false;
        if (getClass() != obj.getClass())
            return false;
        AbstractVideo other = (AbstractVideo) obj;
        if (codec != other.codec)
            return false;
        if (trackId != other.trackId)
            return false;
        return true;
    }

    /** {@inheritDoc} */
    @Override
    public String toString() {
        if (enhanced) {
            return "Video [codec=" + codec + ", multitrackType=" + multitrackType + ", trackId=" + trackId + ", frameType=" + frameType + ", packetType=" + packetType + "]";
        }
        return "Video [codec=" + codec + ", frameType=" + frameType + ", not enhanced]";
    }

}
