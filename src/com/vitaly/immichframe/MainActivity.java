package com.vitaly.immichframe;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * One activity, two screens: the slideshow and the settings form.
 * Slideshow is chrome-less; a tap reveals a thin bar with the Settings button.
 */
public class MainActivity extends Activity implements SlideshowEngine.Listener {

    private FrameLayout root;
    private FrameLayout showRoot;
    private LinearLayout bar;
    private TextView infoText;
    private TextView errText;
    private SlideshowEngine engine;
    private SettingsScreen settings;
    private boolean settingsOpen;
    private KeyguardManager.KeyguardLock keyguardLock;

    private final Handler ui = new Handler();

    private final Runnable hideBar = new Runnable() {
        public void run() {
            if (bar != null) {
                bar.setVisibility(View.GONE);
            }
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Tls.init(getApplicationContext());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Draw above the keyguard so the frame is visible straight after boot / unlock.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        // On 4.2 the swipe-to-unlock keyguard re-arms whenever the screen turns off,
        // and it swallows taps meant for the frame. Hold a keyguard lock instead.
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null) {
            keyguardLock = km.newKeyguardLock("immichframe");
            keyguardLock.disableKeyguard();
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        setContentView(root);

        showRoot = new FrameLayout(this);
        showRoot.setBackgroundColor(0xFF000000);
        showRoot.setClickable(true);
        showRoot.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toggleBar();
            }
        });
        showRoot.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                openSettings();
                return true;
            }
        });
        root.addView(showRoot, new FrameLayout.LayoutParams(-1, -1));

        buildBar();
        buildError();

        if (Cfg.configured(this)) {
            startShow();
        } else {
            openSettings();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (keyguardLock != null) {
            keyguardLock.disableKeyguard();
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildBar() {
        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xCC000000);
        bar.setPadding(dp(12), dp(8), dp(8), dp(8));
        bar.setVisibility(View.GONE);

        infoText = new TextView(this);
        infoText.setTextColor(0xFFEEEEEE);
        infoText.setTextSize(13);
        bar.addView(infoText, new LinearLayout.LayoutParams(0, -2, 1f));

        Button b = new Button(this);
        b.setText("Settings");
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openSettings();
            }
        });
        bar.addView(b);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.gravity = Gravity.TOP;
        root.addView(bar, lp);
    }

    private void buildError() {
        errText = new TextView(this);
        errText.setTextColor(0xFFFF8080);
        errText.setTextSize(13);
        errText.setBackgroundColor(0xCC000000);
        errText.setPadding(dp(12), dp(10), dp(12), dp(10));
        errText.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.gravity = Gravity.BOTTOM;
        root.addView(errText, lp);
    }

    private void toggleBar() {
        ui.removeCallbacks(hideBar);
        if (bar.getVisibility() == View.VISIBLE) {
            bar.setVisibility(View.GONE);
        } else {
            updateInfo();
            bar.setVisibility(View.VISIBLE);
            ui.postDelayed(hideBar, 6000);
        }
    }

    private void updateInfo() {
        String album = Cfg.str(this, Cfg.ALBUM_NAME, "");
        if (album.length() == 0) {
            album = "All photos";
        }
        int sec = Cfg.num(this, Cfg.INTERVAL, 5);
        infoText.setText(album + "  ·  " + sec + "s  ·  " + Cfg.str(this, Cfg.SERVER, ""));
    }

    private void startShow() {
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        showRoot.removeAllViews();
        String albumId = Cfg.str(this, Cfg.ALBUM_ID, "");
        if (albumId.length() == 0) {
            albumId = null;
        }
        try {
            engine = new SlideshowEngine(showRoot, this);
            engine.setFill(Cfg.bool(this, Cfg.FILL, true));
            engine.start(new Immich(Cfg.str(this, Cfg.SERVER, ""), Cfg.str(this, Cfg.KEY, "")),
                    albumId, Cfg.num(this, Cfg.INTERVAL, 5) * 1000);
        } catch (Exception e) {
            engine = null;
            showError("Bad server address: " + e.getMessage());
        }
        updateInfo();
    }

    private void openSettings() {
        settingsOpen = true;
        ui.removeCallbacks(hideBar);
        bar.setVisibility(View.GONE);
        errText.setVisibility(View.GONE);
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        showRoot.removeAllViews();
        if (settings == null) {
            settings = new SettingsScreen(this, new SettingsScreen.Done() {
                public void onDone() {
                    closeSettings();
                }
            });
        }
        if (settings.root.getParent() != null) {
            ((FrameLayout) settings.root.getParent()).removeView(settings.root);
        }
        root.addView(settings.root, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeSettings() {
        settingsOpen = false;
        if (settings != null && settings.root.getParent() != null) {
            root.removeView(settings.root);
        }
        startShow();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (settingsOpen) {
                if (Cfg.configured(this)) {
                    closeSettings();
                } else {
                    finish();
                }
                return true;
            }
            if (bar.getVisibility() == View.VISIBLE) {
                bar.setVisibility(View.GONE);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LOW_PROFILE);
        }
    }

    @Override
    protected void onDestroy() {
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        super.onDestroy();
    }

    public void onError(String msg) {
        if (msg == null) {
            errText.setVisibility(View.GONE);
        } else {
            showError(msg);
        }
    }

    public void onPhoto(String assetId) {
        // nothing to do; hook for a future "show filename" overlay
    }

    private void showError(String msg) {
        errText.setText(msg);
        errText.setVisibility(View.VISIBLE);
    }
}
