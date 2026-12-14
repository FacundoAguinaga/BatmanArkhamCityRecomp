package com.arkhamrecomp.port;

import port.app.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.arkhamrecomp.port.launcher.Launch;

public final class GameActivity extends Activity implements SurfaceHolder.Callback {
    private boolean nativeLoaded;
    /* The backbuffer size handed to nativeStart: the host multiplies relative pointer deltas by it, so the
     * touch camera divides its resolution-independent counts by it (TouchPad.sendMouseCounts). */
    static int touchRenderWidth, touchRenderHeight;
    private static boolean crashHandlerInstalled;
    static native void nativeSurface(Surface surface);
    static native int nativeStart(String userdata, String renderer, boolean fixedSeed, int renderWidth, int renderHeight, int executionMode);
    static native int nativePostfx(boolean fsr1, boolean antialias);
    static native int nativePrecision(boolean medium);
    static native int nativeStatus();
    static native void nativePause(boolean paused);
    static native void nativeKey(int vk, boolean down);
    static native boolean nativePointer(float x, float y, boolean relative);
    static native boolean nativeUiBegin(long context);
    static native int nativeUiControl(long context);
    static native boolean nativeUiScroll(int steps, long context);
    static native void nativeButton(boolean down);
    static native void nativePower(int plugged, int present, int level, int scale, int status);
    static native boolean nativeTouch(float moveX, float moveY, float lookX, float lookY, int heldMask, long context);
    /** The game's rumble for the gamepad: left motor speed in the high 16 bits, right in the low, 0-65535. */
    static native int nativeRumble();
    static native boolean nativeTouchStick(float x, float y, long context);
    /** The physical gamepad's XINPUT_GAMEPAD (sticks up positive, triggers 0-255): the game's
     *  controller 0 during play. True while play shows it. */
    static native boolean nativeGamepad(boolean present, int buttons, int leftTrigger, int rightTrigger,
                                        int leftX, int leftY, int rightX, int rightY);
    /** Weapon bar swipe: 1 preview a slot, 2 switch to it, 3 cancel. */
    static native boolean nativeTouchWeapon(int phase, int slot, long context);
    /** Weapon bar slots (low word) and vehicle flags (high word) published by the game script. */
    static native long nativeTouchDetails();
    static native void nativeTouchReset();
    static native long nativeTouchContext();
    static native int nativeTouchVehicle();
    /** The player's situation from the game's objects (host ac_objects.c): bit 0 set while the player
     *  controls the character; -1 before the game can be read. */
    static native int nativeTouchPadState();
    /** The on-screen pad's XINPUT_GAMEPAD (TouchPad): merged into controller 0 while active. */
    static native boolean nativeTouchPad(boolean active, int buttons, int leftTrigger, int rightTrigger,
                                         int leftX, int leftY, int rightX, int rightY);
    /** The mouse wheel (WHEEL_DELTA 120 a notch, positive away from the user): menu swipes (TouchPad). */
    static native void nativeMouseWheel(int delta);
    static native boolean nativeTextDialogRequest(int command, String value, long context, long target);
    static native String[] nativeTextDialogState(long context);
    static native boolean nativeText(String text, long context);
    static native int nativeConfigure(int fps, int queryWaitUs, int precacheWaitUs, boolean benchmark);
    /** The newest intervals between presented frames in microseconds, oldest first; returns how many
     *  intervals were recorded so far (frames presented minus one). */
    static native long nativeFrameTimes(int[] intervalsUs);
    /** "GL_RENDERER\nGL_VERSION" of the OpenGL ES renderer once its context exists, else "\n". */
    static native String nativeGpuStrings();

    private final Handler handler = new Handler();
    private TextView status;
    private android.widget.ImageView splash;
    private GameControls controls;
    private TouchPad touchPad;
    /* Test switch touchControls=always: play as without a controller, so an attached one is not announced
       to the game before its first input. */
    private boolean touchOnly;
    private PortPreferences portPreferences;
    private final ExecutorService settingsIO = Executors.newSingleThreadExecutor();
    /* One save at a time waits in settingsIO: PortPreferences.save() writes every value held in
       memory, so a save already queued includes later changes and another one would repeat it. */
    private final java.util.concurrent.atomic.AtomicBoolean settingsSaveQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.ArrayList<Runnable> settingsSaveDone = new java.util.ArrayList<>();
    private boolean settingsRefreshPending;
    private int settingsTicks;
    private boolean surfaceReady, started;
    private String renderer;
    private int powerTicks;
    private int displayWidth, displayHeight;
    /* The launcher's record of this start (first frame, exit) and its update notice; null when the
       APK carries no launcher. */
    private Launch launch;
    private FrameLayout root;
    private FpsOverlay fpsOverlay;
    private TouchLayoutEditor layoutEditor;

    void showLayoutEditor(GameControls view) {
        closeLayoutEditor();
        layoutEditor=new TouchLayoutEditor(this,view,"RUS".equals(portPreferences.getString("language","INT")));
        int width=Math.min(root.getWidth(),Math.round(330*getResources().getDisplayMetrics().density));
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(width,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        root.addView(layoutEditor,params);
    }
    void refreshLayoutEditor() { if(layoutEditor!=null)layoutEditor.refresh(); }
    void closeLayoutEditor() { if(layoutEditor!=null){root.removeView(layoutEditor);layoutEditor=null;} }


    PortPreferences portSettings() { return portPreferences; }

    /** The activity's own messages in the launcher's language (English without the launcher). */
    private String say(String english, String russian, String german, String polish) {
        String language = launch != null ? launch.language() : java.util.Locale.getDefault().getLanguage();
        switch (language) {
        case "ru": case "uk": case "be": return russian;
        case "de": return german;
        case "pl": return polish;
        default: return english;
        }
    }

    /** The game data folder: the launcher's part, else the port's fixed folder. The native loader
     *  makes the PE images from its Binaries. */
    private File gameFolder() {
        File folder = launch != null ? launch.folder("game") : null;
        return folder != null ? folder : new File("/sdcard/ArkhamCity/game");
    }

    private android.os.ParcelFileDescriptor archive;

    /** The game part played straight from a stored ZIP (PORT_MOUNT_GAME): Java's reads of it go through
     *  the archive, like the native file layer's. */
    private void attachArchive() {
        String index = android.system.Os.getenv("PORT_MOUNT_GAME"), descriptor = android.system.Os.getenv("PORT_MOUNT_FD_GAME");
        if (index == null || index.isEmpty() || descriptor == null || descriptor.isEmpty()) return;
        try {
            archive = android.os.ParcelFileDescriptor.fromFd(Integer.parseInt(descriptor));
            GameFiles.mount(new File(index), new java.io.FileInputStream(archive.getFileDescriptor()).getChannel());
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("Arkham", "game archive: " + e);
        }
    }

    /** The port identity (a random virtual adapter MAC, never a physical one) used to live in the
     *  shared files directory; keep it when settings move to private storage. */
    private void adoptPortIdentity() {
        File internal = new File(getFilesDir(), "port-adapter-v1.bin");
        File external = getExternalFilesDir(null);
        if (internal.exists() || external == null) return;
        File legacy = new File(external, "port-adapter-v1.bin");
        if (!legacy.isFile()) return;
        try {
            java.nio.file.Files.copy(legacy.toPath(), internal.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException error) {
            android.util.Log.w("Arkham", "port identity: " + error);
        }
    }

    /** A start the game refuses before native code: shown here and on the launcher's card. */
    private void refuse(String message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
        if (launch != null) launch.failed(message);
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = in.read(buffer)) != -1;) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    void savePortSettings(Runnable complete) {
        if (complete != null) synchronized (settingsSaveDone) { settingsSaveDone.add(complete); }
        if (!settingsSaveQueued.compareAndSet(false, true)) return;
        settingsIO.execute(() -> {
            /* Cleared before saving: a change made while this save runs queues the next one. */
            settingsSaveQueued.set(false);
            Runnable[] done;
            synchronized (settingsSaveDone) {
                done = settingsSaveDone.toArray(new Runnable[0]);
                settingsSaveDone.clear();
            }
            try {
                portPreferences.save();
                if (done.length > 0) handler.post(() -> { if (!isFinishing()) for (Runnable run : done) run.run(); });
            } catch (IOException error) {
                handler.post(() -> Toast.makeText(this, say("Could not save the settings: ", "Не удалось сохранить настройки: ",
                    "Die Einstellungen konnten nicht gespeichert werden: ", "Nie udało się zapisać ustawień: ") + error.getMessage(),
                    Toast.LENGTH_LONG).show());
            }
        });
    }

    /** Writes a save still waiting in settingsIO now, so backgrounding or killing the app loses nothing.
     *  PortPreferences is synchronized: a save running on settingsIO finishes first, and a save with
     *  nothing left to write does nothing. The queued task still runs and calls its completions. */
    private void flushPortSettings() {
        if (portPreferences == null) return;
        try {
            portPreferences.save();
        } catch (IOException error) {
            android.util.Log.w("Arkham", "settings: " + error);
        }
    }

    void openPortSettings() {
        controls.release();
        if ((nativeTouchContext() & 3) == 2) {
            nativeKey(27, true);
            nativeKey(27, false);
        }
    }

    private void refreshPortSettings() {
        if (settingsRefreshPending) return;
        settingsRefreshPending = true;
        settingsIO.execute(() -> {
            try {
                boolean changed = portPreferences.reloadIfChanged();
                handler.post(() -> {
                    settingsRefreshPending = false;
                    if (!isFinishing() && controls != null && changed) {
                        controls.requestSettingsReload();
                        if(portPreferences.getBoolean("touchEditLayout",false)) {
                            portPreferences.put("touchEditLayout",false);
                            savePortSettings(controls::requestLayoutEditor);
                        }
                    }
                });
            } catch (IOException error) {
                handler.post(() -> { settingsRefreshPending = false; status.setText(say("Could not read the control settings: ",
                    "Не удалось прочитать настройки управления: ", "Die Steuerungseinstellungen konnten nicht gelesen werden: ",
                    "Nie udało się odczytać ustawień sterowania: ") + error.getMessage()); });
            }
        });
    }

    /** A phone starts with the largest interface size: the original menus and HUD are drawn for a
     *  monitor. Phone means a screen under 7 inches across, by the display's physical dpi (or, where
     *  a device reports no usable dpi, its smallest width under 600 dp). Only before the player chose. */
    private void phoneInterface() {
        /* Once: the game saved its 100% default before this build, which the player did not choose. */
        if (portPreferences.getBoolean("touchInterfaceDefault", false)) return;
        portPreferences.put("touchInterfaceDefault", "1");
        String current = portPreferences.getString("uiScale", null);
        if (current != null && Math.abs(portPreferences.getFloat("uiScale", 1) - 1) > .001f) { save(); return; }
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        boolean known = metrics.xdpi > 50 && metrics.ydpi > 50;
        double inches = known ? Math.hypot(metrics.widthPixels / metrics.xdpi, metrics.heightPixels / metrics.ydpi) : 0;
        boolean phone = known ? inches < 7.0 : getResources().getConfiguration().smallestScreenWidthDp < 600;
        android.util.Log.i("Arkham", String.format(java.util.Locale.ROOT, "screen %.1f in (%dx%d, dpi %.0fx%.0f): %s",
            inches, metrics.widthPixels, metrics.heightPixels, metrics.xdpi, metrics.ydpi, phone ? "phone, interface 150%" : "tablet"));
        if (phone) portPreferences.put("uiScale", "1.5");
        save();
    }

    private void save() {
        try {
            portPreferences.save();
        } catch (IOException error) {
            android.util.Log.w("Arkham", "settings: " + error);
        }
    }

    /** The frame cap: the launcher's "fps_limit" (a number, or "display" for the screen's highest rate),
     *  never above the screen's highest rate; without the launcher 60 (or the nearest screen rate). The host
     *  limits frames to it with every renderer (VOID_FPS_LIMIT, DXVK_FRAME_RATE). */
    private int fpsLimit() {
        int[] rates = displayRates();
        int highest = rates.length > 0 ? rates[rates.length - 1] : 60;
        String chosen = android.system.Os.getenv("PORT_OPTION_FPS_LIMIT");
        if ("display".equals(chosen)) return highest;
        if (chosen != null && chosen.matches("[0-9]{1,3}")) return Math.max(10, Math.min(Integer.parseInt(chosen), highest));
        return GameSettings.nearestRate(60, rates);
    }

    /** A launcher option (port.json) as Launch.attach() exported it: PORT_OPTION_<KEY>, empty when absent. */
    private static String launcherOption(String key) {
        String value = android.system.Os.getenv("PORT_OPTION_" + key.toUpperCase(java.util.Locale.ROOT));
        return value == null || value.isEmpty() ? null : value;
    }

    /** A launcher switch; "1" is on and "0" is off (port_env.h). The port's own preference is the fallback. */
    private static boolean launcherFlag(String key, boolean fallback) {
        String value = launcherOption(key);
        return value == null ? fallback : !("0".equals(value) || "false".equalsIgnoreCase(value));
    }

    /** "optimal" (the port's native replacements) or "exact" (the original recompiled code). */
    private int executionMode() {
        String mode = launcherOption("execution_mode");
        if (mode == null) return portPreferences.getInt("executionMode", 0) == 1 ? 1 : 0;
        return "exact".equalsIgnoreCase(mode) || "1".equals(mode) ? 1 : 0;
    }

    /** The screen rate to ask for: the lowest one at or above the cap, so a 30 or 40 fps cap keeps 60 Hz. */
    private int displayRateFor(int cap) {
        int[] rates = displayRates();
        for (int rate : rates) if (rate >= cap) return rate;
        return rates.length > 0 ? rates[rates.length - 1] : 60;
    }
    private int[] displayRates() {
        android.view.Display display = getWindowManager().getDefaultDisplay();
        android.view.Display.Mode current = display.getMode();
        java.util.ArrayList<Float> modes = new java.util.ArrayList<>();
        for (android.view.Display.Mode mode : display.getSupportedModes())
            if (mode.getPhysicalWidth() == current.getPhysicalWidth() && mode.getPhysicalHeight() == current.getPhysicalHeight())
                modes.add(mode.getRefreshRate());
        if (modes.isEmpty()) modes.add(display.getRefreshRate());
        float[] rates = new float[modes.size()];
        for (int i = 0; i < rates.length; i++) rates[i] = modes.get(i);
        return GameSettings.displayRates(rates);
    }
    private final Runnable progress = new Runnable() {
        @Override public void run() {
            if (!started) return;
            /* The ticks are 500 ms apart; settings changed outside this process (the game's own UI
               writes the ini) are read once a second. */
            if ((settingsTicks++ & 1) == 0) refreshPortSettings();
            if (powerTicks++ % 60 == 0) updatePowerSnapshot();
            int result = nativeStatus();
            if (result == Integer.MAX_VALUE) {
                status.setVisibility(View.GONE);
                if (splash != null) {
                    android.widget.ImageView shown = splash;
                    splash = null;
                    shown.animate().alpha(0f).setDuration(250).withEndAction(() -> root.removeView(shown)).start();
                }
                if (launch != null) launch.firstFrame(root);
            } else if (result != Integer.MIN_VALUE) {
                if (result != 0 && getIntent().getBooleanExtra("crash.watched", false)) {
                    /* The crash monitor (GameWatchActivity) shows the report; without it the message below stays. */
                    setResult(RESULT_FIRST_USER, new Intent().putExtra("crash.exitCode", result));
                    finish();
                    android.os.Process.killProcess(android.os.Process.myPid());
                    return;
                }
                /* A clean exit returns to the launcher; another code stays on screen. */
                if (launch != null) launch.exited(result);
                status.setText(String.format(java.util.Locale.ROOT, say("The game stopped: code %d. Log: userdata/arkham.log",
                    "Игра остановилась: код %d. Журнал: userdata/arkham.log", "Das Spiel wurde beendet: Code %d. Protokoll: userdata/arkham.log",
                    "Gra zatrzymała się: kod %d. Dziennik: userdata/arkham.log"), result));
                status.setVisibility(View.VISIBLE);
                return;
            }
            handler.postDelayed(this, 500);
        }
    };

    private void updatePowerSnapshot() {
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) { nativePower(-1, -1, -1, -1, 1); return; }
        nativePower(battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1),
            battery.hasExtra(BatteryManager.EXTRA_PRESENT) ?
                (battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) ? 1 : 0) : -1,
            battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN));
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN |
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive();
        else if (controls != null) { controls.windowFocusLost(); controls.releaseGamepad(true); }
    }

    /* A gamepad that goes away mid-press sends no further edges. */
    private final android.hardware.input.InputManager.InputDeviceListener gamepads =
        new android.hardware.input.InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int id) {
                if (touchPad != null) touchPad.deviceAdded(id);
                if (controls != null && !touchOnly) controls.announceGamepad();
            }
            @Override public void onInputDeviceChanged(int id) { }
            @Override public void onInputDeviceRemoved(int id) {
                if (touchPad != null) touchPad.deviceRemoved();
                if (controls != null) controls.releaseGamepad(GameControls.gamepadAttached());
            }
        };

    /** The launcher's "crash_monitor" option (port.json) as the player set it. Read from the launcher's
     *  choices file: the launcher runs in its own process, and Launch.attach() exports options to this
     *  process's environment only later in onCreate. */
    private boolean crashMonitorWanted() {
        java.util.Properties choices = new java.util.Properties();
        try (java.io.FileInputStream in = new java.io.FileInputStream(new File(getFilesDir(), "launcher/choices.properties"))) {
            choices.load(in);
        } catch (IOException | IllegalArgumentException unreadable) {
            return false;
        }
        String monitor = choices.getProperty("option.crash_monitor", "0");
        return "1".equals(monitor) || "true".equals(monitor);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        /* The launcher's crash monitor option: GameWatchActivity, in a second process that stays for the
           whole game, starts the game and shows the reason after a crash. Off, the game starts here. */
        if (!getIntent().getBooleanExtra("crash.watched", false) && crashMonitorWanted()) {
            Intent watch = new Intent(this, GameWatchActivity.class);
            if (getIntent().getExtras() != null) watch.putExtras(getIntent().getExtras());
            startActivity(watch);
            finish();
            return;
        }
        setResult(RESULT_OK);
        if (!crashHandlerInstalled) {
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    java.io.StringWriter text = new java.io.StringWriter();
                    error.printStackTrace(new java.io.PrintWriter(text));
                    CrashReport.write(new File(getExternalFilesDir(null), "userdata/arkham-crash.txt"),
                        "Java crash on " + thread.getName() + ":\n" + text);
                } catch (Throwable storageError) { android.util.Log.e("Arkham", "Java crash journal", storageError); }
                if (previous != null) previous.uncaughtException(thread, error);
            });
            crashHandlerInstalled = true;
        }
        System.loadLibrary("arkham");
        nativeLoaded = true;
        try {
            launch = Launch.attach(this);
        } catch (RuntimeException noLauncher) {
            android.util.Log.w("Arkham", "launcher: " + noLauncher);
        }
        attachArchive();
        adoptPortIdentity();
        try {
            PortCrypto.init(getFilesDir());
            SystemInfo.gpuStrings = GameActivity::nativeGpuStrings;
            portPreferences = new PortPreferences(getFilesDir(), getExternalFilesDir(null));
        }
        catch (IOException error) {
            if (launch != null) launch.failed(error.getMessage());
            new AlertDialog.Builder(this).setTitle(say("Game storage", "Хранилище игры", "Spielspeicher", "Pamięć gry")).setMessage(error.getMessage())
                .setPositiveButton(say("Close", "Закрыть", "Schließen", "Zamknij"), (dialog, which) -> {
                    if (launch != null) Launch.openLauncher(this, launch.distribution());
                    finish();
                }).setCancelable(false).show();
            return;
        }
        phoneInterface();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams windowOptions = getWindow().getAttributes();
        windowOptions.preferredRefreshRate = displayRateFor(fpsLimit());
        windowOptions.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(windowOptions);
        immersive();
        /* Target SDK 36+: the system's back is no longer a key or onBackPressed() on Android 16+. */
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        root = new FrameLayout(this);
        SurfaceView surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface);
        controls = new GameControls(this);
        controls.setSettingsAction(this::openPortSettings);
        touchOnly = "always".equals(getIntent().getStringExtra("touchControls"));
        if (!touchOnly) controls.announceGamepad();
        root.addView(controls);
        /* The on-screen pad (port.json: touch_controls, touch_controls_alpha) shows only without a controller in
           "auto"; for tests the intent extra "touchControls" set to "always" shows it with one too and wins over
           the option (am start ... --es touchControls always). */
        String touchOption = getIntent().getStringExtra("touchControls");
        if (touchOption == null) touchOption = android.system.Os.getenv("PORT_OPTION_TOUCH_CONTROLS");
        int touchAlpha = 100;
        try {
            String alphaOption = android.system.Os.getenv("PORT_OPTION_TOUCH_CONTROLS_ALPHA");
            if (alphaOption != null) touchAlpha = Integer.parseInt(alphaOption);
        } catch (NumberFormatException ignored) { }
        touchPad = new TouchPad(this, touchOption != null ? touchOption : "auto", touchAlpha);
        root.addView(touchPad, new FrameLayout.LayoutParams(-1, -1));
        controls.setPadUse(touchPad::padUsed);
        GameControls.logInputDevices();
        /* The PC game's splash (BmGame/Splash/PC/Splash.bmp, composed at build time by tools/launcher_art.py)
           from Play until the game's first frame, over the surface and the touch controls. */
        int splashImage = getResources().getIdentifier("game_splash", "drawable", getPackageName());
        if (splashImage != 0) {
            splash = new android.widget.ImageView(this);
            splash.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            splash.setImageResource(splashImage);
            splash.setBackgroundColor(0xFF000000);
            root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        }
        status = new TextView(this);
        status.setTextColor(0xFFFFFFFF);
        status.setBackgroundColor(0xC0000000);
        status.setTextSize(18);
        status.setPadding(24, 16, 24, 16);
        status.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams label = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(status, label);
        status.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                           Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            }
        });
        setContentView(root);
        String requested = getIntent().getStringExtra("renderer");
        if ("gles".equals(requested) || "dxvk".equals(requested) || "dxvk-turnip".equals(requested) || "dxvk-mali".equals(requested)) {
            renderer = requested;
        } else {
            String saved = portPreferences.getString("renderer", "dxvk-turnip");
            renderer = "dxvk".equals(saved) || "gles".equals(saved) || "dxvk-mali".equals(saved) ? saved : "dxvk-turnip";
            startIfReady();
        }
    }

    private void startIfReady() {
        if (started || !surfaceReady || renderer == null || displayWidth <= 0 || displayHeight <= 0 || displayWidth < displayHeight) return;
        File game = gameFolder();
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            refuse(String.format(say("The game needs access to its files. Tap to allow access to %s.",
                "Игре нужен доступ к её файлам. Нажмите, чтобы разрешить доступ к %s.",
                "Das Spiel braucht Zugriff auf seine Dateien. Tippen Sie, um den Zugriff auf %s zu erlauben.",
                "Gra potrzebuje dostępu do swoich plików. Dotknij, aby zezwolić na dostęp do %s."), game.getParent()));
            return;
        }
        if (Build.VERSION.SDK_INT == 29 && checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != 0) {
            requestPermissions(new String[]{"android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE"}, 1);
            return;
        }
        if (!GameFiles.isDirectory(game, "BmGame")) {
            refuse(String.format(say("Game data not found: %s.", "Не найдены данные игры: %s.",
                "Spieldaten nicht gefunden: %s.", "Nie znaleziono danych gry: %s."), game));
            return;
        }
        File external = getExternalFilesDir(null);
        if (external == null) {
            refuse(say("The app's storage is unavailable.", "Хранилище приложения недоступно.",
                "Der Speicher der App ist nicht verfügbar.", "Pamięć aplikacji jest niedostępna."));
            return;
        }
        File userdata = new File(external, "userdata");
        if (!userdata.isDirectory() && !userdata.mkdirs()) {
            refuse(say("Could not create the userdata folder.", "Не удалось создать папку userdata.",
                "Der Ordner userdata konnte nicht angelegt werden.", "Nie udało się utworzyć folderu userdata."));
            return;
        }
        int renderWidth, renderHeight;
        String resolution = android.system.Os.getenv("PORT_OPTION_RESOLUTION");
        try {
            if (portPreferences.getString("language", null) == null) {
                portPreferences.put("language", GameSettings.defaultLanguage(game, java.util.Locale.getDefault()));
                portPreferences.save();
                controls.requestSettingsReload();
            }
            if ("dxvk-turnip".equals(renderer)) {
                File debug = new File(userdata, "tu-debug.txt");
                if (!debug.exists() && !debug.createNewFile()) throw new IOException("Cannot create driver diagnostics file");
            }
            /* The mode the host advertises to the game: the launcher's resolution when it names one, else the
               display's aspect. The game only accepts sizes the host enumerates (d3d9_device.c), so passing the
               surface size here made 960x540 fall back to a listed mode. The Android surface still scales the
               rendered frame to the screen; this only changes the size the game and host render at. */
            int[] chosen = ArkhamConfig.resolution(resolution);
            if (chosen != null) {
                renderWidth = chosen[0];
                renderHeight = chosen[1];
            } else {
                renderHeight = displayHeight;
                renderWidth = GameSettings.renderWidth(displayWidth, displayHeight, renderHeight);
            }
            touchRenderWidth = renderWidth;
            touchRenderHeight = renderHeight;
            /* Arkham City keeps its own settings (userdata/Documents/WB Games/...). The launcher's resolution,
               graphics and language options go into them here; "game" (or a start without the launcher) leaves the
               values of the game's own menu. */
            String legacyEffects = android.system.Os.getenv("PORT_OPTION_GFX_EFFECTS");
            String motionBlur = android.system.Os.getenv("PORT_OPTION_GFX_MOTION_BLUR");
            String depthOfField = android.system.Os.getenv("PORT_OPTION_GFX_DEPTH_OF_FIELD");
            String bloomShafts = android.system.Os.getenv("PORT_OPTION_GFX_BLOOM_SHAFTS");
            String distortion = android.system.Os.getenv("PORT_OPTION_GFX_DISTORTION");
            int written = ArkhamConfig.apply(userdata, android.system.Os.getenv("PORT_OPTION_RESOLUTION"),
                android.system.Os.getenv("PORT_OPTION_GRAPHICS"), android.system.Os.getenv("PORT_OPTION_GAME_LANGUAGE"), fpsLimit(),
                android.system.Os.getenv("PORT_OPTION_PICTURE_SHAPE"), renderWidth, renderHeight,
                android.system.Os.getenv("PORT_OPTION_TEXTURE_POOL"),
                ArkhamConfig.graphicsOverrides(android.system.Os.getenv("PORT_OPTION_GFX_DETAIL"),
                    android.system.Os.getenv("PORT_OPTION_GFX_SHADOWS"),
                    android.system.Os.getenv("PORT_OPTION_GFX_SHADOW_RESOLUTION"),
                    android.system.Os.getenv("PORT_OPTION_GFX_DYNAMIC_LIGHTS"),
                    android.system.Os.getenv("PORT_OPTION_GFX_REFLECTIONS"),
                    android.system.Os.getenv("PORT_OPTION_GFX_AMBIENT_OCCLUSION"),
                    motionBlur != null ? motionBlur : legacyEffects,
                    depthOfField != null ? depthOfField : legacyEffects,
                    bloomShafts != null ? bloomShafts : legacyEffects,
                    distortion != null ? distortion : legacyEffects,
                    android.system.Os.getenv("PORT_OPTION_GFX_PARTICLES"),
                    android.system.Os.getenv("PORT_OPTION_GFX_DECALS"),
                    android.system.Os.getenv("PORT_OPTION_GFX_ANISOTROPY")));
            String camera = android.system.Os.getenv("PORT_OPTION_CAMERA_SENSITIVITY");
            try {
                if (camera != null && !camera.trim().isEmpty() && ArkhamConfig.cameraSpeed(userdata, Integer.parseInt(camera.trim()))) ++written;
            } catch (NumberFormatException ignored) { }
            String smoothing = android.system.Os.getenv("PORT_OPTION_TOUCH_MOUSE_SMOOTHING");
            if (smoothing != null && !smoothing.trim().isEmpty()
                && ArkhamConfig.mouseSmoothing(userdata, "1".equals(smoothing.trim()) || "true".equalsIgnoreCase(smoothing.trim()))) ++written;
            if (written > 0) android.util.Log.i("Arkham", "launcher options written to " + written + " settings file(s)");
        } catch (IOException | IllegalArgumentException error) {
            refuse(say("Could not prepare the game's settings: ", "Не удалось подготовить настройки игры: ",
                "Die Spieleinstellungen konnten nicht vorbereitet werden: ", "Nie udało się przygotować ustawień gry: ") + error.getMessage());
            return;
        }
        String upscaler = android.system.Os.getenv("PORT_OPTION_UPSCALER");
        boolean sgsr1, fsr1;
        if (upscaler != null && !upscaler.trim().isEmpty()) {
            String mode = upscaler.trim();
            sgsr1 = "sgsr1".equalsIgnoreCase(mode);
            fsr1 = "fsr1".equalsIgnoreCase(mode);
        } else {
            sgsr1 = launcherFlag("sgsr1", portPreferences.getBoolean("sgsr1", false));
            fsr1 = !sgsr1 && launcherFlag("fsr1", portPreferences.getBoolean("fsr1", false));
        }
        try {
            android.system.Os.setenv("VOID_SGSR1", sgsr1 ? "1" : "0", true);
        } catch (android.system.ErrnoException ignored) { }
        int error = nativePostfx(fsr1,
            launcherFlag("antialias", portPreferences.getBoolean("antialias", false)));
        /* The benchmark map instead of the frontend (am start ... --ez benchmark true):
         * the URL lives in native code (port_game.h); here only the switch. */
        if (getIntent().getBooleanExtra("benchmark", false)) {
            try {
                android.system.Os.setenv("PORT_BENCHMARK_URL", "auto", true);
            } catch (android.system.ErrnoException unset) {
                android.util.Log.w("Arkham", "benchmark switch: " + unset);
            }
        }
        /* Bulk recording for the offline GPU-native transcoder
         * (am start ... --ez textureRecord true): writes each uploaded DXT bulk
         * once to userdata/textures/requests. Capture run only. */
        if (getIntent().getBooleanExtra("textureRecord", false)) {
            try {
                android.system.Os.setenv("VOID_TEXTURE_RECORD", "1", true);
            } catch (android.system.ErrnoException unset) {
                android.util.Log.w("Arkham", "texture record: " + unset);
            }
        }
        /* The render thread's cores (port.json "render_cores"); the intent extra of the
         * same name wins for tests without the launcher. The host reads it when the
         * render thread settles on its cores, after the GL context exists. */
        String renderCores = getIntent().getStringExtra("rtCores");
        if (renderCores == null) renderCores = launcherOption("render_cores");
        if (renderCores != null && ("auto".equals(renderCores) || "big".equals(renderCores) ||
                "next".equals(renderCores) || "any".equals(renderCores))) {
            try {
                android.system.Os.setenv("VOID_RT_CORES", renderCores, true);
            } catch (android.system.ErrnoException unset) {
                android.util.Log.w("Arkham", "render cores: " + unset);
            }
        }
        /* The launcher's shader precision (port.json "shader_precision"); the intent extra of the
         * same name (am start ... --es shaderPrecision medium) wins for tests without the launcher. */
        String precision = getIntent().getStringExtra("shaderPrecision");
        if (precision == null) precision = launcherOption("shader_precision");
        if (error == 0) error = nativePrecision("medium".equalsIgnoreCase(precision));
        if (error == 0) error = nativeConfigure(fpsLimit(), getIntent().getIntExtra("queryWaitUs", 0),
            getIntent().getIntExtra("precacheWaitUs", 50), getIntent().getBooleanExtra("benchmark", false));
        if (error == 0) error = nativeStart(userdata.getAbsolutePath(), renderer, getIntent().getBooleanExtra("fixedSeed", false), renderWidth, renderHeight,
            executionMode());
        if (error != 0) {
            refuse(say("Could not start the game thread: ", "Не удалось запустить игровой поток: ",
                "Der Spiel-Thread konnte nicht gestartet werden: ", "Nie udało się uruchomić wątku gry: ") + error);
            return;
        }
        started = true;
        /* The launcher's FPS counter (1: DXVK's fps and frametimes items, 2: with the system lines), the
           same overlay with every renderer. DXVK's own HUD stays available through userdata/dxvk.conf. */
        String counter = android.system.Os.getenv("PORT_OPTION_FPS_COUNTER");
        if (counter == null) counter = "0";   /* started without the launcher: off */
        if ("1".equals(counter) || "2".equals(counter)) {
            SystemInfo system = "2".equals(counter) ? new SystemInfo(this, renderer, displayWidth, displayHeight, fpsLimit(),
                getDisplay() != null ? getDisplay().getRefreshRate() : 0) : null;
            fpsOverlay = new FpsOverlay(this, FpsCounter.hudScale(getResources().getDisplayMetrics().density),
                GameActivity::nativeFrameTimes, system);
            root.addView(fpsOverlay, 1, new FrameLayout.LayoutParams(-1, -1));
            fpsOverlay.start();
        }
        if (launch != null) launch.starting();
        touchPad.start();
        status.setClickable(false);
        /* The splash says the game is loading; the label stays for messages (errors, the game's exit code). */
        if (splash != null) status.setVisibility(View.GONE);
        else status.setText(say("Loading Batman: Arkham City — ", "Загрузка Batman: Arkham City — ", "Batman: Arkham City wird geladen — ",
            "Wczytywanie Batman: Arkham City — ") + ("dxvk-turnip".equals(renderer) ? "DXVK (Turnip)" : renderer.startsWith("dxvk") ? "DXVK (Vulkan)" : "OpenGL ES") + "…");
        handler.post(progress);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        nativeSurface(holder.getSurface());
        surfaceReady = true;
        startIfReady();
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        displayWidth = width;
        displayHeight = height;
        nativeSurface(holder.getSurface());
        startIfReady();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        controls.release();
        controls.releaseGamepad(true);
        nativeSurface(null);
    }
    @Override protected void onResume() {
        super.onResume();
        if (portPreferences != null) {
            ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(gamepads, handler);
            updatePowerSnapshot(); nativePause(false); startIfReady();
        }
        if (fpsOverlay != null) fpsOverlay.start();
        if (touchPad != null && started) touchPad.start();
    }
    @Override protected void onPause() {
        if (touchPad != null) touchPad.stop();
        if (portPreferences != null)
            ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(gamepads);
        if (controls != null) { controls.release(); controls.releaseGamepad(true); }
        if (fpsOverlay != null) fpsOverlay.stop();
        if (nativeLoaded) nativePause(true);
        flushPortSettings();
        super.onPause();
    }
    @Override protected void onStop() {
        flushPortSettings();
        super.onStop();
    }
    @Override protected void onDestroy() {
        handler.removeCallbacks(progress);
        if (fpsOverlay != null) fpsOverlay.stop();
        flushPortSettings();
        settingsIO.shutdown();
        super.onDestroy();
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 1 && results.length > 0 && results[0] == 0) startIfReady();
    }
    @Override public void onBackPressed() { back(); }

    /** Back before the game started (files or access missing) leads to the launcher; in the game it
     *  closes the touch layer's panel or is the game's Escape. */
    private void back() {
        if (!started) {
            if (launch != null) {
                Launch.openLauncher(this, launch.distribution());
                finish();
            } else {
                super.onBackPressed();
            }
            return;
        }
        if (controls != null && controls.handleBack()) return;
        nativeKey(27, true);
        nativeKey(27, false);
    }
    private long backDownTime = -1;
    private boolean backConsumed;
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (started && controls != null && controls.gamepadMotion(event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode(), vk = 0;
        if (started && controls != null && key != KeyEvent.KEYCODE_BACK && controls.gamepadKey(event)) return true;
        if (key == KeyEvent.KEYCODE_BACK) {
            if (!started) {
                if (event.getAction() == KeyEvent.ACTION_UP) back();
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (backDownTime != event.getDownTime()) {
                    backDownTime = event.getDownTime();
                    backConsumed = controls != null && controls.handleBack();
                }
                if (!backConsumed) nativeKey(27, true);
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (backDownTime == event.getDownTime()) {
                    if (!backConsumed) nativeKey(27, false);
                    backDownTime = -1;
                    backConsumed = false;
                }
                return true;
            }
        }
        if (key >= KeyEvent.KEYCODE_A && key <= KeyEvent.KEYCODE_Z) vk = 'A' + key - KeyEvent.KEYCODE_A;
        else if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) vk = '0' + key - KeyEvent.KEYCODE_0;
        else if (key >= KeyEvent.KEYCODE_F1 && key <= KeyEvent.KEYCODE_F12) vk = 0x70 + key - KeyEvent.KEYCODE_F1;
        else if (key == KeyEvent.KEYCODE_SPACE) vk = 32;
        else if (key == KeyEvent.KEYCODE_ENTER) vk = 13;
        else if (key == KeyEvent.KEYCODE_GRAVE) vk = 0xC0;
        else if (key == KeyEvent.KEYCODE_MINUS) vk = 0xBD;
        else if (key == KeyEvent.KEYCODE_PERIOD) vk = 0xBE;
        else if (key == KeyEvent.KEYCODE_DEL) vk = 8;
        else if (key == KeyEvent.KEYCODE_ESCAPE) vk = 27;
        else if (key == KeyEvent.KEYCODE_DPAD_UP) vk = 0x26;
        else if (key == KeyEvent.KEYCODE_DPAD_DOWN) vk = 0x28;
        else if (key == KeyEvent.KEYCODE_DPAD_LEFT) vk = 0x25;
        else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) vk = 0x27;
        else if (key == KeyEvent.KEYCODE_TAB) vk = 9;
        if (vk != 0 && (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP)) {
            nativeKey(vk, event.getAction() == KeyEvent.ACTION_DOWN);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}
