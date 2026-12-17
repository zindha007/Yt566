package com.spendwise.expensetracker;

import android.Manifest;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.ActivityManager;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class MainActivity extends AppCompatActivity {
    private static volatile WeakReference<MainActivity> activeInstance = new WeakReference<>(null);

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private Uri cameraImageUri;
    private boolean pendingChooserAfterPermission = false;
    private volatile String pendingSharePayload = null;
    private volatile String pendingQuickAction = null;
    private volatile boolean pageLoaded = false;
    private volatile boolean isActivityResumed = false;
    private boolean webViewPaused = false;

    private int lastInsetTop = 0;
    private int lastInsetRight = 0;
    private int lastInsetBottom = 0;
    private int lastInsetLeft = 0;
    private boolean lastKbOpen = false;
    private String lastInsetSig = "";

    private volatile boolean userPowerCap60 = false;
    private volatile int lastThermalStatus = 0;
    private Boolean appliedCap60 = null;
    private Object thermalListener = null;

    private int renderCrashCount = 0;
    private long lastRenderCrashTs = 0L;

    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();

    public static void notifyPendingQuickEntries() {
        MainActivity act = activeInstance.get();
        if (act != null && !act.isFinishing() && !act.isDestroyed() && act.isActivityResumed) {
            act.deliverPendingQuickEntries();
        }
    }

    private final ActivityResultLauncher<Intent> fileChooserLauncher =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (filePathCallback == null) return;
            Uri[] results = null;
            try {
                if (result.getResultCode() == RESULT_OK) {
                    Intent data = result.getData();
                    if (data != null && data.getData() != null) {
                        results = new Uri[]{ data.getData() };
                    } else if (cameraImageUri != null) {
                        results = new Uri[]{ cameraImageUri };
                    }
                }
            } catch (Exception ignored) {}
            try {
                filePathCallback.onReceiveValue(results);
            } catch (Exception ignored) {}
            filePathCallback = null;
            cameraImageUri = null;
        });

    private final ActivityResultLauncher<String> cameraPermissionLauncher =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (pendingChooserAfterPermission) {
                pendingChooserAfterPermission = false;
                launchFileAndCameraChooser(Boolean.TRUE.equals(granted));
            }
        });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<>(this);
        setupEdgeToEdge();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.origin_open_enter, R.anim.origin_open_exit);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.origin_close_enter, R.anim.origin_close_exit);
        }

        // Let Android's native adaptive/LTPO refresh rate manage power until thermal/Lite caps to 60Hz
        applyRefreshRateCap(false);
        registerThermalListener();

        if (!initWebView()) {
            Toast.makeText(getApplicationContext(), "WebView is updating - please reopen SpendZwise", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                final OnBackPressedCallback self = this;
                if (webView != null && pageLoaded) {
                    try {
                        webView.evaluateJavascript(
                            "(function(){return Boolean(window.handleAndroidBack && window.handleAndroidBack());})()",
                            val -> {
                                if ("true".equals(val)) return;
                                if (isFinishing() || isDestroyed()) return;
                                if (webView != null && webView.canGoBack()) {
                                    webView.goBack();
                                } else {
                                    self.setEnabled(false);
                                    getOnBackPressedDispatcher().onBackPressed();
                                }
                            }
                        );
                    } catch (Exception e) {
                        self.setEnabled(false);
                        getOnBackPressedDispatcher().onBackPressed();
                    }
                } else if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        cleanupOldBillCache();
        handleIncomingIntent(getIntent());
    }

    @SuppressLint("SetJavaScriptEnabled")
    private boolean initWebView() {
        destroyWebViewSafely();
        pageLoaded = false;
        webViewPaused = false;
        lastInsetSig = "";
        try {
            webView = new WebView(this);
        } catch (Throwable t) {
            webView = null;
            return false;
        }
        setContentView(webView);
        attachSafeInsetsListener();

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setGeolocationEnabled(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);

        webView.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        webView.setBackgroundColor(Color.parseColor("#09090B"));
        webView.setLayerType(View.LAYER_TYPE_NONE, null);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Waive priority when backgrounded so Android can reclaim RAM & reduce battery drain
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true);
        }

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (view != webView || isFinishing() || isDestroyed()) return;
                pageLoaded = true;
                pushSafeInsetsToWeb(true);
                pushHardwareProfile();
                deliverPendingQuickEntries();
                deliverPendingShare();
                deliverPendingQuickAction();
            }

            @TargetApi(Build.VERSION_CODES.O)
            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (view != webView) return true;
                long now = System.currentTimeMillis();
                if (now - lastRenderCrashTs < 30_000L) {
                    renderCrashCount++;
                } else {
                    renderCrashCount = 1;
                }
                lastRenderCrashTs = now;
                destroyWebViewSafely();
                if (isFinishing() || isDestroyed()) return true;
                if (renderCrashCount <= 2) {
                    if (initWebView()) {
                        Toast.makeText(getApplicationContext(), "Refreshed SpendZwise to free memory", Toast.LENGTH_SHORT).show();
                    } else {
                        finish();
                    }
                } else {
                    Toast.makeText(getApplicationContext(), "Low memory - please reopen SpendZwise", Toast.LENGTH_LONG).show();
                    finish();
                }
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(
                WebView view,
                ValueCallback<Uri[]> callback,
                FileChooserParams fileChooserParams
            ) {
                clearFilePathCallback();
                filePathCallback = callback;

                boolean hasCamera = ContextCompat.checkSelfPermission(
                    MainActivity.this, Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED;

                if (!hasCamera) {
                    pendingChooserAfterPermission = true;
                    try {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
                    } catch (Exception e) {
                        pendingChooserAfterPermission = false;
                        launchFileAndCameraChooser(false);
                    }
                } else {
                    launchFileAndCameraChooser(true);
                }
                return true;
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
        return true;
    }

    private void destroyWebViewSafely() {
        WebView wv = webView;
        webView = null;
        pageLoaded = false;
        if (wv == null) return;
        try {
            wv.stopLoading();
            wv.removeJavascriptInterface("AndroidBridge");
            wv.setWebViewClient(new WebViewClient());
            wv.setWebChromeClient(null);
            ViewParent parent = wv.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(wv);
            }
            wv.clearHistory();
            wv.removeAllViews();
            wv.onPause();
            wv.destroy();
        } catch (Throwable ignored) {}
    }

    private void clearFilePathCallback() {
        if (filePathCallback != null) {
            try { filePathCallback.onReceiveValue(null); } catch (Exception ignored) {}
            filePathCallback = null;
        }
        cameraImageUri = null;
    }

    private void setupEdgeToEdge() {
        try {
            Window window = getWindow();
            if (window == null) return;
            window.setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
            WindowCompat.setDecorFitsSystemWindows(window, false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setStatusBarContrastEnforced(false);
                window.setNavigationBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                window.setAttributes(lp);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(lp);
            }
            applySystemBarAppearance(false);
        } catch (Exception ignored) {}
    }

    private void applySystemBarAppearance(boolean lightBackground) {
        try {
            Window window = getWindow();
            if (window == null) return;
            WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
            if (controller != null) {
                controller.setAppearanceLightStatusBars(lightBackground);
                controller.setAppearanceLightNavigationBars(lightBackground);
            }
        } catch (Exception ignored) {}
    }

    private void applyRefreshRateCap(boolean cap60) {
        if (appliedCap60 != null && appliedCap60 == cap60) return;
        try {
            Window window = getWindow();
            if (window == null) return;
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.preferredRefreshRate = cap60 ? 60f : 0f;
            window.setAttributes(lp);
            appliedCap60 = cap60;
        } catch (Exception ignored) {}
    }

    private void registerThermalListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            lastThermalStatus = pm.getCurrentThermalStatus();
            PowerManager.OnThermalStatusChangedListener listener = status -> {
                lastThermalStatus = status;
                boolean warm = status >= PowerManager.THERMAL_STATUS_MODERATE;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    applyRefreshRateCap(warm || userPowerCap60);
                    evalJsSafe("window.onNativeThermalStatus && window.onNativeThermalStatus(" + status + ");");
                });
            };
            pm.addThermalStatusListener(ContextCompat.getMainExecutor(this), listener);
            thermalListener = listener;
        } catch (Exception ignored) {}
    }

    private void unregisterThermalListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || thermalListener == null) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && thermalListener instanceof PowerManager.OnThermalStatusChangedListener) {
                pm.removeThermalStatusListener((PowerManager.OnThermalStatusChangedListener) thermalListener);
            }
        } catch (Exception ignored) {}
        thermalListener = null;
    }

    private void attachSafeInsetsListener() {
        if (webView == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(webView, (v, windowInsets) -> {
            try {
                Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());
                boolean kbOpen = windowInsets.isVisible(WindowInsetsCompat.Type.ime()) || ime.bottom > 0;
                int padBottom = kbOpen ? ime.bottom : 0;
                if (v.getPaddingBottom() != padBottom) {
                    v.setPadding(0, 0, 0, padBottom);
                }
                float density = getResources().getDisplayMetrics().density;
                if (density <= 0f) density = 1f;
                lastInsetTop = Math.max(0, Math.round(bars.top / density));
                lastInsetRight = Math.max(0, Math.round(bars.right / density));
                lastInsetBottom = kbOpen ? 0 : Math.max(0, Math.round(bars.bottom / density));
                lastInsetLeft = Math.max(0, Math.round(bars.left / density));
                lastKbOpen = kbOpen;
                pushSafeInsetsToWeb(false);
            } catch (Exception ignored) {}
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(webView);
    }

    private void evalJsSafe(final String js) {
        if (js == null || js.isEmpty()) return;
        runOnUiThread(() -> {
            if (webView != null && pageLoaded && !isFinishing() && !isDestroyed()) {
                try {
                    webView.evaluateJavascript(js, null);
                } catch (Exception ignored) {}
            }
        });
    }

    private void runBgSafe(final Runnable task) {
        if (task == null || bgExecutor.isShutdown() || isFinishing() || isDestroyed()) return;
        try {
            bgExecutor.execute(task);
        } catch (Exception ignored) {}
    }

    private void pushSafeInsetsToWeb(boolean force) {
        if (!pageLoaded || webView == null) return;
        String sig = lastInsetTop + ":" + lastInsetRight + ":" + lastInsetBottom + ":" + lastInsetLeft + ":" + lastKbOpen;
        if (!force && sig.equals(lastInsetSig)) return;
        lastInsetSig = sig;
        final String js = "window.setNativeSafeInsets && window.setNativeSafeInsets("
            + lastInsetTop + "," + lastInsetRight + "," + lastInsetBottom + ","
            + lastInsetLeft + "," + (lastKbOpen ? "true" : "false") + ");";
        evalJsSafe(js);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (webView != null) {
            ViewCompat.requestApplyInsets(webView);
            pushSafeInsetsToWeb(true);
            pushHardwareProfile();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityResumed = true;
        activeInstance = new WeakReference<>(this);
        if (webView != null) {
            try {
                webView.resumeTimers();
                if (webViewPaused) {
                    webView.onResume();
                }
            } catch (Exception ignored) {}
            webViewPaused = false;
        }
        if (pageLoaded) {
            pushHardwareProfile();
            deliverPendingQuickEntries();
        }
    }

    @Override
    protected void onPause() {
        isActivityResumed = false;
        if (webView != null && !webViewPaused) {
            try {
                webView.onPause();
                webView.pauseTimers();
            } catch (Exception ignored) {}
            webViewPaused = true;
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        isActivityResumed = false;
        MainActivity cur = activeInstance.get();
        if (cur == this) activeInstance = new WeakReference<>(null);
        unregisterThermalListener();
        clearFilePathCallback();
        if (webView != null && webViewPaused) {
            try { webView.resumeTimers(); } catch (Exception ignored) {}
        }
        destroyWebViewSafely();
        try { bgExecutor.shutdownNow(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND
            || level == TRIM_MEMORY_RUNNING_LOW
            || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            runOnUiThread(() -> {
                if (webView != null && !isFinishing() && !isDestroyed()) {
                    try { webView.clearCache(false); } catch (Exception ignored) {}
                }
            });
        }
        if (level == TRIM_MEMORY_RUNNING_LOW
            || level == TRIM_MEMORY_RUNNING_CRITICAL
            || level >= TRIM_MEMORY_MODERATE) {
            notifyWebLowMemory();
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        runOnUiThread(() -> {
            if (webView != null && !isFinishing() && !isDestroyed()) {
                try { webView.clearCache(false); } catch (Exception ignored) {}
            }
        });
        notifyWebLowMemory();
    }

    private void notifyWebLowMemory() {
        evalJsSafe("window.onNativeLowMemory && window.onNativeLowMemory();");
    }

    private float readMaxSupportedRefreshRateSafe() {
        try {
            Display d = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                d = getDisplay();
            }
            if (d == null) {
                d = getWindowManager().getDefaultDisplay();
            }
            if (d != null) {
                float maxHz = d.getRefreshRate();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Display.Mode[] modes = d.getSupportedModes();
                    if (modes != null) {
                        for (Display.Mode m : modes) {
                            if (m != null && m.getRefreshRate() > maxHz) {
                                maxHz = m.getRefreshRate();
                            }
                        }
                    }
                }
                if (maxHz > 0f) return maxHz;
            }
        } catch (Exception ignored) {}
        return 60f;
    }

    private void pushHardwareProfile() {
        if (!pageLoaded || webView == null) return;
        final float hz = readMaxSupportedRefreshRateSafe();
        runBgSafe(() -> {
            try {
                String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
                String mdl = Build.MODEL != null ? Build.MODEL.trim() : "Android";
                String fullModel = (!mfg.isEmpty() && !mdl.toLowerCase(Locale.ROOT).startsWith(mfg.toLowerCase(Locale.ROOT)))
                    ? (mfg + " " + mdl).trim() : mdl;

                double ramGb = 4.0;
                boolean isLowRam = false;
                try {
                    ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                    if (am != null) {
                        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                        am.getMemoryInfo(mi);
                        ramGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0);
                        isLowRam = am.isLowRamDevice();
                    }
                } catch (Exception ignored) {}

                int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
                boolean powerSaveMode = false;
                int thermalStatus = lastThermalStatus;
                try {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    if (pm != null) {
                        powerSaveMode = pm.isPowerSaveMode();
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            thermalStatus = pm.getCurrentThermalStatus();
                            lastThermalStatus = thermalStatus;
                        }
                    }
                } catch (Exception ignored) {}

                String soc = "";
                String socMfg = "";
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (Build.SOC_MODEL != null && !Build.UNKNOWN.equalsIgnoreCase(Build.SOC_MODEL)) {
                        soc = Build.SOC_MODEL.trim();
                    }
                    if (Build.SOC_MANUFACTURER != null && !Build.UNKNOWN.equalsIgnoreCase(Build.SOC_MANUFACTURER)) {
                        socMfg = Build.SOC_MANUFACTURER.trim();
                    }
                }
                String hardware = Build.HARDWARE != null ? Build.HARDWARE.trim() : "";
                String board = Build.BOARD != null ? Build.BOARD.trim() : "";

                int webviewMajor = 0;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        PackageInfo pkg = WebView.getCurrentWebViewPackage();
                        if (pkg != null && pkg.versionName != null) {
                            String[] parts = pkg.versionName.split("\\.");
                            if (parts.length > 0) {
                                String digits = parts[0].replaceAll("[^0-9]", "");
                                if (!digits.isEmpty()) webviewMajor = Integer.parseInt(digits);
                            }
                        }
                    } catch (Exception ignored) {}
                }

                boolean reducedMotion = false;
                try {
                    float scale = Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f);
                    reducedMotion = scale <= 0.0f;
                } catch (Exception ignored) {}

                JSONObject obj = new JSONObject();
                obj.put("model", fullModel);
                obj.put("ramGb", Math.round(ramGb * 10.0) / 10.0);
                obj.put("cpuCores", cores);
                obj.put("refreshHz", Math.round(hz));
                obj.put("sdkInt", Build.VERSION.SDK_INT);
                obj.put("soc", soc);
                obj.put("socManufacturer", socMfg);
                obj.put("hardware", hardware);
                obj.put("board", board);
                obj.put("isLowRam", isLowRam);
                obj.put("webviewMajor", webviewMajor);
                obj.put("reducedMotion", reducedMotion);
                obj.put("powerSaveMode", powerSaveMode);
                obj.put("thermalStatus", thermalStatus);

                final boolean shouldCap60 = powerSaveMode || isLowRam || thermalStatus >= 2;
                final String js = "window.onNativeHardwareProfile && window.onNativeHardwareProfile(" + JSONObject.quote(obj.toString()) + ");";
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    applyRefreshRateCap(shouldCap60 || userPowerCap60);
                    evalJsSafe(js);
                });
            } catch (Exception ignored) {}
        });
    }

    private void cleanupOldBillCache() {
        runBgSafe(() -> {
            try {
                File dir = getCacheDir();
                if (dir == null || !dir.isDirectory()) return;
                File[] files = dir.listFiles();
                if (files == null) return;
                long cutoff = System.currentTimeMillis() - 86_400_000L;
                for (File f : files) {
                    if (f != null && f.isFile()
                        && f.getName().startsWith("bill_")
                        && f.getName().endsWith(".jpg")
                        && f.lastModified() < cutoff) {
                        f.delete();
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    private void deliverPendingQuickEntries() {
        if (!pageLoaded || webView == null) return;
        runBgSafe(() -> {
            String json = QuickEntryStore.getPendingJson(MainActivity.this);
            if (json == null || json.isEmpty()) return;
            evalJsSafe("window.onNativePendingEntries && window.onNativePendingEntries(" + JSONObject.quote(json) + ");");
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @SuppressWarnings("deprecation")
    private Uri extractStreamUri(Intent intent) {
        if (intent == null) return null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            }
            return intent.getParcelableExtra(Intent.EXTRA_STREAM);
        } catch (Exception e) {
            return null;
        }
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String quickAction = intent.getStringExtra("quick_tile_action");
        if (quickAction != null && !quickAction.isEmpty()) {
            pendingQuickAction = quickAction;
            deliverPendingQuickAction();
            return;
        }
        String action = intent.getAction();
        String type = intent.getType();
        if (Intent.ACTION_SEND.equals(action) && type != null) {
            final String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            final String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            final Uri imgUri = type.startsWith("image/") ? extractStreamUri(intent) : null;
            runBgSafe(() -> {
                try {
                    JSONObject obj = new JSONObject();
                    StringBuilder combined = new StringBuilder();
                    if (subject != null && !subject.trim().isEmpty()) combined.append(subject.trim()).append(" ");
                    if (sharedText != null && !sharedText.trim().isEmpty()) combined.append(sharedText.trim());
                    obj.put("text", combined.toString().trim());

                    if (imgUri != null) {
                        String dataUrl = readImageUriAsBase64(imgUri);
                        if (dataUrl != null) obj.put("image", dataUrl);
                    }
                    pendingSharePayload = obj.toString();
                    if (pageLoaded) {
                        deliverPendingShare();
                    }
                } catch (Throwable ignored) {}
            });
        }
    }

    private void deliverPendingShare() {
        final String payload = pendingSharePayload;
        if (payload == null || webView == null || !pageLoaded) return;
        pendingSharePayload = null;
        evalJsSafe("window.onNativeShareReceived && window.onNativeShareReceived(" + JSONObject.quote(payload) + ");");
    }

    private String readImageUriAsBase64(Uri uri) {
        Bitmap orig = null;
        Bitmap scaled = null;
        try {
            final int maxDim = 900;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int inSample = 1;
            int halfW = bounds.outWidth / 2;
            int halfH = bounds.outHeight / 2;
            while ((halfW / inSample) >= maxDim && (halfH / inSample) >= maxDim) {
                inSample *= 2;
            }

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = inSample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                orig = BitmapFactory.decodeStream(is, null, opts);
            }
            if (orig == null) return null;

            int w = orig.getWidth();
            int h = orig.getHeight();
            scaled = orig;
            if (w > maxDim || h > maxDim) {
                float ratio = Math.min((float) maxDim / w, (float) maxDim / h);
                scaled = Bitmap.createScaledBitmap(
                    orig,
                    Math.max(1, Math.round(w * ratio)),
                    Math.max(1, Math.round(h * ratio)),
                    true
                );
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, baos);
            String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
            return "data:image/jpeg;base64," + b64;
        } catch (Throwable t) {
            return null;
        } finally {
            if (scaled != null && scaled != orig && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (orig != null && !orig.isRecycled()) {
                orig.recycle();
            }
        }
    }

    private void launchFileAndCameraChooser(boolean includeCamera) {
        Intent captureIntent = null;
        cameraImageUri = null;
        if (includeCamera) {
            Intent tempCapture = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            if (tempCapture.resolveActivity(getPackageManager()) != null) {
                try {
                    File photoFile = File.createTempFile("bill_", ".jpg", getCacheDir());
                    cameraImageUri = FileProvider.getUriForFile(
                        MainActivity.this,
                        getPackageName() + ".fileprovider",
                        photoFile
                    );
                    tempCapture.putExtra(MediaStore.EXTRA_OUTPUT, cameraImageUri);
                    tempCapture.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    captureIntent = tempCapture;
                } catch (Exception ignored) {
                    cameraImageUri = null;
                }
            }
        }

        Intent contentIntent = new Intent(Intent.ACTION_GET_CONTENT);
        contentIntent.addCategory(Intent.CATEGORY_OPENABLE);
        contentIntent.setType("*/*");
        String[] mimeTypes = {"image/*", "text/csv", "text/comma-separated-values", "application/json", "text/plain"};
        contentIntent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);

        Intent chooser = Intent.createChooser(contentIntent, "Select Bill Photo or File");
        if (captureIntent != null) {
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{ captureIntent });
        }
        try {
            fileChooserLauncher.launch(chooser);
        } catch (Exception e) {
            clearFilePathCallback();
            Toast.makeText(getApplicationContext(), "No app found to pick a file", Toast.LENGTH_SHORT).show();
        }
    }

    private void writeBytesToDownloads(String filename, String mimeType, byte[] data) {
        if (filename == null || filename.trim().isEmpty() || data == null) return;
        final String safeName = filename.replaceAll("[\\\\/:*?\"<>|]", "_");
        runBgSafe(() -> {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentResolver resolver = getContentResolver();
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri != null) {
                        try (OutputStream out = resolver.openOutputStream(uri)) {
                            if (out != null) out.write(data);
                        }
                    }
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dir != null) {
                        File file = new File(dir, safeName);
                        try (FileOutputStream fos = new FileOutputStream(file)) {
                            fos.write(data);
                        }
                    }
                }
                runOnUiThread(() -> Toast.makeText(getApplicationContext(), "Saved to Downloads/" + safeName, Toast.LENGTH_SHORT).show());
            } catch (Throwable e) {
                runOnUiThread(() -> Toast.makeText(getApplicationContext(), "Save failed: please check storage", Toast.LENGTH_SHORT).show());
            }
        });
    }

    private class AndroidBridge {

        @JavascriptInterface
        public void setSystemBarsLight(boolean light) {
            runOnUiThread(() -> applySystemBarAppearance(light));
        }

        @JavascriptInterface
        public void setPowerSaveRefreshCap(boolean cap60) {
            userPowerCap60 = cap60;
            runOnUiThread(() -> applyRefreshRateCap(cap60 || lastThermalStatus >= 2));
        }

        @JavascriptInterface
        public void syncQuickPrefs(String prefsJson) {
            QuickEntryStore.savePrefs(MainActivity.this, prefsJson);
        }

        @JavascriptInterface
        public void ackPendingEntries(String idsJson) {
            if (idsJson == null || idsJson.isEmpty()) return;
            try {
                QuickEntryStore.ackPendingIds(MainActivity.this, new JSONArray(idsJson));
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void requestAddQuickTile(String which) {
            final boolean isIncome = "income".equalsIgnoreCase(which);
            final String label = isIncome ? "Add Income" : "Add Expense";
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    try {
                        StatusBarManager sbm = getSystemService(StatusBarManager.class);
                        if (sbm != null) {
                            ComponentName cn = new ComponentName(
                                MainActivity.this,
                                isIncome ? QuickIncomeTileService.class : QuickExpenseTileService.class
                            );
                            Icon icon = Icon.createWithResource(
                                MainActivity.this,
                                isIncome ? R.drawable.ic_tile_income : R.drawable.ic_tile_expense
                            );
                            Consumer<Integer> cb = res -> {
                                if (res == null) return;
                                if (res == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
                                    Toast.makeText(getApplicationContext(), label + " tile added", Toast.LENGTH_SHORT).show();
                                } else if (res == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                                    Toast.makeText(getApplicationContext(), label + " tile is already in Quick Settings", Toast.LENGTH_SHORT).show();
                                }
                            };
                            sbm.requestAddTileService(cn, label, icon, ContextCompat.getMainExecutor(MainActivity.this), cb);
                            return;
                        }
                    } catch (Exception ignored) {}
                }
                Toast.makeText(
                    getApplicationContext(),
                    "Swipe down twice, tap Edit, and drag " + label + " to Quick Settings",
                    Toast.LENGTH_LONG
                ).show();
            });
        }

        @JavascriptInterface
        public boolean isBiometricAvailable() {
            try {
                BiometricManager bm = BiometricManager.from(MainActivity.this);
                int res = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.BIOMETRIC_WEAK);
                return res == BiometricManager.BIOMETRIC_SUCCESS;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void authenticateBiometric() {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                try {
                    BiometricManager bm = BiometricManager.from(MainActivity.this);
                    int canAuth = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.BIOMETRIC_WEAK);
                    if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
                        evalJsSafe("window.onNativeBiometricResult && window.onNativeBiometricResult(false, 'Fingerprint not enrolled on device')");
                        return;
                    }
                    Executor executor = ContextCompat.getMainExecutor(MainActivity.this);
                    final int[] failedCount = {0};
                    final BiometricPrompt[] promptRef = new BiometricPrompt[1];
                    BiometricPrompt biometricPrompt = new BiometricPrompt(MainActivity.this, executor, new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                            super.onAuthenticationSucceeded(result);
                            evalJsSafe("window.onNativeBiometricResult && window.onNativeBiometricResult(true, '', false)");
                        }

                        @Override
                        public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                            super.onAuthenticationError(errorCode, errString);
                            String safeMsg = (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON)
                                ? "Enter your 4-digit PIN"
                                : "Fingerprint failed - enter PIN";
                            evalJsSafe("window.onNativeBiometricResult && window.onNativeBiometricResult(false, '" + safeMsg + "', true)");
                        }

                        @Override
                        public void onAuthenticationFailed() {
                            super.onAuthenticationFailed();
                            failedCount[0]++;
                            if (failedCount[0] >= 2 && promptRef[0] != null) {
                                promptRef[0].cancelAuthentication();
                                evalJsSafe("window.onNativeBiometricResult && window.onNativeBiometricResult(false, 'Fingerprint not recognized - enter PIN', true)");
                            }
                        }
                    });
                    promptRef[0] = biometricPrompt;

                    BiometricPrompt.PromptInfo promptInfo = new BiometricPrompt.PromptInfo.Builder()
                        .setTitle("Unlock SpendZwise")
                        .setSubtitle("Use your fingerprint to unlock")
                        .setNegativeButtonText("Use PIN")
                        .build();

                    biometricPrompt.authenticate(promptInfo);
                } catch (Exception e) {
                    evalJsSafe("window.onNativeBiometricResult && window.onNativeBiometricResult(false, 'Use your 4-digit PIN', true)");
                }
            });
        }

        @JavascriptInterface
        public void saveJsonFile(String filename, String content) {
            if (content == null) return;
            writeBytesToDownloads(filename, "application/json", content.getBytes(StandardCharsets.UTF_8));
        }

        @JavascriptInterface
        public void saveTextFile(String filename, String content) {
            if (content == null) return;
            writeBytesToDownloads(filename, "text/csv", content.getBytes(StandardCharsets.UTF_8));
        }

        @JavascriptInterface
        public void saveBase64Image(String filename, String dataUrl) {
            if (dataUrl == null || dataUrl.isEmpty()) return;
            try {
                String base64Part = dataUrl.contains(",") ? dataUrl.substring(dataUrl.indexOf(",") + 1) : dataUrl;
                byte[] bytes = Base64.decode(base64Part, Base64.DEFAULT);
                writeBytesToDownloads(filename, "image/jpeg", bytes);
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(getApplicationContext(), "Invalid image data", Toast.LENGTH_SHORT).show());
            }
        }
    }

    @Override
    public void finish() {
        super.finish();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overridePendingTransition(R.anim.origin_close_enter, R.anim.origin_close_exit);
        }
    }

    private void deliverPendingQuickAction() {
        final String action = pendingQuickAction;
        if (!pageLoaded || action == null || webView == null) return;
        pendingQuickAction = null;
        evalJsSafe("window.handleQuickTileAction && window.handleQuickTileAction(" + JSONObject.quote(action) + ");");
    }
}
