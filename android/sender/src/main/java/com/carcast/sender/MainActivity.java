package com.carcast.sender;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import com.carcast.proto.CastProtocol;

/**
 * 发送端主界面：发现车机、选画质、发起投屏。
 */
public class MainActivity extends Activity implements ScreenCastService.StatusListener {

    private static final int REQ_PROJECTION = 100;
    private static final int REQ_NOTIFY = 101;

    private EditText etIp;
    private TextView tvFound;
    private TextView tvStatus;
    private Button btnCast;
    private RadioGroup rgQuality;
    private CheckBox cbAudio;

    private DiscoveryListener discovery;
    private String lastFoundIp;

    private int maxDim = 1280;
    private int bitrate = 2500000;
    private int fps = 30;
    private boolean casting;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        etIp = (EditText) findViewById(R.id.et_ip);
        tvFound = (TextView) findViewById(R.id.tv_found);
        tvStatus = (TextView) findViewById(R.id.tv_status);
        btnCast = (Button) findViewById(R.id.btn_cast);
        rgQuality = (RadioGroup) findViewById(R.id.rg_quality);
        cbAudio = (CheckBox) findViewById(R.id.cb_audio);

        rgQuality.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (checkedId == R.id.rb_720) {
                    maxDim = 1280;
                    bitrate = 2500000;
                } else if (checkedId == R.id.rb_1080) {
                    maxDim = 1920;
                    bitrate = 5000000;
                } else {
                    maxDim = 2560;
                    bitrate = 10000000;
                }
            }
        });

        btnCast.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (casting) {
                    Intent stop = new Intent(MainActivity.this, ScreenCastService.class)
                            .setAction(ScreenCastService.ACTION_STOP);
                    startService(stop);
                    casting = false;
                    updateCastButton();
                    tvStatus.setText("正在停止…");
                } else {
                    requestProjection();
                }
            }
        });

        tvFound.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (lastFoundIp != null) {
                    etIp.setText(lastFoundIp);
                    Toast.makeText(MainActivity.this, "已填入 " + lastFoundIp, Toast.LENGTH_SHORT).show();
                }
            }
        });

        startDiscovery();
        askNotificationPermission();
    }

    private void startDiscovery() {
        discovery = new DiscoveryListener(new DiscoveryListener.Listener() {
            @Override
            public void onDevice(final String name, final String ip, final int port,
                                 final int width, final int height) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        lastFoundIp = ip;
                        tvFound.setText("✓ " + name + "\n" + ip + ":" + port
                                + "\n屏幕 " + width + "x" + height + " · 点这里填入地址");
                        if (etIp.getText().toString().trim().length() == 0) {
                            etIp.setText(ip);
                        }
                    }
                });
            }
        });
        discovery.start();
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            }
        }
    }

    private void requestProjection() {
        String host = etIp.getText().toString().trim();
        if (host.length() == 0) {
            Toast.makeText(this, "先等自动发现，或手动填车机 IP（车机屏幕上能看到）",
                    Toast.LENGTH_LONG).show();
            return;
        }
        MediaProjectionManager mgr =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (mgr == null) {
            Toast.makeText(this, "系统不支持录屏投屏", Toast.LENGTH_SHORT).show();
            return;
        }
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PROJECTION) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            tvStatus.setText("你取消了录屏授权，没授权就没法投屏");
            return;
        }
        ScreenCastService.sResultCode = resultCode;
        ScreenCastService.sResultData = data;

        Intent intent = new Intent(this, ScreenCastService.class)
                .setAction(ScreenCastService.ACTION_START)
                .putExtra(ScreenCastService.EXTRA_HOST, etIp.getText().toString().trim())
                .putExtra(ScreenCastService.EXTRA_PORT, CastProtocol.DEFAULT_PORT)
                .putExtra(ScreenCastService.EXTRA_MAX_DIM, maxDim)
                .putExtra(ScreenCastService.EXTRA_BITRATE, bitrate)
                .putExtra(ScreenCastService.EXTRA_FPS, fps)
                .putExtra(ScreenCastService.EXTRA_AUDIO, cbAudio.isChecked());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        casting = true;
        updateCastButton();
        tvStatus.setText("正在连接车机…");
    }

    private void updateCastButton() {
        btnCast.setText(casting ? R.string.stop_cast : R.string.start_cast);
        btnCast.setBackgroundColor(casting ? 0xFFDC2626 : 0xFF2563EB);
    }

    @Override
    public void onStatus(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                tvStatus.setText(text);
            }
        });
    }

    @Override
    public void onStopped() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                casting = false;
                updateCastButton();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        ScreenCastService.setStatusListener(this);
        if (discovery == null) {
            startDiscovery();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ScreenCastService.setStatusListener(null);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (discovery != null) {
            discovery.stop();
            discovery = null;
        }
    }
}