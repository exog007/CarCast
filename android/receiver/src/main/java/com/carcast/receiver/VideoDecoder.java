package com.carcast.receiver;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;

import com.carcast.proto.CodecUtil;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * H.264 硬解，输出到 Surface（TextureView 提供）。
 * 所有方法都在接收线程上调用，内部不再加锁。
 */
public final class VideoDecoder {

    public interface Listener {
        void onVideoSize(int width, int height);

        void onDecoderMessage(String msg);
    }

    private static final String MIME = "video/avc";
    private static final long DEQUEUE_TIMEOUT_US = 8000;

    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    private final Listener listener;

    private MediaCodec codec;
    private Surface surface;
    private byte[] sps;
    private byte[] pps;
    private int declaredWidth;
    private int declaredHeight;
    private int rotation;
    private boolean inputStarted;
    private int decodedFrames;
    private long firstFrameAt;
    private int measuredFps;

    public VideoDecoder(Listener listener) {
        this.listener = listener;
    }

    public void setSurface(Surface s) {
        if (surface == s) {
            return;
        }
        release();
        surface = s;
    }

    public void setDeclaredSize(int w, int h, int rotationQuadrant) {
        rotation = rotationQuadrant;
        if (w == declaredWidth && h == declaredHeight) {
            return;
        }
        declaredWidth = w;
        declaredHeight = h;
        // 尺寸变化说明对端重新配置了编码器，重建解码器
        if (codec != null && (declaredWidth > 0)) {
            recreate();
        }
    }

    /** 只改显示方向，不需要重建解码器 */
    public void setRotationQuadrant(int quadrant) {
        this.rotation = quadrant;
    }

    public void setCodecConfig(byte[] sps, byte[] pps) {
        this.sps = sps;
        this.pps = pps;
        recreate();
    }

    private void recreate() {
        release();
        // 下一帧到来时再懒加载，避免配置顺序问题
    }

    private void ensureCodec() throws IOException {
        if (codec != null) {
            return;
        }
        if (surface == null || sps == null || sps.length == 0) {
            return;
        }
        int w = declaredWidth > 0 ? declaredWidth : 1280;
        int h = declaredHeight > 0 ? declaredHeight : 720;
        MediaFormat format = MediaFormat.createVideoFormat(MIME, w, h);
        format.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
        if (pps != null && pps.length > 0) {
            format.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
        }
        codec = MediaCodec.createDecoderByType(MIME);
        codec.configure(format, surface, null, 0);
        codec.start();
        inputStarted = true;
        if (listener != null) {
            listener.onDecoderMessage("视频解码器已启动 " + w + "x" + h);
        }
    }

    /**
     * 送一帧（Annex-B access unit）。
     */
    public void decode(byte[] data, int offset, int length, long ptsMs) {
        if (length <= 0) {
            return;
        }
        try {
            ensureCodec();
            if (codec == null) {
                return;
            }
            drainOutput();
            int inIndex = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
            if (inIndex < 0) {
                // 解码器积压，丢帧；对端每秒一个关键帧，能自动恢复
                return;
            }
            ByteBuffer inBuf = codec.getInputBuffer(inIndex);
            if (inBuf == null) {
                return;
            }
            inBuf.clear();
            inBuf.put(data, offset, length);
            codec.queueInputBuffer(inIndex, 0, length, ptsMs * 1000L, 0);
            drainOutput();
        } catch (Exception e) {
            fail("解码失败: " + e);
        }
    }

    private void drainOutput() {
        while (true) {
            int outIndex;
            try {
                outIndex = codec.dequeueOutputBuffer(bufferInfo, 0);
            } catch (Exception e) {
                fail("取解码输出失败: " + e);
                return;
            }
            if (outIndex >= 0) {
                codec.releaseOutputBuffer(outIndex, true);
                countFrame();
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat fmt = codec.getOutputFormat();
                int w = fmt.containsKey("width") ? fmt.getInteger("width") : declaredWidth;
                int h = fmt.containsKey("height") ? fmt.getInteger("height") : declaredHeight;
                if (listener != null && w > 0 && h > 0) {
                    listener.onVideoSize(w, h);
                }
            } else {
                return;
            }
        }
    }

    private void countFrame() {
        decodedFrames++;
        long now = System.currentTimeMillis();
        if (firstFrameAt == 0) {
            firstFrameAt = now;
            return;
        }
        long elapsed = now - firstFrameAt;
        if (elapsed >= 2000) {
            measuredFps = (int) (decodedFrames * 1000 / elapsed);
            decodedFrames = 0;
            firstFrameAt = now;
        }
    }

    public int getFps() {
        return measuredFps;
    }

    private void fail(String msg) {
        release();
        if (listener != null) {
            listener.onDecoderMessage(msg);
        }
    }

    public void release() {
        if (codec != null) {
            try {
                if (inputStarted) {
                    codec.stop();
                }
            } catch (Exception ignored) {
            }
            try {
                codec.release();
            } catch (Exception ignored) {
            }
            codec = null;
            inputStarted = false;
        }
    }
}