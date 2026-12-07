package com.carcast.sender;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;

/**
 * 前台服务：屏幕采集 + 编码 + 推流。退出界面也能继续投。
 */
public class ScreenCastService extends Service {

    public static final String ACTION_START = "com.carcast.sender.action.START";
    public static final String ACTION_STOP = "com.carcast.sender.action.STOP";

    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_MAX_DIM = "maxDim";
    public static final String EXTRA_BITRATE = "bitrate";
    public static final String EXTRA_FPS = "fps";
    public static final String EXTRA_AUDIO = "audio";

    private static final String CHANNEL_ID = "carcast_cast";
    private static final int NOTIFICATION_ID = 2710;

    /** 由 MainActivity 在申请到录屏权限后塞进来 */
    public static int sResultCode;
    public static Intent sResultData;

    /** 界面状态回调（简单起见用静态引用） */
    public interface StatusListener {
        void onStatus(String text);

        void onStopped();
    }

    private static volatile StatusListener sListener;

    public static void setStatusListener(StatusListener l) {
        sListener = l;
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private VideoEncoder videoEncoder;
    private AudioEncoder audioEncoder;
    private CastClient client;
    private volatile boolean casting;

    /** 每次开始/停止都自增，用来丢弃已经过期的后台连接结果 */
    private volatile int sessionToken;

    // 采集参数，切换单应用 / 屏幕旋转后要按新尺寸重建
    private String targetHost;
    private int targetMaxDim = 1920;
    private int targetBitrate = 5000000;
    private int targetFps = 30;
    private boolean targetAudio = true;
    private int densityDpi = 160;
    private int currentRotation;
    private int currentWidth;
    private int currentHeight;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final VideoEncoder.Sink videoSink = new VideoEncoder.Sink() {
        @Override
        public void onConfig(byte[] packedCsd) {
            if (client != null) {
                client.sendVideoConfig(packedCsd);
            }
        }

        @Override
        public void onFrame(byte[] data, int length, long ptsMs, boolean keyFrame) {
            if (client != null) {
                client.sendVideoFrame(data, 0, length, ptsMs, keyFrame);
            }
        }

        @Override
        public void onEncoderMessage(String msg) {
            post(msg);
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopCasting();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action) && !casting) {
            startForegroundCompat();
            String host = intent.getStringExtra(EXTRA_HOST);
            int port = intent.getIntExtra(EXTRA_PORT, 27100);
            int maxDim = intent.getIntExtra(EXTRA_MAX_DIM, 1920);
            int bitrate = intent.getIntExtra(EXTRA_BITRATE, 5000000);
            int fps = intent.getIntExtra(EXTRA_FPS, 30);
            boolean audio = intent.getBooleanExtra(EXTRA_AUDIO, true);
            startCasting(host, port, maxDim, bitrate, fps, audio);
        }
        return START_NOT_STICKY;
    }

    private void startForegroundCompat() {
        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Intent stopIntent = new Intent(this, ScreenCastService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        builder.setContentTitle("CarCast 正在投屏")
                .setContentText("手机画面正投到车机，点这里可以停止")
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止投屏", stopPi);
        Notification n = builder.build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "投屏状态",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("CarCast 投屏时的常驻通知");
        nm.createNotificationChannel(channel);
    }

    private void startCasting(String host, int port, int maxDim, int bitrate, int fps, boolean audio) {
        if (sResultData == null) {
            post("没有拿到录屏授权，请重新点开始");
            stopSelf();
            return;
        }
        if (host == null || host.trim().length() == 0) {
            post("车机地址为空");
            stopSelf();
            return;
        }
        try {
            MediaProjectionManager mgr =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mgr.getMediaProjection(sResultCode, sResultData);
            if (projection == null) {
                post("录屏授权失效，请重新开始");
                stopSelf();
                return;
            }
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    stopCasting();
                    stopSelf();
                }

                /**
                 * 单应用投屏切换 App、设备旋转时触发，采集区域尺寸会变。
                 * 需要按新尺寸重建编码器，否则画面会拉伸。
                 */
                @Override
                public void onCapturedContentResize(int width, int height) {
                    post("采集区域变化 " + width + "x" + height + "，正在适配");
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            handleContentResize(width, height);
                        }
                    });
                }
            }, mainHandler);

            DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            Display display = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null) {
                post("取不到屏幕信息");
                stopSelf();
                return;
            }
            Point real = new Point();
            display.getRealSize(real);
            int rotationDegrees = 0;
            switch (display.getRotation()) {
                case android.view.Surface.ROTATION_90:
                    rotationDegrees = 90;
                    break;
                case android.view.Surface.ROTATION_180:
                    rotationDegrees = 180;
                    break;
                case android.view.Surface.ROTATION_270:
                    rotationDegrees = 270;
                    break;
                default:
                    rotationDegrees = 0;
                    break;
            }
            DisplayMetrics metrics = new DisplayMetrics();
            display.getRealMetrics(metrics);
            int densityDpi = metrics.densityDpi;

            this.targetHost = host.trim();
            this.targetMaxDim = maxDim;
            this.targetBitrate = bitrate;
            this.targetFps = fps;
            this.targetAudio = audio;
            this.densityDpi = densityDpi;
            this.currentRotation = rotationDegrees;

            // 按最长边等比缩放，并对齐到 16 的倍数（硬编码器要求）
            int[] capture = computeCaptureSize(real.x, real.y, densityDpi);
            int capW = capture[0];
            int capH = capture[1];
            int capDpi = capture[2];

            // 建立 TCP 连接和握手会阻塞，必须离开主线程（Android 7+ 主线程做网络会抛
            // NetworkOnMainThreadException，表现就是刚点开始就失败、车机收不到任何连接）
            final String hostToUse = this.targetHost;
            final int portToUse = port;
            final int wToUse = capW;
            final int hToUse = capH;
            final int dpiToUse = capDpi;
            final int rotToUse = rotationDegrees;
            final boolean audioToUse = audio;
            final int token = ++sessionToken;

            post("正在连接 " + hostToUse + ":" + portToUse + " …");

            Thread connectThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    final CastClient c = new CastClient(new CastClient.Listener() {
                        @Override
                        public void onDisconnected(final String reason) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    // 还在连接阶段的失败由 connect 返回值统一处理，这里只报断线
                                    if (!casting) {
                                        return;
                                    }
                                    post(reason);
                                    stopCasting();
                                    stopSelf();
                                }
                            });
                        }

                        @Override
                        public void onInfo(String msg) {
                            post(msg);
                        }
                    });

                    final int remoteWidth = c.connect(hostToUse, portToUse, Build.MODEL,
                            wToUse, hToUse, dpiToUse, rotToUse, targetFps, audioToUse);

                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (token != sessionToken) {
                                c.close();
                                return;
                            }
                            if (remoteWidth < 0) {
                                post("连不上车机 " + hostToUse + ":" + portToUse
                                        + "，确认手机和电脑在同一个局域网");
                                stopCasting();
                                stopSelf();
                                return;
                            }
                            client = c;

                            // 车机在回包里可能要求更小的分辨率/帧率，按它的来
                            int finalW = wToUse;
                            int finalH = hToUse;
                            int finalDpi = dpiToUse;
                            int finalFps = targetFps;
                            boolean renegotiate = false;

                            int remoteMax = c.getRemoteMaxDim();
                            int remoteFps = c.getRemoteMaxFps();
                            if (remoteMax > 0 && Math.max(wToUse, hToUse) > remoteMax) {
                                int[] capped = scaleTo(wToUse, hToUse, dpiToUse, remoteMax);
                                finalW = capped[0];
                                finalH = capped[1];
                                finalDpi = capped[2];
                                renegotiate = true;
                            }
                            if (remoteFps > 0 && remoteFps < finalFps) {
                                finalFps = remoteFps;
                                renegotiate = true;
                            }
                            if (renegotiate) {
                                post("车机要求 " + (remoteMax > 0 ? remoteMax + "P 级" : "原尺寸")
                                        + " / " + finalFps + " 帧，已按它调整");
                                targetFps = finalFps;
                                c.sendHello(Build.MODEL, finalW, finalH, finalDpi,
                                        rotToUse, finalFps, audioToUse);
                            }

                            if (!startVideoPipeline(finalW, finalH, finalDpi)) {
                                stopCasting();
                                stopSelf();
                                return;
                            }
                            if (audioToUse) {
                                audioEncoder = new AudioEncoder(new AudioEncoder.Sink() {
                                    @Override
                                    public void onConfig(byte[] asc) {
                                        if (client != null) {
                                            client.sendAudioConfig(asc);
                                        }
                                    }

                                    @Override
                                    public void onFrame(byte[] data, int length, long ptsMs) {
                                        if (client != null) {
                                            client.sendAudioFrame(data, 0, length, ptsMs);
                                        }
                                    }

                                    @Override
                                    public void onMessage(String msg) {
                                        post(msg);
                                    }
                                });
                                if (audioEncoder.prepare(projection)) {
                                    audioEncoder.start();
                                } else {
                                    audioEncoder = null;
                                    post("当前系统不支持内录音频，只有画面");
                                }
                            }
                            casting = true;
                            post("投屏中 " + finalW + "x" + finalH + " -> " + hostToUse);
                        }
                    });
                }
            }, "carcast-connect");
            connectThread.setDaemon(true);
            connectThread.start();
        } catch (Exception e) {
            post("启动投屏失败: " + e.getMessage());
            stopCasting();
            stopSelf();
        }
    }

    /** 按最长边等比缩放，并对齐到 16 的倍数，返回 {宽, 高, dpi} */
    private int[] computeCaptureSize(int srcW, int srcH, int srcDpi) {
        float scale = 1f;
        int longest = Math.max(srcW, srcH);
        if (targetMaxDim > 0 && longest > targetMaxDim) {
            scale = targetMaxDim / (float) longest;
        }
        int w = align16((int) (srcW * scale));
        int h = align16((int) (srcH * scale));
        int dpi = (int) (srcDpi * scale);
        if (dpi <= 0) {
            dpi = 160;
        }
        return new int[]{w, h, dpi};
    }

    /** 按指定最长边缩放，并对齐到 16 的倍数（车机要求的尺寸） */
    private int[] scaleTo(int srcW, int srcH, int srcDpi, int limit) {
        float scale = 1f;
        int longest = Math.max(srcW, srcH);
        if (limit > 0 && longest > limit) {
            scale = limit / (float) longest;
        }
        int w = align16((int) (srcW * scale));
        int h = align16((int) (srcH * scale));
        int dpi = (int) (srcDpi * scale);
        if (dpi <= 0) {
            dpi = 160;
        }
        return new int[]{w, h, dpi};
    }

    /** 建编码器 + VirtualDisplay，切换尺寸时整体重建 */
    private boolean startVideoPipeline(int capW, int capH, int capDpi) {
        if (projection == null) {
            return false;
        }
        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
            if (videoEncoder != null) {
                videoEncoder.stop();
                videoEncoder = null;
            }
            videoEncoder = new VideoEncoder(videoSink);
            videoEncoder.prepare(capW, capH, targetBitrate, targetFps);
            videoEncoder.start();
            virtualDisplay = projection.createVirtualDisplay("CarCast", capW, capH, capDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    videoEncoder.getInputSurface(), null, null);
            currentWidth = capW;
            currentHeight = capH;
            return true;
        } catch (Exception e) {
            post("启动编码失败: " + e.getMessage());
            return false;
        }
    }

    /** 单应用切换 / 屏幕旋转后按新尺寸重建 */
    private void handleContentResize(int w, int h) {
        if (!casting || client == null || projection == null || w <= 0 || h <= 0) {
            return;
        }
        int[] capture = computeCaptureSize(w, h, densityDpi);
        int rotation = displayRotationDegrees();
        if (capture[0] == currentWidth && capture[1] == currentHeight && rotation == currentRotation) {
            return;
        }
        currentRotation = rotation;
        // 先重新握手告诉车机新尺寸，让它重建解码器，再换编码器
        client.sendHello(Build.MODEL, capture[0], capture[1], capture[2],
                rotation, targetFps, targetAudio);
        if (!startVideoPipeline(capture[0], capture[1], capture[2])) {
            stopCasting();
            stopSelf();
            return;
        }
        post("已适配新尺寸 " + capture[0] + "x" + capture[1]);
    }

    private int displayRotationDegrees() {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        Display display = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            return currentRotation;
        }
        switch (display.getRotation()) {
            case android.view.Surface.ROTATION_90:
                return 90;
            case android.view.Surface.ROTATION_180:
                return 180;
            case android.view.Surface.ROTATION_270:
                return 270;
            default:
                return 0;
        }
    }

    private static int align16(int v) {
        int n = (v / 16) * 16;
        return n < 16 ? 16 : n;
    }

    private void stopCasting() {
        casting = false;
        sessionToken++;
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        if (videoEncoder != null) {
            videoEncoder.stop();
            videoEncoder = null;
        }
        if (audioEncoder != null) {
            audioEncoder.stop();
            audioEncoder = null;
        }
        if (client != null) {
            client.close();
            client = null;
        }
        // 先把引用摘掉再 stop，避免 onStop 回调里递归调用本方法
        MediaProjection projectionToStop = projection;
        projection = null;
        if (projectionToStop != null) {
            try {
                projectionToStop.stop();
            } catch (Exception ignored) {
            }
        }
        post("已停止投屏");
        StatusListener l = sListener;
        if (l != null) {
            l.onStopped();
        }
    }

    private void post(String text) {
        StatusListener l = sListener;
        if (l != null) {
            l.onStatus(text);
        }
    }

    @Override
    public void onDestroy() {
        stopCasting();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        super.onDestroy();
    }
}