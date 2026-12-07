package com.carcast.sender;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.view.Surface;

import com.carcast.proto.CodecUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * 屏幕采集编码：VirtualDisplay -> 编码器输入 Surface -> H.264。
 * 输出统一转成 Annex-B，每个关键帧前补 SPS/PPS，保证对端随时能接上。
 */
public final class VideoEncoder {

    public interface Sink {
        void onConfig(byte[] packedCsd);

        void onFrame(byte[] data, int length, long ptsMs, boolean keyFrame);

        void onEncoderMessage(String msg);
    }

    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    private final Sink sink;

    private MediaCodec codec;
    private Surface inputSurface;
    private Thread drainThread;
    private volatile boolean running;

    private byte[] sps;
    private byte[] pps;
    private byte[] headerPrefix;

    private int width;
    private int height;

    public VideoEncoder(Sink sink) {
        this.sink = sink;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public void prepare(int w, int h, int bitrate, int fps) throws IOException {
        this.width = w;
        this.height = h;
        MediaFormat format = MediaFormat.createVideoFormat("video/avc", w, h);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            format.setInteger(MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        }
        // 优先实时性，牺牲一点画质细节
        format.setInteger(MediaFormat.KEY_PRIORITY, 0);

        codec = MediaCodec.createEncoderByType("video/avc");
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = codec.createInputSurface();
        codec.start();
    }

    public Surface getInputSurface() {
        return inputSurface;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        drainThread = new Thread(new Runnable() {
            @Override
            public void run() {
                drainLoop();
            }
        }, "carcast-venc");
        drainThread.start();
    }

    private void drainLoop() {
        while (running) {
            try {
                int index = codec.dequeueOutputBuffer(bufferInfo, 10000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onFormatChanged();
                } else if (index >= 0) {
                    consume(index);
                }
            } catch (IllegalStateException e) {
                break;
            } catch (Exception e) {
                if (sink != null) {
                    sink.onEncoderMessage("视频编码异常: " + e.getMessage());
                }
                break;
            }
        }
    }

    private void onFormatChanged() {
        MediaFormat of = codec.getOutputFormat();
        try {
            ByteBuffer csd0 = of.getByteBuffer("csd-0");
            ByteBuffer csd1 = of.getByteBuffer("csd-1");
            if (csd0 != null) {
                byte[] b0 = new byte[csd0.remaining()];
                csd0.get(b0);
                List<byte[]> nals = CodecUtil.splitNals(b0, 0, b0.length);
                if (!nals.isEmpty()) {
                    sps = CodecUtil.stripStartCode(nals.get(0));
                }
                if (nals.size() > 1) {
                    pps = CodecUtil.stripStartCode(nals.get(1));
                }
            }
            if (csd1 != null && pps == null) {
                byte[] b1 = new byte[csd1.remaining()];
                csd1.get(b1);
                pps = CodecUtil.stripStartCode(b1);
            }
            if (sps != null && pps != null) {
                headerPrefix = CodecUtil.joinNals(java.util.Arrays.asList(
                        CodecUtil.stripStartCode(sps), CodecUtil.stripStartCode(pps)));
                byte[] packed = CodecUtil.packVideoCsd(sps, pps);
                if (sink != null) {
                    sink.onConfig(packed);
                }
                if (sink != null) {
                    sink.onEncoderMessage("视频编码 " + width + "x" + height + " 已就绪");
                }
            }
        } catch (Exception e) {
            if (sink != null) {
                sink.onEncoderMessage("解析视频配置失败: " + e.getMessage());
            }
        }
    }

    private void consume(int index) {
        try {
            ByteBuffer buf = codec.getOutputBuffer(index);
            if (buf != null && bufferInfo.size > 0
                    && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                byte[] raw = new byte[bufferInfo.size];
                buf.position(bufferInfo.offset);
                buf.get(raw, 0, bufferInfo.size);
                byte[] annex = CodecUtil.toAnnexB(raw, 0, raw.length);
                boolean key = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                byte[] out = annex;
                if (key && headerPrefix != null) {
                    out = new byte[headerPrefix.length + annex.length];
                    System.arraycopy(headerPrefix, 0, out, 0, headerPrefix.length);
                    System.arraycopy(annex, 0, out, headerPrefix.length, annex.length);
                }
                if (sink != null) {
                    sink.onFrame(out, out.length, bufferInfo.presentationTimeUs / 1000L, key);
                }
            }
        } finally {
            codec.releaseOutputBuffer(index, false);
        }
    }

    public void stop() {
        running = false;
        if (drainThread != null) {
            try {
                drainThread.join(500);
            } catch (InterruptedException ignored) {
            }
            drainThread = null;
        }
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
        if (inputSurface != null) {
            inputSurface.release();
            inputSurface = null;
        }
    }
}