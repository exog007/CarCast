package com.carcast.receiver;

import android.content.Context;
import android.util.AttributeSet;
import android.view.TextureView;

/**
 * 按视频宽高比自适应、并支持 0/90/180/270 度旋转的 TextureView。
 * 车机屏幕比例千差万别，竖屏手机投过来时靠它转一下能多占不少面积。
 */
public class AspectTextureView extends TextureView {

    private int videoWidth;
    private int videoHeight;
    private int quadrant;

    public AspectTextureView(Context context) {
        super(context);
    }

    public AspectTextureView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public AspectTextureView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setVideoSize(int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (width == videoWidth && height == videoHeight) {
            return;
        }
        videoWidth = width;
        videoHeight = height;
        requestLayout();
    }

    public void setQuadrant(int q) {
        int nq = ((q % 4) + 4) % 4;
        if (nq == quadrant) {
            return;
        }
        quadrant = nq;
        setRotation(quadrant * 90f);
        requestLayout();
    }

    public int getQuadrant() {
        return quadrant;
    }

    public void resetVideoSize() {
        videoWidth = 0;
        videoHeight = 0;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int containerW = MeasureSpec.getSize(widthMeasureSpec);
        int containerH = MeasureSpec.getSize(heightMeasureSpec);
        if (videoWidth <= 0 || videoHeight <= 0 || containerW <= 0 || containerH <= 0) {
            setMeasuredDimension(containerW, containerH);
            return;
        }
        float ratio = videoWidth / (float) videoHeight;
        boolean swapped = quadrant == 1 || quadrant == 3;
        float displayRatio = swapped ? 1f / ratio : ratio;

        float w;
        float h;
        if (containerW / (float) containerH > displayRatio) {
            h = containerH;
            w = containerH * displayRatio;
        } else {
            w = containerW;
            h = containerW / displayRatio;
        }
        if (swapped) {
            setMeasuredDimension((int) h, (int) w);
        } else {
            setMeasuredDimension((int) w, (int) h);
        }
    }
}