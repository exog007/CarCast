package com.carcast.receiver;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import com.carcast.proto.CastProtocol;

/**
 * 车机端主界面：全屏显示投屏画面，左上角浮动面板显示本机地址和状态。
 */
public class MainActivity extends Activity implements CastServer.Listener {

    private static final String TAG = "CarCast-Rx";

    private AspectTextureView videoView;
    private TextView tvIp;
    private TextView tvStatus;
    private TextView tvEmpty;
    private TextView tvHint;
    private LinearLayout panel;
    private Button btnRotate;
    private Button btnAudio;

    private CastServer server;
    private Beacon beacon;
    private Surface surface;
    private int quadrant;
    private boolean autoRotate = true;
    private boolean audioMuted;

    // 下发画质上限：手机端（尤其 iOS 自签版）没法自己选，就由车机说了算
    private static final String[] RES_LABELS = {"480P", "720P", "1080P", "原始"};
    private static final int[] RES_VALUES = {854, 1280, 1920, 0};
    private static final String[] FPS_LABELS = {"15 帧", "24 帧", "30 帧", "60 帧"};
    private static final int[] FPS_VALUES = {15, 24, 30, 60};
    private Spinner spRes;
    private Spinner spFps;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        videoView = (AspectTextureView) findViewById(R.id.video_view);
        tvIp = (TextView) findViewById(R.id.tv_ip);
        tvStatus = (TextView) findViewById(R.id.tv_status);
        tvEmpty = (TextView) findViewById(R.id.tv_empty);
        tvHint = (TextView) findViewById(R.id.tv_hint);
        panel = (LinearLayout) findViewById(R.id.panel);
        btnRotate = (Button) findViewById(R.id.btn_rotate);
        btnAudio = (Button) findViewById(R.id.btn_audio);
        Button btnHide = (Button) findViewById(R.id.btn_hide);

        Point size = getScreenSize();

        prefs = getSharedPreferences("carcast_receiver", MODE_PRIVATE);
        tvIp.setText(NetUtil.getLocalIpv4() + ":" + CastProtocol.DEFAULT_PORT);

        server = new CastServer(this);
        server.setScreenSize(size.x, size.y);
        server.setAudioEnabled(true);
        server.setAutoRotate(true);
        applyQualityFromPrefs();
        server.start();

        String deviceName = android.os.Build.MODEL + " 车机";
        beacon = new Beacon(deviceName, size.x, size.y);
        beacon.start();

        videoView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                Point s = getScreenSize();
                st.setDefaultBufferSize(s.x, s.y);
                surface = new Surface(st);
                server.setSurface(surface);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                server.setSurface(null);
                if (surface != null) {
                    surface.release();
                    surface = null;
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });

        btnRotate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                autoRotate = false;
                quadrant = (quadrant + 1) % 4;
                applyQuadrant(quadrant);
                server.setRotationQuadrant(quadrant);
            }
        });

        btnAudio.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                audioMuted = !audioMuted;
                server.setAudioMuted(audioMuted);
                btnAudio.setText(audioMuted ? R.string.audio_off : R.string.audio_on);
            }
        });

        btnHide.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                panel.setVisibility(View.GONE);
                tvStatus.setVisibility(View.GONE);
            }
        });

        // 点画面任意位置重新唤出面板
        videoView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                panel.setVisibility(panel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                tvStatus.setVisibility(View.VISIBLE);
            }
        });

        setupQualitySpinners();
        updateRotateLabel();
    }

    /** 面板最上面加两个下拉：手机端连上来时按这里的档位推流 */
    private void setupQualitySpinners() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView label = new TextView(this);
        label.setText("画质 ");
        label.setTextColor(0xFFFFFFFF);
        label.setTextSize(13f);
        row.addView(label);

        spRes = new Spinner(this);
        ArrayAdapter<String> resAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, RES_LABELS);
        resAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spRes.setAdapter(resAdapter);
        row.addView(spRes);

        TextView gap = new TextView(this);
        gap.setText("   ");
        row.addView(gap);

        spFps = new Spinner(this);
        ArrayAdapter<String> fpsAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, FPS_LABELS);
        fpsAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spFps.setAdapter(fpsAdapter);
        row.addView(spFps);

        panel.addView(row, 0);

        int resIndex = prefs.getInt("resIndex", 1);
        int fpsIndex = prefs.getInt("fpsIndex", 2);
        spRes.setSelection(Math.max(0, Math.min(RES_VALUES.length - 1, resIndex)), false);
        spFps.setSelection(Math.max(0, Math.min(FPS_VALUES.length - 1, fpsIndex)), false);

        AdapterView.OnItemSelectedListener changed = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                prefs.edit()
                        .putInt("resIndex", spRes.getSelectedItemPosition())
                        .putInt("fpsIndex", spFps.getSelectedItemPosition())
                        .apply();
                applyQualityFromPrefs();
                tvStatus.setText("画质下限已设为 " + RES_LABELS[spRes.getSelectedItemPosition()]
                        + " · " + FPS_LABELS[spFps.getSelectedItemPosition()]
                        + "（下次连接生效）");
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        };
        spRes.setOnItemSelectedListener(changed);
        spFps.setOnItemSelectedListener(changed);
    }

    private void applyQualityFromPrefs() {
        int resIndex = Math.max(0, Math.min(RES_VALUES.length - 1, prefs.getInt("resIndex", 1)));
        int fpsIndex = Math.max(0, Math.min(FPS_VALUES.length - 1, prefs.getInt("fpsIndex", 2)));
        if (server != null) {
            server.setQuality(RES_VALUES[resIndex], FPS_VALUES[fpsIndex]);
        }
    }

    private void updateRotateLabel() {
        btnRotate.setText("旋转 " + (quadrant * 90) + "°");
    }

    private void applyQuadrant(int q) {
        quadrant = q;
        videoView.setQuadrant(q);
        updateRotateLabel();
    }

    private Point getScreenSize() {
        Point p = new Point();
        try {
            getWindowManager().getDefaultDisplay().getRealSize(p);
        } catch (Exception e) {
            p.set(1920, 720);
        }
        if (p.x <= 0 || p.y <= 0) {
            p.set(1920, 720);
        }
        return p;
    }

    @Override
    public void onStatus(final String text) {
        Log.d(TAG, text);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                tvStatus.setText(text);
            }
        });
    }

    @Override
    public void onClientChanged(final String name, final String ip, final boolean connected) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (connected) {
                    tvIp.setText("正在投屏：" + name);
                    tvIp.setTextSize(18f);
                    tvEmpty.setVisibility(View.GONE);
                    tvHint.setVisibility(View.GONE);
                } else {
                    tvIp.setText(NetUtil.getLocalIpv4() + ":" + CastProtocol.DEFAULT_PORT);
                    tvIp.setTextSize(20f);
                    tvEmpty.setVisibility(View.VISIBLE);
                    tvHint.setVisibility(View.VISIBLE);
                    videoView.resetVideoSize();
                }
            }
        });
    }

    @Override
    public void onVideoSize(final int width, final int height) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                videoView.setVideoSize(width, height);
                tvEmpty.setVisibility(View.GONE);
            }
        });
    }

    @Override
    public void onPeerRotation(final int q) {
        if (!autoRotate) {
            return;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                applyQuadrant(q);
            }
        });
    }

    @Override
    public void onStat(String text) {
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
    }

    private void hideSystemUi() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (server != null) {
            server.stop();
        }
        if (beacon != null) {
            beacon.stop();
        }
    }
}