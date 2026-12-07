package com.carcast.receiver;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;

import java.nio.ByteBuffer;

/**
 * AAC 解码 + AudioTrack 播放。投屏声音走车机喇叭。
 */
public final class AudioPlayer {

    private static final String MIME = "audio/mp4a-latm";
    private static final int[] SAMPLE_RATES = {
            96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    };

    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private MediaCodec codec;
    private AudioTrack track;
    private int sampleRate = 44100;
    private int channels = 2;
    private volatile boolean muted;

    public void setMuted(boolean muted) {
        this.muted = muted;
        if (track != null) {
            try {
                track.setVolume(muted ? 0f : 1f);
            } catch (Exception ignored) {
            }
        }
    }

    public boolean isMuted() {
        return muted;
    }

    public void setConfig(byte[] asc) {
        release();
        try {
            parseAsc(asc);
            MediaFormat format = MediaFormat.createAudioFormat(MIME, sampleRate, channels);
            format.setByteBuffer("csd-0", ByteBuffer.wrap(asc));
            codec = MediaCodec.createDecoderByType(MIME);
            codec.configure(format, null, null, 0);
            codec.start();
        } catch (Exception e) {
            release();
        }
    }

    private void parseAsc(byte[] asc) {
        if (asc == null || asc.length < 2) {
            return;
        }
        int freqIndex = ((asc[0] & 0x07) << 1) | ((asc[1] & 0x80) >> 7);
        int ch = (asc[1] >> 3) & 0x0F;
        if (freqIndex >= 0 && freqIndex < SAMPLE_RATES.length) {
            sampleRate = SAMPLE_RATES[freqIndex];
        }
        if (ch >= 1 && ch <= 2) {
            channels = ch;
        }
    }

    public void feed(byte[] data, int offset, int length, long ptsMs) {
        if (codec == null || length <= 0) {
            return;
        }
        try {
            if (track == null) {
                createTrack(sampleRate, channels);
            }
            int inIndex = codec.dequeueInputBuffer(5000);
            if (inIndex >= 0) {
                ByteBuffer buf = codec.getInputBuffer(inIndex);
                if (buf != null) {
                    buf.clear();
                    buf.put(data, offset, length);
                    codec.queueInputBuffer(inIndex, 0, length, ptsMs * 1000L, 0);
                }
            }
            drain();
        } catch (Exception e) {
            release();
        }
    }

    private void drain() {
        while (codec != null) {
            int outIndex = codec.dequeueOutputBuffer(info, 0);
            if (outIndex >= 0) {
                ByteBuffer out = codec.getOutputBuffer(outIndex);
                if (out != null && info.size > 0 && track != null && !muted) {
                    byte[] pcm = new byte[info.size];
                    out.position(info.offset);
                    out.get(pcm, 0, info.size);
                    try {
                        track.write(pcm, 0, pcm.length);
                    } catch (Exception ignored) {
                    }
                }
                codec.releaseOutputBuffer(outIndex, false);
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat fmt = codec.getOutputFormat();
                if (fmt.containsKey("sample-rate")) {
                    sampleRate = fmt.getInteger("sample-rate");
                }
                if (fmt.containsKey("channel-count")) {
                    channels = fmt.getInteger("channel-count");
                }
                releaseTrack();
                createTrack(sampleRate, channels);
            } else {
                return;
            }
        }
    }

    private void createTrack(int rate, int ch) {
        int channelMask = ch == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int minBuf = AudioTrack.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            minBuf = rate / 2;
        }
        track = new AudioTrack(AudioManager.STREAM_MUSIC, rate, channelMask,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf * 2, 8192),
                AudioTrack.MODE_STREAM);
        if (track.getState() == AudioTrack.STATE_INITIALIZED) {
            track.setVolume(muted ? 0f : 1f);
            try {
                track.play();
            } catch (Exception ignored) {
            }
        } else {
            releaseTrack();
        }
    }

    private void releaseTrack() {
        if (track != null) {
            try {
                track.stop();
            } catch (Exception ignored) {
            }
            try {
                track.release();
            } catch (Exception ignored) {
            }
            track = null;
        }
    }

    public void release() {
        if (codec != null) {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            try {
                codec.release();
            } catch (Exception ignored) {
            }
            codec = null;
        }
        releaseTrack();
    }
}