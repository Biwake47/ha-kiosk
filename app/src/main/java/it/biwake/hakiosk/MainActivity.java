package it.biwake.hakiosk;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity implements MotionDetector.Listener {

    private static final int REQ_CAMERA = 1;
    private static final long TICK_MS = 1000;
    private static final long RETRY_MS = 10_000;
    /** Dopo ogni cambio di luminosità lo schermo stesso illumina la stanza: ignora la fotocamera per un po'. */
    private static final long MOTION_GRACE_MS = 3000;
    private static final int CORNER_TAPS = 5;
    private static final long CORNER_WINDOW_MS = 3000;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private Prefs prefs;
    private WebView web;
    private View sleepOverlay;
    private View indicator;
    private TextView levelText;
    private MotionDetector motion;

    private String loadedUrl;
    private long lastActivity;
    private boolean asleep;
    private boolean swallowGesture;
    private boolean cameraAsked;
    private boolean retryPending;
    private boolean resumed;

    private int cornerTapCount;
    private long cornerFirstTap;

    // ---------------------------------------------------------------- ciclo di vita

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        setupWebView(web);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        sleepOverlay = new View(this);
        sleepOverlay.setBackgroundColor(Color.BLACK);
        sleepOverlay.setVisibility(View.GONE);
        root.addView(sleepOverlay, new FrameLayout.LayoutParams(-1, -1));

        indicator = new View(this);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Color.rgb(76, 175, 80));
        indicator.setBackground(dot);
        indicator.setVisibility(View.GONE);
        int d = dp(14);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(d, d, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, dp(10), dp(10));
        root.addView(indicator, lp);

        levelText = new TextView(this);
        levelText.setTextColor(Color.WHITE);
        levelText.setTextSize(12);
        levelText.setBackgroundColor(Color.argb(160, 0, 0, 0));
        levelText.setPadding(dp(6), dp(2), dp(6), dp(2));
        levelText.setVisibility(View.GONE);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        tlp.setMargins(0, 0, dp(32), dp(8));
        root.addView(levelText, tlp);

        setContentView(root);

        motion = new MotionDetector(this, this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        hideSystemUi();

        String url = prefs.url();
        if (!url.equals(loadedUrl)) {
            loadedUrl = url;
            web.loadUrl(url);
        }
        web.onResume();

        motion.setSensitivity(prefs.sensitivity());
        levelText.setVisibility(prefs.showIndicator() && prefs.motionEnabled() ? View.VISIBLE : View.GONE);
        levelText.setText("movimento: in attesa della fotocamera");
        startMotionIfAllowed();

        wake();
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, TICK_MS);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(tick);
        motion.stop();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        motion.release();
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        // Il tasto Indietro naviga dentro HA, ma non chiude mai l'app.
        if (web.canGoBack()) web.goBack();
        markActivity();
    }

    // ---------------------------------------------------------------- WebView

    private void setupWebView(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(false);
        s.setSupportZoom(false);
        s.setUserAgentString(s.getUserAgentString() + " HAKiosk/1.0");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(w, true);

        w.setBackgroundColor(Color.BLACK);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false; // tutto resta dentro l'app
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) scheduleReload();
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // Il motore della pagina si è chiuso (memoria): ricrea tutto invece di far chiudere l'app.
                recreate();
                return true;
            }
        });
        w.setWebChromeClient(new WebChromeClient());
    }

    private void scheduleReload() {
        if (retryPending) return;
        retryPending = true;
        ui.postDelayed(() -> {
            retryPending = false;
            web.loadUrl(prefs.url());
        }, RETRY_MS);
    }

    // ---------------------------------------------------------------- schermo intero

    @SuppressWarnings("deprecation")
    private void hideSystemUi() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    // ---------------------------------------------------------------- sonno / risveglio

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            int timeout = prefs.timeoutSeconds();
            if (!asleep && timeout > 0 && SystemClock.elapsedRealtime() - lastActivity > timeout * 1000L) {
                sleep();
            }
            ui.postDelayed(this, TICK_MS);
        }
    };

    private void markActivity() {
        lastActivity = SystemClock.elapsedRealtime();
    }

    private void sleep() {
        asleep = true;
        sleepOverlay.setVisibility(View.VISIBLE);
        int pct = prefs.sleepBrightness();
        setBrightness(pct <= 0 ? 0f : pct / 100f);
        motion.ignoreFor(MOTION_GRACE_MS);
    }

    private void wake() {
        boolean wasAsleep = asleep;
        asleep = false;
        markActivity();
        sleepOverlay.setVisibility(View.GONE);
        int pct = prefs.brightness();
        setBrightness(pct <= 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : pct / 100f);
        if (wasAsleep) motion.ignoreFor(MOTION_GRACE_MS);
    }

    private void setBrightness(float value) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = value;
        getWindow().setAttributes(lp);
    }

    // ---------------------------------------------------------------- sensore di movimento

    private void startMotionIfAllowed() {
        if (!prefs.motionEnabled()) {
            motion.stop();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            motion.start();
        } else if (!cameraAsked) {
            cameraAsked = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_CAMERA) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (resumed) startMotionIfAllowed();
        } else {
            Toast.makeText(this, "Senza fotocamera lo schermo si risveglia solo al tocco", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onMotion() {
        ui.post(() -> {
            if (!resumed) return;
            if (prefs.showIndicator()) flashIndicator();
            if (asleep) wake(); else markActivity();
        });
    }

    @Override
    public void onLevel(float changed, float threshold) {
        ui.post(() -> {
            if (!resumed || levelText.getVisibility() != View.VISIBLE) return;
            levelText.setText(String.format(java.util.Locale.ITALY,
                    "cambia %.1f%% · soglia %.1f%%", changed * 100f, threshold * 100f));
        });
    }

    private void flashIndicator() {
        indicator.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideIndicator);
        ui.postDelayed(hideIndicator, 600);
    }

    private final Runnable hideIndicator = () -> indicator.setVisibility(View.GONE);

    // ---------------------------------------------------------------- tocchi

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            markActivity();
            if (asleep) {
                // Il primo tocco sveglia soltanto: non deve premere niente nella dashboard.
                swallowGesture = true;
                wake();
                return true;
            }
            swallowGesture = false;
            checkCornerTap(ev);
        }
        if (swallowGesture) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) swallowGesture = false;
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    /** 5 tocchi rapidi nell'angolo in basso a sinistra aprono le impostazioni. */
    private void checkCornerTap(MotionEvent ev) {
        int corner = dp(90);
        View root = getWindow().getDecorView();
        boolean inCorner = ev.getX() < corner && ev.getY() > root.getHeight() - corner;
        if (!inCorner) {
            cornerTapCount = 0;
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (cornerTapCount == 0 || now - cornerFirstTap > CORNER_WINDOW_MS) {
            cornerTapCount = 1;
            cornerFirstTap = now;
        } else if (++cornerTapCount >= CORNER_TAPS) {
            cornerTapCount = 0;
            openSettings();
        }
    }

    private void openSettings() {
        String pin = prefs.pin();
        if (pin.isEmpty()) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle("PIN impostazioni")
                .setView(input)
                .setPositiveButton("OK", (dlg, which) -> {
                    if (pin.equals(input.getText().toString())) {
                        startActivity(new Intent(this, SettingsActivity.class));
                    } else {
                        Toast.makeText(this, "PIN errato", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Annulla", null)
                .setOnDismissListener(d -> hideSystemUi())
                .show();
    }

    // ---------------------------------------------------------------- utilità

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Chiamato dalle impostazioni per forzare il ricaricamento della pagina. */
    static boolean reloadRequested;

    @Override
    protected void onPostResume() {
        super.onPostResume();
        if (reloadRequested) {
            reloadRequested = false;
            web.clearCache(false);
            web.loadUrl(prefs.url());
        }
    }
}
