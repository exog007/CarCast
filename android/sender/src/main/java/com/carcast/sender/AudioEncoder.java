package com.carcast.sender;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Build;

import java.nio.ByteBuffer;

/**
 * 系统内录：抓手机正在播放的声音（视频、音乐、导航提示），编码成 AAC 推给车机。
 * 需要 Android 10 及以上，低版本自动降级为只有画面。
 */
public final class AudioEncoder {

    public interface Sink {
        void onConfig(byte[] asc);

        void onFrame(byte[] data, int length, long ptsMs);

        void onMessage(String msg);
    }

    private static final int SAMPLE_RATE = 44100;
    private static final int CHANNELS = 2;
    private static final int BITRATE = 128000;

    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    private final Sink sink;

    private AudioRecord record;
    private MediaCodec codec;
    private Thread thread;
    private volatile boolean running;
    private long frameIndex;

    public AudioEncoder(Sink sink) {
        this.sink = sink;
    }

    public boolean isSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
    }

    public boolean prepare(MediaProjection projection) {
        if (!isSupported() || projection == null) {
            return false;
        }
        try {
            AudioPlaybackCaptureConfiguration capture =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();

            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) {
                minBuf = 8192;
            }
            record = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(Math.max(minBuf * 2, 16384))
                    .setAudioPlaybackCaptureConfig(capture)
                    .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                releaseRecord();
                return false;
            }

            MediaFormat mf = MediaFormat.createAudioFormat("audio/mp4a-latm", SAMPLE_RATE, CHANNELS);
            mf.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            mf.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
            mf.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            codec = MediaCodec.createEncoderByType("audio/mp4a-latm");
            codec.configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            return true;
        } catch (Exception e) {
            if (sink != null) {
                sink.onMessage("声音采集不可用: " + e.getMessage());
            }
            stop();
            return false;
        }
    }

    public void start() {
        if (running || record == null) {
            return;
        }
        running = true;
        try {
            record.startRecording();
        } catch (Exception e) {
            running = false;
            return;
        }
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "carcast-aenc");
        thread.start();
    }

    private void loop() {
        byte[] pcm = new byte[4096];
        long presented = 0;
        while (running) {
            int read = record.read(pcm, 0, pcm.length);
            if (read <= 0) {
                continue;
            }
            try {
                int inIndex = codec.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    ByteBuffer in = codec.getInputBuffer(inIndex);
                    if (in != null) {
                        in.clear();
                        in.put(pcm, 0, read);
                        codec.queueInputBuffer(inIndex, 0, read, presented, 0);
                        presented += read * 1000L / (SAMPLE_RATE * CHANNELS * 2);
                    }
                }
                drain();
            } catch (Exception e) {
                break;
            }
        }
    }

    private void drain() {
        while (true) {
            int index = codec.dequeueOutputBuffer(bufferInfo, 0);
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat of = codec.getOutputFormat();
                ByteBuffer csd = of.getByteBuffer("csd-0");
                if (csd != null && sink != null) {
                    byte[] asc = new byte[csd.remaining()];
                    csd.get(asc);
                    sink.onConfig(asc);
                }
            } else if (index >= 0) {
                ByteBuffer out = codec.getOutputBuffer(index);
                if (out != null && bufferInfo.size > 0
                        && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    byte[] data = new byte[bufferInfo.size];
                    out.position(bufferInfo.offset);
                    out.get(data, 0, bufferInfo.size);
                    if (sink != null) {
                        sink.onFrame(data, data.length, bufferInfo.presentationTimeUs / 1000L);
                    }
                }
                codec.releaseOutputBuffer(index, false);
            } else {
                return;
            }
        }
    }

    private void releaseRecord() {
        if (record != null) {
            try {
                record.stop();
            } catch (Exception ignored) {
            }
            try {
                record.release();
            } catch (Exception ignored) {
            }
            record = null;
        }
    }

    public void stop() {
        running = false;
        if (thread != null) {
            try {
                thread.join(400);
            } catch (InterruptedException ignored) {
            }
            thread = null;
        }
        releaseRecord();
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
    }
}