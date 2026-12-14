package com.arkhamrecomp.port;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;

/** An on-screen Xbox 360 pad for Arkham City: XInput controller 0 through GameActivity.nativeTouchPad.
 *  Shown unless a controller is in use (a real gamepad attached, or any controller pressed or moved since the
 *  last touch on the screen), everywhere except the game's menus (front end, pause:
 *  GameActivity.nativeTouchPadState, from the game's objects), where a finger moves the mouse cursor and its
 *  release clicks there instead. A button between LS and RS (a double chevron) hides the pad by hand (it no longer
 *  follows gameplay/cutscene state: that missed some scenes). Hidden, touches pass on to GameControls.
 *  The launcher's touch_controls option picks the mode: "auto" (the above), "visible" (shown with a controller
 *  too; tests pass "always" through GameActivity's "touchControls" intent extra) or "hidden" (never shown; the
 *  menus still take touches). touch_controls_alpha sets its opacity.
 *
 *  Left side: a floating move stick where the thumb lands. Right side: dragging turns the camera (the
 *  right stick, from the finger's speed; in a minigame that wants the stick held, a floating stick too); the face buttons, triggers, bumpers, d-pad, Start/Back and the
 *  stick clicks are buttons. A finger may slide between the face buttons (combat: strike, counter); one in a corner
 *  between two face buttons presses both where it lands, one in a d-pad corner its two directions. A double tap on RT
 *  (crouch, unless LT aims) keeps it held until the next tap.
 *  The launcher's touch_layout "compact" hides the D-pad, stick clicks and Back behind a + button. */
final class TouchPad extends View {
    static final int MODE_AUTO = 0, MODE_ALWAYS = 1, MODE_HIDDEN = 2;

    private static final int DPAD_UP = 0x1, DPAD_DOWN = 0x2, DPAD_LEFT = 0x4, DPAD_RIGHT = 0x8, START = 0x10, BACK = 0x20,
        LTHUMB = 0x40, RTHUMB = 0x80, LB = 0x100, RB = 0x200, A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;
    /** Pseudo masks for the triggers, which XInput reports as axes. */
    private static final int LT = 0x10000, RT = 0x20000;
    private static final int STATE_MENU = 32, STATE_PAUSED = 64, STATE_MINIGAME = 128;
    private static final int STATE_COMBAT = 256, STATE_CROUCH = 512, STATE_GLIDE = 1024, STATE_DETECTIVE = 2048;
    private static final int STATE_HAS_COMBAT = 4096, STATE_HAS_DETECTIVE = 8192;
    private static final int KIND_STICK = 1, KIND_LOOK = 2, KIND_BUTTON = 3, KIND_TOGGLE = 4;
    private static final int KIND_GADGET = 5, KIND_WHEEL = 6, KIND_AIM_PRIMARY = 7, KIND_AIM_SECONDARY = 8;
    private static final int LAYOUT_CONTEXTUAL = 0, LAYOUT_COMPACT = 1, LAYOUT_COMPLETE = 2;
    private static final int STICK_ANCHORED = 0, STICK_FOLLOW = 1, STICK_FIXED = 2;

    private static final class Button {
        final int mask; final String label; final int color; final boolean round, face;
        float x, y, w, h;   // centre and size in pixels
        Button(int mask, String label, int color, boolean round, boolean face) {
            this.mask = mask; this.label = label; this.color = color; this.round = round; this.face = face;
        }
        boolean hit(float px, float py, float slop) {
            if (round) { float dx = px - x, dy = py - y, r = w / 2 + slop; return dx * dx + dy * dy <= r * r; }
            return Math.abs(px - x) <= w / 2 + slop && Math.abs(py - y) <= h / 2 + slop;
        }
    }

    private final Button[] buttons = {
        new Button(A, "A", 0xFF5DBB3A, true, true), new Button(B, "B", 0xFFE0453A, true, true),
        new Button(X, "X", 0xFF3C82E0, true, true), new Button(Y, "Y", 0xFFF0C030, true, true),
        new Button(LT, "LT", 0xFFE6E6E6, false, false), new Button(RT, "RT", 0xFFE6E6E6, false, false),
        new Button(LB, "LB", 0xFFE6E6E6, false, false), new Button(RB, "RB", 0xFFE6E6E6, false, false),
        new Button(DPAD_UP, "▲", 0xFFE6E6E6, false, false), new Button(DPAD_DOWN, "▼", 0xFFE6E6E6, false, false),
        new Button(DPAD_LEFT, "◀", 0xFFE6E6E6, false, false), new Button(DPAD_RIGHT, "▶", 0xFFE6E6E6, false, false),
        new Button(BACK, "BACK", 0xFFE6E6E6, false, false), new Button(START, "START", 0xFFE6E6E6, false, false),
        new Button(LTHUMB, "LS", 0xFFE6E6E6, true, false), new Button(RTHUMB, "RS", 0xFFE6E6E6, true, false),
    };

    /** One finger: what it drives, where it started, the button under it and the XInput buttons it holds (two
     *  between a pair of face buttons or in a d-pad corner). plain: an RT press that may start a double tap. */
    private static final class Touch {
        int id = -1, kind, mask; Button button; boolean plain; float startX, startY, x, y, lastX, lastY;
    }
    private static final int FACE = A | B | X | Y, DPAD = DPAD_UP | DPAD_DOWN | DPAD_LEFT | DPAD_RIGHT;
    /** Face button pairs a finger presses together from the corner between them (B+Y, A+X...). */
    private static final int[][] FACE_PAIRS = {{A, B}, {A, X}, {Y, B}, {Y, X}};
    /** Crouch is RT held. A double tap keeps it held (the game has no crouch toggle) until RT is tapped again. */
    private static final long LATCH_TAP_MS = 300;
    private boolean rtLatched;
    private long rtUpTime;
    private float dpadX, dpadY, dpadStep, faceX, faceY, faceStep, faceSize;
    private final Touch[] touches = new Touch[10];

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final android.graphics.Path path = new android.graphics.Path();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int mode;
    /** Launcher "touch_layout": contextual (2-thumb phone), compact (D-pad/Back behind +) or complete. */
    private final int layoutMode;
    private final boolean contextual, compact;
    private final boolean aimFireOnRelease = aimFireOnRelease();
    private final float combatDimAlpha = combatDimAlpha();
    private final float buttonSpacing = buttonSpacing();
    private final boolean leftHanded = leftHanded();
    private final boolean hapticsEnabled = hapticsEnabled();
    private final int stickMode = stickMode();
    private final boolean directCamera = directCamera();
    private final float lookInertia = lookInertia();
    private float directVelX, directVelY;
    private long lastDirectNanos;
    private final boolean aimGyroEnabled = aimGyroEnabled();
    private final float gyroSensitivity = gyroSensitivity();
    private final TouchCamera touchCamera = new TouchCamera();
    private final TouchPadConfig padConfig = new TouchPadConfig();
    private final SharedPreferences layoutPrefs;
    private final SensorManager sensorManager;
    private final Sensor gyroSensor;
    private boolean gyroListening;
    private long lastGyroNanos;
    private boolean editingLayout;
    private int editSelected = TouchPadConfig.ITEM_FACE;
    private int editPointerId = -1;
    private float editLastX, editLastY;
    private boolean toggleLongPressed;
    private final PulseQueue pulseQueue = new PulseQueue();
    private final DiveSlide diveSlide = new DiveSlide();
    private final TouchContext touchContext;
    private final GadgetController gadgetController;
    private float safeLeft, safeTop, safeRight, safeBottom;
    private float gadgetX, gadgetY, gadgetR, wheelX, wheelY, wheelR;
    private float aimFireX, aimFireY, aimFireR, aimSecX, aimSecY, aimSecR;
    private float cancelX, cancelY, cancelR;
    private boolean extraShown;
    private float unit = 2.7f, stickRadius, stickHomeX, stickHomeY, stickSplit;
    private float moreX, moreY, moreR;
    private int moreId = -1;
    private boolean shown, menu;
    /** A minigame that wants the right stick held (the cryptographic sequencer): the camera finger is a stick. */
    private boolean minigame;
    /** A controller is in use, and its device. A real gamepad (GameControls.fullGamepad: A/B buttons and a
     *  stick, like a handheld's built-in pad) counts from the start and when it is connected. Some phones have
     *  built-in devices that only report a joystick or gamepad source: those count once they are used. A touch
     *  on the screen in play brings the pad back either way. */
    private int padDevice = GameControls.fullGamepadId();
    private boolean padInUse = padDevice >= 0;
    /** Hidden by hand with the hide/show button (only the button stays); for this run of the game. */
    private boolean userHidden;
    private float toggleX, toggleY, toggleW, toggleH;
    private int toggleId = -1;
    /* A menu touch. A tap moves the cursor and its release clicks there; a sideways drag holds the mouse
       button from where it started (a slider's knob); an up/down swipe turns the mouse wheel (lists). */
    private static final int MENU_PENDING = 0, MENU_DRAG = 1, MENU_SCROLL = 2;
    private int menuId = -1, menuKind;
    private boolean menuPressed;
    private float menuStartX, menuStartY, menuX, menuY, menuScroll;
    private final Runnable menuPress = () -> GameActivity.nativeButton(true);
    private final Runnable menuRelease = () -> GameActivity.nativeButton(false);
    /** A drag's press: the cursor has rested on the start point for a few frames, then follows the finger. */
    private final Runnable menuDragPress = () -> {
        GameActivity.nativeButton(true);
        menuPressed = true;
        menuPointer(menuX, menuY);
    };
    // Move stick: its centre while held and the deflection, -1..1, up positive.
    private float stickX, stickY, moveX, moveY;
    /** Pointer id that owns the move stick (-1: none). A second finger on the stick side looks instead
     *  of stealing the anchor, so walking and looking stay independent (the fallback layer does the same). */
    private int stickId = -1;
    // Camera: finger travel since the last frame and the smoothed right stick.
    private float lookDX, lookDY, lookX, lookY;
    /* The launcher's touch_look_sensitivity (PORT_OPTION_TOUCH_LOOK_SENSITIVITY, percent, 25-400; 175 when unset).
     * Direct camera only: it scales the counts a finger swipe produces (sendDirectLook). */
    private final float lookSensitivity = lookSensitivity();
    /** Y speed relative to X (PORT_OPTION_TOUCH_LOOK_VERTICAL, percent, 25-200; 100 when unset). */
    private final float lookVertical = lookVertical();
    /** PORT_OPTION_TOUCH_LOOK_INVERT_Y: drag up to look down. The sequencer's stick keeps its own axes. */
    private final boolean lookInvertY = lookInvertY();
    /** PORT_OPTION_TOUCH_SCALE (75-125%) and PORT_OPTION_TOUCH_OPACITY (30-100%). */
    private final float controlScale = controlScale();
    private final float controlOpacity = controlOpacity();
    private boolean frameQueued;
    private int sentButtons = -1, sentLX, sentLY, sentRX, sentRY;
    private boolean sentActive;

    private final Runnable poll = new Runnable() {
        @Override public void run() { pollState(); handler.postDelayed(this, 100); }
    };
    private final Runnable pulseTick = new Runnable() {
        @Override public void run() { send(); schedulePulseTick(); }
    };
    private final Runnable gadgetHoldTick = new Runnable() {
        @Override public void run() {
            if (gadgetController.onGadgetTick(SystemClock.uptimeMillis())) {
                touchContext.setAiming(true);
                updateAimGyro(true);
                send();
                invalidate();
            }
        }
    };
    private final Runnable toggleHoldTick = new Runnable() {
        @Override public void run() {
            if (contextual && !userHidden && toggleId >= 0) {
                toggleLongPressed = true;
                editingLayout = !editingLayout;
                editPointerId = -1;
                releaseAll();
                send();
                haptic(HapticFeedbackConstants.LONG_PRESS);
                invalidate();
            }
        }
    };
    private final Runnable combatEndTick = new Runnable() {
        @Override public void run() { invalidate(); }
    };
    private final SensorEventListener gyroListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent event) {
            if (!gyroListening || !gadgetController.isAiming()) return;
            long ts = event.timestamp;
            if (lastGyroNanos == 0L) { lastGyroNanos = ts; return; }
            float dt = (ts - lastGyroNanos) * 1e-9f;
            lastGyroNanos = ts;
            if (dt <= 0f || dt > 0.1f) return;
            Display d = getDisplay();
            int rot = d != null ? d.getRotation() : Surface.ROTATION_90;
            float sign = (rot == Surface.ROTATION_270) ? -1f : 1f;
            // In landscape: device X = yaw (turn left/right), device Y = pitch (look up/down).
            float gain = 115f * unit * gyroSensitivity * dt;
            float gdx = -event.values[0] * sign * gain, gdy = -event.values[1] * sign * gain;
            if (directCamera) sendDirectLook(gdx, gdy);
            else { lookDX += gdx; lookDY += gdy; queueFrame(); }
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };
    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long time) { frameQueued = false; stepLook(time); }
    };

    TouchPad(Context context, String option, int alphaPercent) {
        super(context);
        mode = "always".equals(option) || "visible".equals(option) ? MODE_ALWAYS
            : "hidden".equals(option) ? MODE_HIDDEN : MODE_AUTO;
        layoutMode = layoutMode();
        contextual = layoutMode == LAYOUT_CONTEXTUAL;
        compact = layoutMode == LAYOUT_COMPACT;
        layoutPrefs = context.getSharedPreferences("arkham_touch_layout", Context.MODE_PRIVATE);
        padConfig.decode(layoutPrefs.getString(layoutPrefKey(), null));
        sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        gyroSensor = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) : null;
        touchContext = new TouchContext(combatDimAlpha);
        gadgetController = new GadgetController(new GadgetController.Sink() {
            @Override public void pulse(int mask, long nowMs, long durationMs) {
                pulseQueue.pulse(mask, nowMs, durationMs);
                schedulePulseTick();
            }
            @Override public void doubleTap(int mask, long nowMs, long holdMs, long gapMs) {
                pulseQueue.doubleTap(mask, nowMs, holdMs, gapMs);
                schedulePulseTick();
            }
            @Override public void fireAndRelease(int aimMask, int fireMask, long nowMs, long fireMs) {
                pulseQueue.fireAndRelease(aimMask, fireMask, nowMs, fireMs);
                schedulePulseTick();
            }
            @Override public void onAimLook(float dx, float dy) {
                lookBy(dx, dy);
            }
            @Override public void onHaptic(int kind) {
                if (kind == GadgetController.HAPTIC_AIM) haptic(HapticFeedbackConstants.LONG_PRESS);
                else if (kind == GadgetController.HAPTIC_SECTOR) haptic(HapticFeedbackConstants.CLOCK_TICK);
                else haptic(HapticFeedbackConstants.VIRTUAL_KEY);
            }
        }, aimFireOnRelease);
        setAlpha(Math.max(10, Math.min(100, alphaPercent)) / 100f);
        for (int i = 0; i < touches.length; ++i) touches[i] = new Touch();
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        setHapticFeedbackEnabled(true);
    }

    private String layoutPrefKey() {
        return leftHanded ? "contextual_v1_lh" : "contextual_v1";
    }

    private void saveLayoutConfig() {
        layoutPrefs.edit().putString(layoutPrefKey(), padConfig.encode()).apply();
    }

    private void updateAimGyro(boolean active) {
        boolean want = active && aimGyroEnabled && gyroSensor != null && sensorManager != null;
        if (want == gyroListening) return;
        gyroListening = want;
        lastGyroNanos = 0L;
        if (want) sensorManager.registerListener(gyroListener, gyroSensor, SensorManager.SENSOR_DELAY_GAME);
        else if (sensorManager != null) sensorManager.unregisterListener(gyroListener);
    }

    private void haptic(int constant) {
        if (hapticsEnabled) performHapticFeedback(constant);
    }

    private void schedulePulseTick() {
        handler.removeCallbacks(pulseTick);
        long now = SystemClock.uptimeMillis();
        long next = pulseQueue.nextChangeMs(now);
        if (next >= 0) handler.postDelayed(pulseTick, Math.max(1L, next - now));
    }

    private void scheduleCombatEndTick(long now) {
        handler.removeCallbacks(combatEndTick);
        long end = touchContext.combatEndMs(now);
        if (end >= 0) handler.postDelayed(combatEndTick, Math.max(1L, end - now));
    }

    void start() { handler.removeCallbacks(poll); handler.post(poll); }
    void stop() {
        handler.removeCallbacks(poll);
        handler.removeCallbacks(pulseTick);
        handler.removeCallbacks(gadgetHoldTick);
        handler.removeCallbacks(toggleHoldTick);
        handler.removeCallbacks(combatEndTick);
        updateAimGyro(false);
        editingLayout = false;
        show(false); menu = false; menuCancel();
    }
    /** A controller was used (GameControls.PadUse): the pad hides at once. */
    void padUsed(int deviceId) {
        padDevice = deviceId;
        if (!padInUse) { padInUse = true; pollState(); }
    }
    /** A real gamepad was connected: the pad hides at once. */
    void deviceAdded(int deviceId) {
        if (GameControls.fullGamepad(android.view.InputDevice.getDevice(deviceId))) padUsed(deviceId);
    }
    /** A device went away: if it was the controller in use, another real gamepad takes over, or the pad comes back. */
    void deviceRemoved() {
        if (!padInUse || android.view.InputDevice.getDevice(padDevice) != null) return;
        padDevice = GameControls.fullGamepadId();
        padInUse = padDevice >= 0;
        pollState();
    }

    private void pollState() {
        int state = GameActivity.nativeTouchPadState();
        boolean inMenu = state > 0 && (state & (STATE_MENU | STATE_PAUSED)) != 0;
        if (inMenu != menu) { menu = inMenu; if (!menu) menuCancel(); }
        boolean inMinigame = state > 0 && (state & STATE_MINIGAME) != 0;
        if (inMinigame != minigame) {
            minigame = inMinigame;
            /* A camera finger already down carries on in the new mode from where it is. */
            for (Touch t : touches) if (t.id >= 0 && t.kind == KIND_LOOK) { t.startX = t.x; t.startY = t.y; }
            lookDX = lookDY = lookX = lookY = 0;
            touchCamera.reset();
            send();
            invalidate();
        }
        if (contextual && state > 0) {
            boolean changed = false;
            boolean nextCrouch = (state & STATE_CROUCH) != 0;
            boolean nextGlide = (state & STATE_GLIDE) != 0;
            if (nextCrouch != touchContext.isCrouched()) { touchContext.setNativeCrouch(nextCrouch); changed = true; }
            if (nextGlide != touchContext.isGliding()) { touchContext.setNativeGlide(nextGlide); changed = true; }
            if ((state & STATE_HAS_COMBAT) != 0) {
                boolean inCombat = (state & STATE_COMBAT) != 0;
                if (inCombat != touchContext.isInCombat(SystemClock.uptimeMillis())) changed = true;
                touchContext.setNativeCombat(inCombat);
            }
            if ((state & STATE_HAS_DETECTIVE) != 0) {
                boolean det = (state & STATE_DETECTIVE) != 0;
                if (det != touchContext.isDetectiveActive()) changed = true;
                touchContext.setNativeDetective(det);
            }
            if (changed) invalidate();
        }
        /* No pad in the menus (touch clicks their items there) nor while a controller is in use. */
        show(mode != MODE_HIDDEN && (mode == MODE_ALWAYS || !padInUse) && !inMenu);
    }

    private void show(boolean visible) {
        if (visible == shown) return;
        shown = visible;
        if (!visible) extraShown = false;   // the + bank starts collapsed each time the pad comes back
        releaseAll();
        invalidate();
        send();
    }

    private void releaseAll() {
        for (Touch t : touches) { t.id = -1; t.button = null; t.mask = 0; }
        rtLatched = false;
        moveX = moveY = lookDX = lookDY = lookX = lookY = 0;
        stickId = -1;
        directVelX = directVelY = 0; lastDirectNanos = 0;
        touchCamera.reset();
        moreId = -1;
        pulseQueue.clear();
        gadgetController.reset();
        diveSlide.stop();
        touchContext.setAiming(false);
        updateAimGyro(false);
        handler.removeCallbacks(pulseTick);
        handler.removeCallbacks(gadgetHoldTick);
        invalidate();
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 28 && insets != null) {
            DisplayCutout cutout = insets.getDisplayCutout();
            float l = cutout != null ? cutout.getSafeInsetLeft() : 0;
            float t = cutout != null ? cutout.getSafeInsetTop() : 0;
            float r = cutout != null ? cutout.getSafeInsetRight() : 0;
            float b = cutout != null ? cutout.getSafeInsetBottom() : 0;
            if (l != safeLeft || t != safeTop || r != safeRight || b != safeBottom) {
                safeLeft = l; safeTop = t; safeRight = r; safeBottom = b;
                if (getWidth() > 0 && getHeight() > 0) layoutControls(getWidth(), getHeight());
            }
        }
        return super.onApplyWindowInsets(insets);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        layoutControls(w, h);
    }

    private void layoutControls(int w, int h) {
        unit = Math.min(w, h) / 400f * controlScale;
        float u = unit;
        if (contextual) {
            layoutContextual(w, h, u);
            return;
        }
        stickRadius = 52 * u; stickHomeX = 115 * u; stickHomeY = h - 110 * u; stickSplit = w * 0.42f;
        float fx = w - 100 * u, fy = h - 110 * u, gap = 52 * u * buttonSpacing, face = 50 * u;
        place(A, fx, fy + gap, face, face); place(B, fx + gap, fy, face, face);
        place(X, fx - gap, fy, face, face); place(Y, fx, fy - gap, face, face);
        faceX = fx; faceY = fy; faceStep = gap; faceSize = face;
        place(RT, w - 60 * u, 50 * u, 80 * u, 44 * u); place(RB, w - 155 * u, 44 * u, 80 * u, 32 * u);
        place(LT, 60 * u, 50 * u, 80 * u, 44 * u); place(LB, 155 * u, 44 * u, 80 * u, 32 * u);
        float dx = 80 * u, dy = 165 * u, d = 34 * u;
        place(DPAD_UP, dx, dy - d, d, d); place(DPAD_DOWN, dx, dy + d, d, d);
        place(DPAD_LEFT, dx - d, dy, d, d); place(DPAD_RIGHT, dx + d, dy, d, d);
        dpadX = dx; dpadY = dy; dpadStep = d;
        place(BACK, w / 2f - 50 * u, 24 * u, 70 * u, 26 * u); place(START, w / 2f + 50 * u, 24 * u, 70 * u, 26 * u);
        place(LTHUMB, 235 * u, h - 40 * u, 36 * u, 36 * u); place(RTHUMB, w - 230 * u, h - 40 * u, 36 * u, 36 * u);
        // Compact mode's + sits in the D-pad's empty middle and reveals the buttons it hides.
        moreX = dx; moreY = dy; moreR = 15 * u;
        // Between LS and RS, on the bottom edge: below the game's subtitles.
        toggleX = w / 2f; toggleY = h - 13 * u; toggleW = 40 * u; toggleH = 18 * u;
    }

    /** Phone-first two-thumb layout, respecting safe-area insets, left-handed mirroring and saved layout edits. */
    private void layoutContextual(int w, int h, float u) {
        float left = safeLeft, right = w - safeRight, top = safeTop, bottom = h - safeBottom;
        float dir = leftHanded ? -1f : 1f;
        float stickSc = padConfig.scale(TouchPadConfig.ITEM_STICK);
        stickRadius = 54 * u * stickSc;
        stickHomeX = (leftHanded ? right - 110 * u : left + 110 * u) + padConfig.dx(TouchPadConfig.ITEM_STICK) * w;
        stickHomeY = (bottom - 108 * u) + padConfig.dy(TouchPadConfig.ITEM_STICK) * h;
        stickSplit = leftHanded ? w * 0.58f : w * 0.42f;
        // Combat diamond anchored in the thumb arc.
        float faceSc = padConfig.scale(TouchPadConfig.ITEM_FACE);
        float fx = (leftHanded ? left + 104 * u : right - 104 * u) + padConfig.dx(TouchPadConfig.ITEM_FACE) * w;
        float fy = (bottom - 112 * u) + padConfig.dy(TouchPadConfig.ITEM_FACE) * h;
        float gap = 54 * u * buttonSpacing * faceSc, face = 52 * u * faceSc;
        place(A, fx, fy + gap, face, face);
        place(B, fx + dir * gap, fy, face, face);
        place(X, fx - dir * gap, fy, face, face);
        place(Y, fx, fy - gap, face, face);
        faceX = fx; faceY = fy; faceStep = gap; faceSize = face;
        // Dive Bomb slide target sits inward from A.
        diveSlide.setTarget(fx - dir * (gap * 0.96f), fy + gap * 0.90f, 24 * u * faceSc);
        // Gadget button + 8-sector wheel button reachable by the same thumb.
        gadgetX = (leftHanded ? left + 216 * u : right - 216 * u) + padConfig.dx(TouchPadConfig.ITEM_GADGET) * w;
        gadgetY = (bottom - 102 * u) + padConfig.dy(TouchPadConfig.ITEM_GADGET) * h;
        gadgetR = 28 * u * padConfig.scale(TouchPadConfig.ITEM_GADGET);
        wheelX = (leftHanded ? left + 272 * u : right - 272 * u) + padConfig.dx(TouchPadConfig.ITEM_WHEEL) * w;
        wheelY = (bottom - 66 * u) + padConfig.dy(TouchPadConfig.ITEM_WHEEL) * h;
        wheelR = 21 * u * padConfig.scale(TouchPadConfig.ITEM_WHEEL);
        cancelX = gadgetX;
        cancelY = gadgetY - 86 * u;
        cancelR = 24 * u;
        gadgetController.setThresholds(26 * u, 18 * u);
        gadgetController.setCancelZone(cancelX, cancelY, cancelR);
        // Aim fire buttons on the stick side while aiming.
        aimFireX = (leftHanded ? right - 92 * u : left + 92 * u) + padConfig.dx(TouchPadConfig.ITEM_AIM_FIRE) * w;
        aimFireY = (bottom - 138 * u) + padConfig.dy(TouchPadConfig.ITEM_AIM_FIRE) * h;
        aimFireR = 31 * u * padConfig.scale(TouchPadConfig.ITEM_AIM_FIRE);
        aimSecX = (leftHanded ? right - 166 * u : left + 166 * u) + padConfig.dx(TouchPadConfig.ITEM_AIM_SEC) * w;
        aimSecY = (bottom - 166 * u) + padConfig.dy(TouchPadConfig.ITEM_AIM_SEC) * h;
        aimSecR = 24 * u * padConfig.scale(TouchPadConfig.ITEM_AIM_SEC);
        // Peripheral right-edge controls: Crouch (RT), Grapnel (RB), Detective (LB), Zoom (RS).
        float rtS = 42 * u * padConfig.scale(TouchPadConfig.ITEM_RT);
        place(RT, (leftHanded ? left + 206 * u : right - 206 * u) + padConfig.dx(TouchPadConfig.ITEM_RT) * w,
            (bottom - 168 * u) + padConfig.dy(TouchPadConfig.ITEM_RT) * h, rtS, rtS);
        float rbS = 44 * u * padConfig.scale(TouchPadConfig.ITEM_RB);
        place(RB, (leftHanded ? left + 54 * u : right - 54 * u) + padConfig.dx(TouchPadConfig.ITEM_RB) * w,
            (top + 98 * u) + padConfig.dy(TouchPadConfig.ITEM_RB) * h, rbS, rbS);
        float lbS = 42 * u * padConfig.scale(TouchPadConfig.ITEM_LB);
        place(LB, (leftHanded ? left + 54 * u : right - 54 * u) + padConfig.dx(TouchPadConfig.ITEM_LB) * w,
            (top + 44 * u) + padConfig.dy(TouchPadConfig.ITEM_LB) * h, lbS, lbS);
        float rsS = 38 * u * padConfig.scale(TouchPadConfig.ITEM_RS);
        place(RTHUMB, (leftHanded ? left + 108 * u : right - 108 * u) + padConfig.dx(TouchPadConfig.ITEM_RS) * w,
            (top + 44 * u) + padConfig.dy(TouchPadConfig.ITEM_RS) * h, rsS, rsS);
        // Top-left utility bar: Pause (START) and Map (BACK).
        float stSc = padConfig.scale(TouchPadConfig.ITEM_START);
        place(START, (leftHanded ? right - 46 * u : left + 46 * u) + padConfig.dx(TouchPadConfig.ITEM_START) * w,
            (top + 32 * u) + padConfig.dy(TouchPadConfig.ITEM_START) * h, 46 * u * stSc, 32 * u * stSc);
        float bkSc = padConfig.scale(TouchPadConfig.ITEM_BACK);
        place(BACK, (leftHanded ? right - 102 * u : left + 102 * u) + padConfig.dx(TouchPadConfig.ITEM_BACK) * w,
            (top + 32 * u) + padConfig.dy(TouchPadConfig.ITEM_BACK) * h, 46 * u * bkSc, 32 * u * bkSc);
        // Unused in contextual mode.
        dpadX = dpadY = -1000; dpadStep = 0;
        place(LT, -1000, -1000, 0, 0); place(LTHUMB, -1000, -1000, 0, 0);
        place(DPAD_UP, -1000, -1000, 0, 0); place(DPAD_DOWN, -1000, -1000, 0, 0);
        place(DPAD_LEFT, -1000, -1000, 0, 0); place(DPAD_RIGHT, -1000, -1000, 0, 0);
        toggleX = w / 2f; toggleY = bottom - 13 * u; toggleW = 40 * u; toggleH = 18 * u;
    }

    private boolean toggleHit(float x, float y) {
        return Math.abs(x - toggleX) <= toggleW / 2 + 8 * unit && Math.abs(y - toggleY) <= toggleH / 2 + 8 * unit;   // a finger's slop
    }

    /** The hide/show button: tap hides/shows the pad; long-press (600 ms) opens the contextual layout editor. */
    private boolean toggleTouch(MotionEvent event) {
        int action = event.getActionMasked(), index = event.getActionIndex();
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && toggleId < 0 &&
            toggleHit(event.getX(index), event.getY(index))) {
            toggleId = event.getPointerId(index);
            toggleLongPressed = false;
            if (contextual && !userHidden) {
                handler.removeCallbacks(toggleHoldTick);
                handler.postDelayed(toggleHoldTick, 600);
            }
            haptic(HapticFeedbackConstants.VIRTUAL_KEY);
            return true;
        }
        if (toggleId < 0 || event.getPointerId(index) != toggleId) return action == MotionEvent.ACTION_MOVE && toggleId >= 0 && event.getPointerCount() == 1;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            handler.removeCallbacks(toggleHoldTick);
            toggleId = -1;
            if (!toggleLongPressed && toggleHit(event.getX(index), event.getY(index))) {
                if (editingLayout) {
                    saveLayoutConfig();
                    editingLayout = false;
                } else {
                    userHidden = !userHidden;
                    if (userHidden) extraShown = false;
                    releaseAll();
                    send();
                }
            }
            toggleLongPressed = false;
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            handler.removeCallbacks(toggleHoldTick);
            toggleId = -1; toggleLongPressed = false;
            return true;
        }
        return action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1;
    }

    private void place(int mask, float x, float y, float w, float h) {
        for (Button b : buttons) if (b.mask == mask) { b.x = x; b.y = y; b.w = w; b.h = h; }
    }

    /** The bank compact mode hides until + is pressed: the D-pad, the stick clicks and Back. */
    private static boolean extraButton(Button b) {
        return b.mask == DPAD_UP || b.mask == DPAD_DOWN || b.mask == DPAD_LEFT || b.mask == DPAD_RIGHT ||
            b.mask == LTHUMB || b.mask == RTHUMB || b.mask == BACK;
    }

    private static boolean contextualHidden(Button b) {
        return b.mask == LT || b.mask == LTHUMB || (b.mask & DPAD) != 0;
    }

    private boolean visible(Button b) {
        if (contextual) {
            if (contextualHidden(b)) return false;
            return touchContext.isButtonInteractive(b.mask, SystemClock.uptimeMillis());
        }
        return !compact || extraShown || !extraButton(b);
    }

    private static boolean hitCircle(float px, float py, float cx, float cy, float r) {
        float dx = px - cx, dy = py - cy;
        return dx * dx + dy * dy <= r * r;
    }

    private boolean moreHit(float x, float y) {
        return compact && Math.hypot(x - moreX, y - moreY) <= moreR + 8 * unit;
    }

    /** The + button: a finger that lands and lifts on it toggles the bank compact mode hides. */
    private boolean moreTouch(MotionEvent event) {
        if (!compact) return false;
        int action = event.getActionMasked(), index = event.getActionIndex();
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && moreId < 0 &&
            moreHit(event.getX(index), event.getY(index))) {
            moreId = event.getPointerId(index);
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            return true;
        }
        if (moreId < 0 || event.getPointerId(index) != moreId) return action == MotionEvent.ACTION_MOVE && moreId >= 0 && event.getPointerCount() == 1;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            moreId = -1;
            if (moreHit(event.getX(index), event.getY(index))) {
                extraShown = !extraShown;
                if (!extraShown) releaseExtra();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) { moreId = -1; return true; }
        return action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1;
    }

    /** A finger still holding a button the + bank just hid lets go of it. */
    private void releaseExtra() {
        for (Touch t : touches) if (t.id >= 0 && t.button != null && extraButton(t.button)) { t.id = -1; t.button = null; }
    }

    private Button buttonAt(float x, float y, boolean faceOnly) {
        for (Button b : buttons) if (visible(b) && (!faceOnly || b.face) && b.hit(x, y, faceOnly ? 0 : 6 * unit)) return b;
        return null;
    }

    private Button button(int mask) {
        for (Button b : buttons) if (b.mask == mask) return b;
        return null;
    }

    /** Two buttons from one finger. The d-pad and the face buttons are both a cross of four, and a corner of
     *  either (between two arms, outside the middle) presses the two arms beside it: up+left, B+Y... 0 elsewhere. */
    private int chordAt(float x, float y) {
        if (!contextual) {
            int corner = corner(x - dpadX, y - dpadY, dpadStep / 2, dpadStep * 1.5f + 6 * unit);
            if (corner >= 0) return (corner & 1) != 0 ? ((corner & 2) != 0 ? DPAD_RIGHT | DPAD_DOWN : DPAD_RIGHT | DPAD_UP)
                : ((corner & 2) != 0 ? DPAD_LEFT | DPAD_DOWN : DPAD_LEFT | DPAD_UP);
        }
        int corner = corner(x - faceX, y - faceY, faceSize / 2, faceStep + faceSize / 2 + 6 * unit);
        if (corner >= 0) {
            boolean right = (corner & 1) != 0;
            int horiz = (contextual && leftHanded) ? (right ? X : B) : (right ? B : X);
            return horiz | ((corner & 2) != 0 ? A : Y);
        }
        return 0;
    }

    /** Which corner of a cross a point is in (bit 0 right, bit 1 down), relative to the cross's middle: past
     *  half an arm's width on both axes and within reach of the middle; -1 otherwise. */
    private static int corner(float rx, float ry, float half, float reach) {
        if (Math.abs(rx) > reach || Math.abs(ry) > reach || Math.abs(rx) <= half || Math.abs(ry) <= half) return -1;
        return (rx > 0 ? 1 : 0) | (ry > 0 ? 2 : 0);
    }

    /** What a finger already on the d-pad or the face buttons holds where it is now: a button of that group
     *  (no slop, so the corners and gaps stay reachable) or a chord of it; 0 outside the group. */
    private int groupAt(int group, float x, float y) {
        for (Button b : buttons) if ((b.mask & group) != 0 && b.hit(x, y, 0)) return b.mask;
        int chord = chordAt(x, y);
        return (chord & group) == chord ? chord : 0;
    }

    private Touch touch(int id) {
        for (Touch t : touches) if (t.id == id) return t;
        return null;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        /* A finger on the screen means touch again, in the menus too (a tap on the title brings the pad into
           play). In play the pad shows and this touch already drives it (the thumb that lands on the left moves
           at once); in a menu the tap still clicks there and the pad waits for play. */
        if (padInUse && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            padInUse = false;
            pollState();
        }
        if (!shown) return menu && menuTouch(event);
        if (toggleTouch(event)) { invalidate(); return true; }
        if (editingLayout) return editTouch(event);
        if (userHidden) return menu && menuTouch(event);
        if (moreTouch(event)) { send(); invalidate(); return true; }
        int action = event.getActionMasked(), index = event.getActionIndex();
        boolean redraw = false;
        switch (action) {
        case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN: {
            redraw = true;
            Touch t = touch(-1);
            if (t == null) break;
            float x = event.getX(index), y = event.getY(index);
            long now = SystemClock.uptimeMillis();
            t.id = event.getPointerId(index); t.startX = t.x = t.lastX = x; t.startY = t.y = t.lastY = y;
            if (contextual && gadgetController.isAiming()) {
                if (!aimFireOnRelease && hitCircle(x, y, aimFireX, aimFireY, aimFireR + 8 * unit)) {
                    t.kind = KIND_AIM_PRIMARY; t.mask = 0; t.button = null;
                    gadgetController.onAimPrimary(true);
                    break;
                }
                if (hitCircle(x, y, aimSecX, aimSecY, aimSecR + 8 * unit)) {
                    t.kind = KIND_AIM_SECONDARY; t.mask = 0; t.button = null;
                    gadgetController.onAimSecondary(true);
                    break;
                }
            }
            if (contextual && !gadgetController.isAiming()) {
                if (hitCircle(x, y, gadgetX, gadgetY, gadgetR + 6 * unit)) {
                    t.kind = KIND_GADGET; t.mask = 0; t.button = null;
                    gadgetController.onGadgetDown(x, y, now);
                    handler.removeCallbacks(gadgetHoldTick);
                    handler.postDelayed(gadgetHoldTick, GadgetController.AIM_HOLD_MS);
                    break;
                }
                if (hitCircle(x, y, wheelX, wheelY, wheelR + 6 * unit)) {
                    t.kind = KIND_WHEEL; t.mask = 0; t.button = null;
                    gadgetController.onWheelDown(wheelX, wheelY);
                    break;
                }
            }
            Button b = buttonAt(x, y, false);
            int chord = b == null ? chordAt(x, y) : 0;
            if (b != null || chord != 0) {
                t.kind = KIND_BUTTON; t.button = b; t.mask = b != null ? b.mask : chord; t.plain = false;
                if (contextual) {
                    if (t.mask == A) diveSlide.start();
                    else if (t.mask == LB) touchContext.onDetectiveToggle();
                    else if ((t.mask & (X | Y | B)) != 0 || chord != 0) {
                        touchContext.onCombatInput(now);
                        scheduleCombatEndTick(now);
                    }
                }
                if (t.mask == RT) {
                    /* While LT aims, RT throws: quick throws never latch. */
                    boolean aiming = gadgetController.isAiming();
                    for (Touch o : touches) aiming |= o != t && o.id >= 0 && (o.mask & LT) != 0;
                    if (rtLatched) rtLatched = false;   // this press holds RT on until it lifts, then crouch ends
                    else if (aiming) rtUpTime = 0;
                    else if (now - rtUpTime <= LATCH_TAP_MS) { rtLatched = true; rtUpTime = 0; }
                    else t.plain = true;
                    haptic(rtLatched ? HapticFeedbackConstants.LONG_PRESS : HapticFeedbackConstants.VIRTUAL_KEY);
                } else haptic(HapticFeedbackConstants.VIRTUAL_KEY);
            } else if ((contextual && leftHanded) ? (x > stickSplit) : (x < stickSplit)) {
                if (stickId >= 0) t.kind = KIND_LOOK;
                else {
                    t.kind = KIND_STICK; stickId = t.id;
                    if (stickMode == STICK_FIXED) {
                        stickX = stickHomeX; stickY = stickHomeY;
                        float dx = (x - stickX) / stickRadius, dy = (y - stickY) / stickRadius, len = (float) Math.hypot(dx, dy);
                        if (len > 1) { dx /= len; dy /= len; }
                        moveX = dx; moveY = -dy;
                    } else {
                        stickX = x; stickY = y; moveX = moveY = 0;
                    }
                }
            } else t.kind = KIND_LOOK;
            break;
        }
        case MotionEvent.ACTION_MOVE: {
            long now = SystemClock.uptimeMillis();
            for (int i = 0; i < event.getPointerCount(); ++i) {
                Touch t = touch(event.getPointerId(i));
                if (t == null) continue;
                t.x = event.getX(i); t.y = event.getY(i);
                if (t.kind == KIND_STICK && t.id == stickId) {
                    float dx = (t.x - stickX) / stickRadius, dy = (t.y - stickY) / stickRadius, len = (float) Math.hypot(dx, dy);
                    /* Follow mode drags the base past the rim; semi-fixed and fixed modes stay anchored. */
                    if (len > 1) {
                        if (stickMode == STICK_FOLLOW) {
                            stickX += (dx - dx / len) * stickRadius;
                            stickY += (dy - dy / len) * stickRadius;
                        }
                        dx /= len; dy /= len;
                    }
                    moveX = dx; moveY = -dy;
                    redraw = true;
                } else if (t.kind == KIND_LOOK) {
                    if (minigame) {
                        /* A stick about where the finger landed, held where the finger rests; past the
                           rim it follows the finger, like the move stick. */
                        float dx = (t.x - t.startX) / stickRadius, dy = (t.y - t.startY) / stickRadius, len = (float) Math.hypot(dx, dy);
                        if (len > 1) { t.startX += (dx - dx / len) * stickRadius; t.startY += (dy - dy / len) * stickRadius; dx /= len; dy /= len; }
                        lookX = dx; lookY = -dy;
                        redraw = true;
                    } else {
                        /* Consume every coalesced sample in order (Android batches them while the main
                           thread stalls; the fallback layer does the same): each sample's delta looks on
                           its own instead of one lump arriving at the game's tick. */
                        float px = t.lastX, py = t.lastY;
                        for (int h = 0; h < event.getHistorySize(); ++h) {
                            float hx = event.getHistoricalX(i, h), hy = event.getHistoricalY(i, h);
                            lookBy(hx - px, hy - py); px = hx; py = hy;
                        }
                        lookBy(t.x - px, t.y - py);
                    }
                } else if (t.kind == KIND_GADGET) {
                    boolean wasAim = gadgetController.isAiming();
                    boolean wasCancel = gadgetController.isOverCancel();
                    gadgetController.onGadgetMove(t.x, t.y, now);
                    if (gadgetController.state() == GadgetController.STATE_FLICK_DONE) handler.removeCallbacks(gadgetHoldTick);
                    if (gadgetController.isAiming() != wasAim) {
                        touchContext.setAiming(gadgetController.isAiming());
                        updateAimGyro(gadgetController.isAiming());
                        redraw = true;
                    } else if (gadgetController.isOverCancel() != wasCancel) {
                        redraw = true;
                    }
                } else if (t.kind == KIND_WHEEL) {
                    if (gadgetController.onWheelMove(t.x, t.y)) redraw = true;
                } else if (t.kind == KIND_BUTTON) {
                    /* A drag that starts on a button also turns the camera past a short slop (the thumb
                       rests on the diamond while walking with the other thumb, in short strokes): taps
                       and holds never look, short combat slides barely turn, and the dive-bomb slide on
                       A is exempt. The button stays held throughout, as on the fallback layer. */
                    boolean diveDrag = contextual && t.mask == A && diveSlide.isTracking();
                    if (!diveDrag && !minigame && Math.hypot(t.x - t.startX, t.y - t.startY) > 16f * unit) {
                        lookBy(t.x - t.lastX, t.y - t.lastY);
                    }
                    if (t.mask != 0 && ((t.mask & FACE) == t.mask || (t.mask & DPAD) == t.mask)) {
                    if (contextual && t.mask == A && diveSlide.isTracking()) {
                        if (diveSlide.update(t.x, t.y)) {
                            haptic(HapticFeedbackConstants.CLOCK_TICK);
                            redraw = true;
                        }
                        if (diveSlide.isDiving()) { t.lastX = t.x; t.lastY = t.y; continue; }
                    }
                    /* A finger slides between the face buttons (combat: strike, counter) button to button: a
                     * pair there only from where the finger lands, so a slide from X to Y never passes X+Y (a
                     * special combo takedown). Around the d-pad it slides through the corners too. */
                    if (t.button != null && t.button.hit(t.x, t.y, 4 * unit)) { t.lastX = t.x; t.lastY = t.y; continue; }
                    boolean face = (t.mask & FACE) != 0;
                    Button over = face ? buttonAt(t.x, t.y, true) : null;
                    int next = face ? (over != null ? over.mask : 0) : groupAt(DPAD, t.x, t.y);
                    if (next != 0 && next != t.mask) {
                        if (contextual && t.mask == A) diveSlide.stop();
                        t.mask = next; t.button = button(next);
                        if (contextual && next == A) diveSlide.start();
                        else if (contextual && (next & (X | Y | B)) != 0) {
                            touchContext.onCombatInput(now);
                            scheduleCombatEndTick(now);
                        }
                        haptic(HapticFeedbackConstants.VIRTUAL_KEY);
                        redraw = true;
                    }
                    }
                }
                t.lastX = t.x; t.lastY = t.y;
            }
            break;
        }
        case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP: {
            Touch t = touch(event.getPointerId(index));
            if (t != null) {
                long now = SystemClock.uptimeMillis();
                if (t.kind == KIND_STICK && t.id == stickId) { moveX = moveY = 0; stickId = -1; }
                else if (t.kind == KIND_LOOK) {
                    if (minigame) lookX = lookY = 0;
                    else if (directCamera && lookInertia > 0f && (directVelX != 0f || directVelY != 0f)) {
                        lastDirectNanos = 0L;
                        queueFrame();
                    }
                }
                else if (t.kind == KIND_GADGET) {
                    handler.removeCallbacks(gadgetHoldTick);
                    gadgetController.onGadgetUp(now);
                    touchContext.setAiming(false);
                    updateAimGyro(false);
                } else if (t.kind == KIND_WHEEL) {
                    gadgetController.onWheelUp(now);
                } else if (t.kind == KIND_AIM_PRIMARY) {
                    gadgetController.onAimPrimary(false);
                } else if (t.kind == KIND_AIM_SECONDARY) {
                    gadgetController.onAimSecondary(false);
                } else if (t.kind == KIND_BUTTON && contextual && t.mask == A) {
                    diveSlide.stop();
                }
                if (t.kind != KIND_LOOK || minigame) redraw = true;
                if (t.plain && t.mask == RT) rtUpTime = now;
                t.id = -1; t.button = null; t.mask = 0;
            }
            break;
        }
        case MotionEvent.ACTION_CANCEL:
            releaseAll();
            redraw = true;
            break;
        default: break;
        }
        send();
        /* A camera-only drag changes nothing this view draws (the right side is the game's view),
           so skip the full redraw; the stick and minigame sticks still redraw while they move. */
        if (redraw) invalidate();
        return true;
    }

    /** A finger over a menu. Presses come a few frames after the cursor's last move so the menu has seen
     *  where it is (Scaleform hit-tests on its own tick). */
    private boolean menuTouch(MotionEvent event) {
        int action = event.getActionMasked(), index = event.getActionIndex();
        if (getWidth() <= 0 || getHeight() <= 0) return false;
        switch (action) {
        case MotionEvent.ACTION_DOWN:
            menuFlush();
            menuId = event.getPointerId(index); menuKind = MENU_PENDING; menuPressed = false;
            menuStartX = menuX = event.getX(index); menuStartY = menuY = event.getY(index); menuScroll = 0;
            menuPointer(menuX, menuY);
            return true;
        case MotionEvent.ACTION_MOVE: {
            int i = event.findPointerIndex(menuId);
            if (i < 0) return true;
            float x = event.getX(i), y = event.getY(i), slop = 10 * unit;
            if (menuKind == MENU_PENDING && Math.hypot(x - menuStartX, y - menuStartY) > slop) {
                if (Math.abs(y - menuStartY) > Math.abs(x - menuStartX)) { menuKind = MENU_SCROLL; menuY = menuStartY; }
                else { menuKind = MENU_DRAG; handler.postDelayed(menuDragPress, 50); }
            }
            if (menuKind == MENU_SCROLL) {
                /* About one list row per 28 units of travel; a finger moving up scrolls the list on (wheel down). */
                menuScroll += y - menuY; menuY = y;
                float row = 28 * unit;
                while (Math.abs(menuScroll) >= row) {
                    int sign = menuScroll > 0 ? 1 : -1;
                    GameActivity.nativeMouseWheel(120 * sign);
                    menuScroll -= sign * row;
                }
            } else {
                menuX = x; menuY = y;
                if (menuKind == MENU_PENDING || menuPressed) menuPointer(x, y);
            }
            return true;
        }
        case MotionEvent.ACTION_UP: {
            if (event.getPointerId(index) != menuId) return true;
            menuId = -1;
            float x = event.getX(index), y = event.getY(index);
            if (menuKind == MENU_PENDING) {
                menuPointer(x, y);
                handler.postDelayed(menuPress, 50);
                handler.postDelayed(menuRelease, 100);
            } else if (menuKind == MENU_DRAG) {
                menuX = x; menuY = y;
                if (menuPressed) { menuPointer(x, y); handler.postDelayed(menuRelease, 50); }
                else handler.postDelayed(menuRelease, 100);   // after the pending press
            }
            return true;
        }
        case MotionEvent.ACTION_CANCEL: menuCancel(); return true;
        default: return true;
        }
    }

    private void menuPointer(float x, float y) {
        GameActivity.nativePointer(x / getWidth(), y / getHeight(), false);
    }

    /** A new finger while the last tap's click is still queued: the click happens now, where it was meant. */
    private void menuFlush() {
        if (handler.hasCallbacks(menuPress) || handler.hasCallbacks(menuDragPress)) {
            handler.removeCallbacks(menuPress); handler.removeCallbacks(menuDragPress);
            GameActivity.nativeButton(true);
            menuPressed = true;
        }
        if (handler.hasCallbacks(menuRelease) || menuPressed) {
            handler.removeCallbacks(menuRelease);
            GameActivity.nativeButton(false);
        }
        menuPressed = false;
    }

    /** Drops pending presses; a button already down (or about to be released) is released at once. */
    private void menuCancel() {
        menuId = -1;
        boolean pressPending = handler.hasCallbacks(menuPress) || handler.hasCallbacks(menuDragPress);
        boolean releasePending = handler.hasCallbacks(menuRelease);
        handler.removeCallbacks(menuPress); handler.removeCallbacks(menuDragPress); handler.removeCallbacks(menuRelease);
        if ((menuPressed || releasePending) && !pressPending) GameActivity.nativeButton(false);
        menuPressed = false;
    }

    private void queueFrame() {
        if (frameQueued) return;
        frameQueued = true;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    private static float lookSensitivity() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_LOOK_SENSITIVITY");
            int percent = value == null ? 175 : Integer.parseInt(value.trim());
            return Math.max(25, Math.min(400, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 1.75f;
        }
    }

    /** PORT_OPTION_TOUCH_LOOK_VERTICAL: vertical camera speed as a percent of the horizontal one. */
    private static float lookVertical() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_LOOK_VERTICAL");
            int percent = value == null ? 100 : Integer.parseInt(value.trim());
            return Math.max(25, Math.min(200, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 1f;
        }
    }

    private static boolean lookInvertY() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_LOOK_INVERT_Y");
        return value != null && ("1".equals(value) || "true".equalsIgnoreCase(value));
    }

    /** PORT_OPTION_TOUCH_SCALE, percent 75-125; 100 when unset. */
    private static float controlScale() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_SCALE");
            int percent = value == null ? 100 : Integer.parseInt(value.trim());
            return Math.max(75, Math.min(125, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 1f;
        }
    }

    /** PORT_OPTION_TOUCH_OPACITY, percent 30-100; 100 when unset. */
    private static float controlOpacity() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_OPACITY");
            int percent = value == null ? 100 : Integer.parseInt(value.trim());
            return Math.max(30, Math.min(100, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 1f;
        }
    }

    /** The launcher's touch_layout (PORT_OPTION_TOUCH_LAYOUT): contextual (default), compact or complete. */
    private static int layoutMode() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_LAYOUT");
        if (value == null) return LAYOUT_CONTEXTUAL;
        String v = value.trim();
        if ("complete".equalsIgnoreCase(v)) return LAYOUT_COMPLETE;
        if ("compact".equalsIgnoreCase(v)) return LAYOUT_COMPACT;
        return LAYOUT_CONTEXTUAL;
    }

    /** PORT_OPTION_TOUCH_AIM_FIRE: "release" fires on lift, else separate aim fire buttons. */
    private static boolean aimFireOnRelease() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_AIM_FIRE");
        return value != null && "release".equalsIgnoreCase(value.trim());
    }

    /** PORT_OPTION_TOUCH_COMBAT_DIM, percent 0-100; 25 when unset. */
    private static float combatDimAlpha() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_COMBAT_DIM");
            int percent = value == null ? 25 : Integer.parseInt(value.trim());
            return Math.max(0, Math.min(100, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 0.25f;
        }
    }

    /** PORT_OPTION_TOUCH_BUTTON_SPACING, percent 85-125; 100 when unset. */
    private static float buttonSpacing() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_BUTTON_SPACING");
            int percent = value == null ? 100 : Integer.parseInt(value.trim());
            return Math.max(85, Math.min(125, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 1f;
        }
    }

    private static boolean leftHanded() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_LEFT_HANDED");
        return value != null && ("1".equals(value) || "true".equalsIgnoreCase(value));
    }

    private static boolean hapticsEnabled() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_HAPTICS");
        return value == null || (!"0".equals(value) && !"false".equalsIgnoreCase(value));
    }

    /** PORT_OPTION_TOUCH_STICK_MODE: "anchored" (semi-fixed, default), "follow" (floating) or "fixed". */
    private static int stickMode() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_STICK_MODE");
        if (value == null) return STICK_ANCHORED;
        String v = value.trim();
        if ("follow".equalsIgnoreCase(v)) return STICK_FOLLOW;
        if ("fixed".equalsIgnoreCase(v)) return STICK_FIXED;
        return STICK_ANCHORED;
    }

    /** PORT_OPTION_TOUCH_CAMERA_MODE: "stick" (right-stick look, the default: it keeps turning while
     *  walking, which the mouse path does not in this game) or "direct" (1:1 mobile-shooter mouse look). */
    private static boolean directCamera() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_CAMERA_MODE");
        return value != null && "direct".equalsIgnoreCase(value.trim());
    }

    /** PORT_OPTION_TOUCH_LOOK_INERTIA, percent 0-100; 0 when unset (crisp mobile-shooter stop). */
    private static float lookInertia() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_LOOK_INERTIA");
            int percent = value == null ? 0 : Integer.parseInt(value.trim());
            return Math.max(0, Math.min(100, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 0f;
        }
    }

    private static boolean aimGyroEnabled() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_AIM_GYRO");
        return value != null && ("1".equals(value) || "true".equalsIgnoreCase(value));
    }

    /** PORT_OPTION_TOUCH_GYRO_SENSITIVITY, percent 25-200; 100 when unset. */
    private static float gyroSensitivity() {
        try {
            String value = android.system.Os.getenv("PORT_OPTION_TOUCH_GYRO_SENSITIVITY");
            int percent = value == null ? 100 : Integer.parseInt(value.trim());
            return Math.max(25, Math.min(200, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 1f;
        }
    }

    /* Reference counts space for the direct camera: at 100% sensitivity a full-width finger swipe is worth
     * LOOK_REF_W x LOOK_COUNTS mouse counts, whatever resolution the game renders at. The host's relative
     * pointer API takes a fraction of its backbuffer, so sendMouseCounts divides by the actual backbuffer
     * size (GameActivity.touchRenderWidth/Height): lowering the render resolution for FPS no longer lowers
     * how far a swipe turns the camera. At the shipped 1280x720 the counts match the old formula exactly. */
    private static final float LOOK_REF_W = 1280f, LOOK_REF_H = 720f, LOOK_COUNTS = 0.55f;

    private void sendMouseCounts(float countsX, float countsY) {
        int vw = GameActivity.touchRenderWidth > 0 ? GameActivity.touchRenderWidth : (int) LOOK_REF_W;
        int vh = GameActivity.touchRenderHeight > 0 ? GameActivity.touchRenderHeight : (int) LOOK_REF_H;
        float rx = Math.max(-3.9f, Math.min(3.9f, countsX / vw));
        float ry = Math.max(-3.9f, Math.min(3.9f, countsY / vh));
        if (rx != 0f || ry != 0f) GameActivity.nativePointer(rx, ry, true);
    }

    private static float clampCounts(float v, float ref) {
        return Math.max(-2f * ref, Math.min(2f * ref, v));
    }

    /** One look delta from a finger: counts at once in direct mode, accumulated for the next frame in stick mode. */
    private void lookBy(float dx, float dy) {
        if (directCamera) sendDirectLook(dx, dy);
        else { lookDX += dx; lookDY += dy; queueFrame(); }
    }

    /** Direct 1:1 mobile-shooter camera: sends raw relative mouse deltas with zero deadzone or acceleration. */
    private void sendDirectLook(float dx, float dy) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float countsX = clampCounts((dx / w) * LOOK_REF_W * LOOK_COUNTS * lookSensitivity, LOOK_REF_W);
        float countsY = clampCounts((dy / h) * LOOK_REF_H * LOOK_COUNTS * lookSensitivity * lookVertical
            * (lookInvertY ? -1f : 1f), LOOK_REF_H);
        if (countsX != 0f || countsY != 0f) {
            sendMouseCounts(countsX, countsY);
            if (lookInertia > 0f) {
                directVelX = directVelX * 0.5f + countsX * 0.5f;
                directVelY = directVelY * 0.5f + countsY * 0.5f;
            }
        }
    }

    /** The camera stick from the finger's velocity (stick mode), or release inertia decay (direct mode). */
    private void stepLook(long timeNanos) {
        if (minigame) return;   // the camera finger sets the stick itself
        boolean looking = gadgetController.isAiming();
        for (Touch t : touches) looking |= t.id >= 0 && t.kind == KIND_LOOK;
        if (directCamera) {
            if (looking || lookInertia <= 0f) {
                directVelX = directVelY = 0f; lastDirectNanos = 0L;
                return;
            }
            float dt = (lastDirectNanos > 0L && timeNanos > lastDirectNanos)
                ? (timeNanos - lastDirectNanos) * 1e-9f : (1f / 60f);
            lastDirectNanos = timeNanos;
            dt = Math.max(0.004f, Math.min(0.050f, dt));
            float decay = (float) Math.pow(0.08 + 0.82 * lookInertia, dt * 60f);
            directVelX *= decay; directVelY *= decay;
            if (Math.hypot(directVelX, directVelY) < 0.5f) {   // counts per frame, as stored by sendDirectLook
                directVelX = directVelY = 0f;
                return;
            }
            sendMouseCounts(directVelX, directVelY);
            queueFrame();
            return;
        }
        float dx = lookDX, dy = lookDY;
        lookDX = lookDY = 0;
        boolean keepGoing = touchCamera.step(timeNanos, dx, dy, unit, lookSensitivity, lookVertical,
            lookInvertY, looking, lookInertia);
        lookX = touchCamera.x();
        lookY = touchCamera.y();
        send();
        if (keepGoing) queueFrame();
    }

    /** The game's XboxTypeS_LeftX/Y DeadZone=0.3 (BmInput.ini) eats the first ~30% of travel per axis:
     *  rescale past a small deadzone here (thumb jitter, 8%) and lift over the game's, so the used travel
     *  maps onto the full speed range. The fallback touch route lifts the same way in the host. */
    private static float liftAxis(float v) {
        float a = Math.abs(v);
        if (a <= 0.08f) return 0f;
        return Math.signum(v) * (0.3f + 0.7f * ((a - 0.08f) / 0.92f));
    }

    private static float clamp(float v) { return v > 1 ? 1 : v < -1 ? -1 : v; }

    private void send() {
        long now = SystemClock.uptimeMillis();
        int mask = 0;
        int lx = 0, ly = 0, rx = 0, ry = 0;
        if (!editingLayout) {
            mask = rtLatched ? RT : 0;
            for (Touch t : touches) if (t.id >= 0) mask |= t.mask;
            if (contextual) {
                mask |= pulseQueue.maskAt(now);
                mask |= gadgetController.heldMask();
                if (diveSlide.isDiving()) mask |= RT;
            }
            float liftX = liftAxis(moveX), liftY = liftAxis(moveY);
            float liftLen = (float) Math.hypot(liftX, liftY);
            if (liftLen > 1) { liftX /= liftLen; liftY /= liftLen; }
            lx = Math.round(liftX * 32767); ly = Math.round(liftY * 32767);
            rx = Math.round(lookX * 32767); ry = Math.round(lookY * 32767);
        }
        boolean active = shown && !userHidden;
        if (active == sentActive && mask == sentButtons && lx == sentLX && ly == sentLY && rx == sentRX && ry == sentRY) return;
        sentActive = active; sentButtons = mask; sentLX = lx; sentLY = ly; sentRX = rx; sentRY = ry;
        GameActivity.nativeTouchPad(active, mask & 0xFFFF, (mask & LT) != 0 ? 255 : 0, (mask & RT) != 0 ? 255 : 0, lx, ly, rx, ry);
    }

    /** The view's alpha (the opacity option) then applies to each shape drawn, with no full-screen layer. */
    @Override public boolean hasOverlappingRendering() { return false; }

    @Override protected void onDraw(Canvas canvas) {
        if (!shown) return;
        drawToggle(canvas);
        if (userHidden) return;
        long now = SystemClock.uptimeMillis();
        int held = rtLatched ? RT : 0;
        for (Touch t : touches) if (t.id >= 0) held |= t.mask;
        if (contextual) {
            held |= pulseQueue.maskAt(now) | gadgetController.heldMask();
            if (diveSlide.isDiving()) held |= RT;
        }
        // Move stick: its base where the thumb holds it, or a faint home position.
        boolean stickHeld = false;
        for (Touch t : touches) stickHeld |= t.id >= 0 && t.kind == KIND_STICK;
        float cx = stickHeld ? stickX : stickHomeX, cy = stickHeld ? stickY : stickHomeY;
        paint.setStyle(Paint.Style.FILL);
        paintColor(stickHeld ? 0x40FFFFFF : 0x24FFFFFF);
        canvas.drawCircle(cx, cy, stickRadius, paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit); paintColor(0x60FFFFFF);
        canvas.drawCircle(cx, cy, stickRadius, paint);
        paint.setStyle(Paint.Style.FILL); paintColor(stickHeld ? 0xA0FFFFFF : 0x50FFFFFF);
        canvas.drawCircle(cx + moveX * stickRadius, cy - moveY * stickRadius, stickRadius * 0.45f, paint);
        if (minigame) for (Touch t : touches) {
            if (t.id < 0 || t.kind != KIND_LOOK) continue;
            paint.setStyle(Paint.Style.FILL); paintColor(0x40FFFFFF);
            canvas.drawCircle(t.startX, t.startY, stickRadius, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit); paintColor(0x60FFFFFF);
            canvas.drawCircle(t.startX, t.startY, stickRadius, paint);
            paint.setStyle(Paint.Style.FILL); paintColor(0xA0FFFFFF);
            canvas.drawCircle(t.startX + lookX * stickRadius, t.startY - lookY * stickRadius, stickRadius * 0.45f, paint);
        }
        for (Button b : buttons) {
            if (contextual && editingLayout) {
                if (!contextualHidden(b)) drawButton(canvas, b, false, 1f);
                continue;
            }
            if (!visible(b)) continue;
            float alpha = contextual ? touchContext.buttonAlpha(b.mask, now) : 1f;
            if (alpha > 0.001f) drawButton(canvas, b, (held & b.mask) != 0, alpha);
        }
        if (rtLatched) {   // a dot under RT: crouch stays on
            Button rt = button(RT);
            paint.setStyle(Paint.Style.FILL); paintColor(0xE0FFFFFF);
            canvas.drawCircle(rt.x, rt.y + rt.h / 2 + 7 * unit, 3.5f * unit, paint);
        }
        /* Faint dots in the corners between face buttons: a finger there presses both. */
        float chordAlpha = contextual && gadgetController.isAiming() ? 0.12f : 1f;
        paint.setStyle(Paint.Style.FILL); paintColor(0x40FFFFFF, chordAlpha);
        for (int[] pair : FACE_PAIRS) {
            Button p = button(pair[0]), q = button(pair[1]);
            canvas.drawCircle((p.x + q.x) / 2, (p.y + q.y) / 2, 2.5f * unit, paint);
        }
        if (compact) drawMore(canvas);
        if (contextual) drawContextualOverlays(canvas, held);
        if (editingLayout) drawEditOverlay(canvas);
    }

    /** Paint a colour with the launcher's opacity applied to its own alpha. */
    private void paintColor(int argb) {
        paintColor(argb, 1f);
    }

    private void paintColor(int argb, float extraAlpha) {
        paint.setColor(argb);
        float mult = controlOpacity * extraAlpha;
        if (mult != 1f) paint.setAlpha(Math.round((argb >>> 24) * mult));
    }

    private void drawContextualOverlays(Canvas canvas, int held) {
        boolean aiming = gadgetController.isAiming();
        // Dive Bomb slide target while holding A or gliding natively.
        if (diveSlide.isTracking() || touchContext.isGliding()) {
            boolean diving = diveSlide.isDiving();
            float tx = diveSlide.targetX(), ty = diveSlide.targetY(), tr = diveSlide.targetRadius();
            paint.setStyle(Paint.Style.FILL); paintColor(diving ? 0xC03C82E0 : 0x55000000);
            canvas.drawCircle(tx, ty, tr, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit);
            paintColor(diving ? 0xFFFFFFFF : 0xB0FFFFFF);
            canvas.drawCircle(tx, ty, tr, paint);
            paintColor(0xFFFFFFFF);
            TouchPadIcons.drawButtonIcon(canvas, paint, path, rect, RT, tx, ty, tr, unit);
        }
        // Main GADGET button (always crisp while aiming or idle).
        boolean gadgetPressed = gadgetController.state() != GadgetController.STATE_IDLE;
        paint.setStyle(Paint.Style.FILL); paintColor(gadgetPressed ? 0xB0A9C1DD : 0x48000000);
        canvas.drawCircle(gadgetX, gadgetY, gadgetR, paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2.2f * unit);
        paintColor(aiming ? 0xFFFFFFFF : 0xC0A9C1DD);
        canvas.drawCircle(gadgetX, gadgetY, gadgetR, paint);
        paintColor(gadgetPressed ? 0xFFFFFFFF : 0xE0E6F0FF);
        TouchPadIcons.drawBatarang(canvas, paint, path, gadgetX, gadgetY, gadgetR, unit);
        // 8-sector wheel trigger button (dimmed during aim).
        float wheelAlpha = aiming ? 0.15f : 1f;
        boolean wheelOpen = gadgetController.isWheelOpen();
        paint.setStyle(Paint.Style.FILL); paintColor(wheelOpen ? 0xA0A9C1DD : 0x38000000, wheelAlpha);
        canvas.drawCircle(wheelX, wheelY, wheelR, paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit);
        paintColor(0x90FFFFFF, wheelAlpha);
        canvas.drawCircle(wheelX, wheelY, wheelR, paint);
        paintColor(wheelOpen ? 0xFFFFFFFF : 0xC0FFFFFF, wheelAlpha);
        TouchPadIcons.drawWheelGlyph(canvas, paint, wheelX, wheelY, wheelR, unit);
        // Aim overlays: left-side fire buttons (RT primary + RB secondary) and cancel zone (for fire-on-release).
        if (aiming || editingLayout) {
            if (!aimFireOnRelease) {
                boolean pHeld = (held & RT) != 0;
                paint.setStyle(Paint.Style.FILL); paintColor(pHeld ? 0xC0E0453A : 0x60000000);
                canvas.drawCircle(aimFireX, aimFireY, aimFireR, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2.4f * unit);
                paintColor(0xE0FF8C7A);
                canvas.drawCircle(aimFireX, aimFireY, aimFireR, paint);
                paintColor(0xFFFFFFFF);
                TouchPadIcons.drawReticle(canvas, paint, aimFireX, aimFireY, aimFireR, unit);
            } else {
                boolean over = gadgetController.isOverCancel();
                paint.setStyle(Paint.Style.FILL); paintColor(over ? 0xC0E0453A : 0x55000000);
                canvas.drawCircle(cancelX, cancelY, cancelR, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit);
                paintColor(over ? 0xFFFFFFFF : 0xB0FF8C7A);
                canvas.drawCircle(cancelX, cancelY, cancelR, paint);
                paintColor(0xFFFFFFFF);
                TouchPadIcons.drawCancel(canvas, paint, cancelX, cancelY, cancelR, unit);
            }
            boolean sHeld = (held & RB) != 0;
            paint.setStyle(Paint.Style.FILL); paintColor(sHeld ? 0xC03C82E0 : 0x55000000);
            canvas.drawCircle(aimSecX, aimSecY, aimSecR, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit);
            paintColor(0xE08FB2D9);
            canvas.drawCircle(aimSecX, aimSecY, aimSecR, paint);
            paintColor(0xFFFFFFFF);
            TouchPadIcons.drawButtonIcon(canvas, paint, path, rect, Y, aimSecX, aimSecY, aimSecR * 0.9f, unit);
        }
        if (wheelOpen) drawWheelOverlay(canvas);
    }

    private void drawWheelOverlay(Canvas canvas) {
        float cx = gadgetController.wheelCenterX(), cy = gadgetController.wheelCenterY();
        float outerR = 66 * unit, innerR = 20 * unit;
        int active = gadgetController.wheelSector();
        paint.setStyle(Paint.Style.FILL); paintColor(0x700A0E13);
        canvas.drawCircle(cx, cy, outerR, paint);
        if (active >= 0) {
            rect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR);
            float startDeg = -90f - 22.5f + active * 45f;
            paint.setStyle(Paint.Style.FILL); paintColor(0x90A9C1DD);
            canvas.drawArc(rect, startDeg, 45f, true, paint);
        }
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.6f * unit); paintColor(0x80FFFFFF);
        canvas.drawCircle(cx, cy, outerR, paint);
        canvas.drawCircle(cx, cy, innerR, paint);
        for (int i = 0; i < 8; ++i) {
            double rad = Math.toRadians(-90.0 - 22.5 + i * 45.0);
            float cos = (float) Math.cos(rad), sin = (float) Math.sin(rad);
            canvas.drawLine(cx + cos * innerR, cy + sin * innerR, cx + cos * outerR, cy + sin * outerR, paint);
        }
        paint.setStyle(Paint.Style.FILL); paintColor(0xD00A0E13);
        canvas.drawCircle(cx, cy, innerR - unit, paint);
    }

    /** Visual layout editor touch handler: top toolbar (Reset / - / + / OK) + drag any control. */
    private boolean editTouch(MotionEvent event) {
        int action = event.getActionMasked(), index = event.getActionIndex();
        float x = event.getX(index), y = event.getY(index);
        if (action == MotionEvent.ACTION_DOWN) {
            int barHit = editToolbarHit(x, y);
            if (barHit >= 0) {
                haptic(HapticFeedbackConstants.VIRTUAL_KEY);
                if (barHit == 0) { // Reset
                    padConfig.reset();
                    layoutControls(getWidth(), getHeight());
                } else if (barHit == 1) { // Shrink
                    padConfig.adjustScale(editSelected, -0.10f);
                    layoutControls(getWidth(), getHeight());
                } else if (barHit == 2) { // Enlarge
                    padConfig.adjustScale(editSelected, 0.10f);
                    layoutControls(getWidth(), getHeight());
                } else if (barHit == 3) { // Save & Done
                    saveLayoutConfig();
                    editingLayout = false;
                    send();
                }
                invalidate();
                return true;
            }
            int item = editItemAt(x, y);
            if (item >= 0) {
                editSelected = item;
                editPointerId = event.getPointerId(index);
                editLastX = x; editLastY = y;
                haptic(HapticFeedbackConstants.VIRTUAL_KEY);
                invalidate();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && editPointerId >= 0) {
            int pi = event.findPointerIndex(editPointerId);
            if (pi >= 0 && getWidth() > 0 && getHeight() > 0) {
                float nx = event.getX(pi), ny = event.getY(pi);
                padConfig.nudge(editSelected, (nx - editLastX) / getWidth(), (ny - editLastY) / getHeight());
                editLastX = nx; editLastY = ny;
                layoutControls(getWidth(), getHeight());
                invalidate();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            editPointerId = -1;
            return true;
        }
        return true;
    }

    private int editItemAt(float x, float y) {
        float slop = 10 * unit;
        if (hitCircle(x, y, gadgetX, gadgetY, gadgetR + slop)) return TouchPadConfig.ITEM_GADGET;
        if (hitCircle(x, y, wheelX, wheelY, wheelR + slop)) return TouchPadConfig.ITEM_WHEEL;
        if (!aimFireOnRelease && hitCircle(x, y, aimFireX, aimFireY, aimFireR + slop)) return TouchPadConfig.ITEM_AIM_FIRE;
        if (hitCircle(x, y, aimSecX, aimSecY, aimSecR + slop)) return TouchPadConfig.ITEM_AIM_SEC;
        if (hitCircle(x, y, faceX, faceY, faceStep + faceSize * 0.55f)) return TouchPadConfig.ITEM_FACE;
        if (hitCircle(x, y, stickHomeX, stickHomeY, stickRadius + slop)) return TouchPadConfig.ITEM_STICK;
        int[] masks = {RT, RB, LB, RTHUMB, START, BACK};
        int[] items = {TouchPadConfig.ITEM_RT, TouchPadConfig.ITEM_RB, TouchPadConfig.ITEM_LB,
            TouchPadConfig.ITEM_RS, TouchPadConfig.ITEM_START, TouchPadConfig.ITEM_BACK};
        for (int i = 0; i < masks.length; ++i) {
            Button b = button(masks[i]);
            if (b != null && b.hit(x, y, slop)) return items[i];
        }
        return -1;
    }

    private float editBarTop() { return safeTop + 12 * unit; }
    private float editBarH() { return 34 * unit; }

    /** Returns 0=Reset, 1=-, 2=+, 3=OK, or -1 outside the floating top toolbar. */
    private int editToolbarHit(float x, float y) {
        float cx = getWidth() / 2f, top = editBarTop(), h = editBarH();
        if (y < top - 6 * unit || y > top + h + 6 * unit) return -1;
        float w = 310 * unit, left = cx - w / 2f;
        if (x < left || x > left + w) return -1;
        float rel = (x - left) / unit;
        if (rel < 68) return 0;      // Reset
        if (rel < 108) return 1;     // -
        if (rel >= 202 && rel < 242) return 2; // +
        if (rel >= 242) return 3;    // OK
        return -1;
    }

    private void drawEditOverlay(Canvas canvas) {
        // Highlight ring around selected item.
        float hx = 0, hy = 0, hr = 0;
        switch (editSelected) {
        case TouchPadConfig.ITEM_STICK: hx = stickHomeX; hy = stickHomeY; hr = stickRadius + 6 * unit; break;
        case TouchPadConfig.ITEM_FACE: hx = faceX; hy = faceY; hr = faceStep + faceSize * 0.55f; break;
        case TouchPadConfig.ITEM_GADGET: hx = gadgetX; hy = gadgetY; hr = gadgetR + 6 * unit; break;
        case TouchPadConfig.ITEM_WHEEL: hx = wheelX; hy = wheelY; hr = wheelR + 6 * unit; break;
        case TouchPadConfig.ITEM_AIM_FIRE: hx = aimFireX; hy = aimFireY; hr = aimFireR + 6 * unit; break;
        case TouchPadConfig.ITEM_AIM_SEC: hx = aimSecX; hy = aimSecY; hr = aimSecR + 6 * unit; break;
        default: {
            int mask = editSelected == TouchPadConfig.ITEM_RT ? RT : editSelected == TouchPadConfig.ITEM_RB ? RB
                : editSelected == TouchPadConfig.ITEM_LB ? LB : editSelected == TouchPadConfig.ITEM_RS ? RTHUMB
                : editSelected == TouchPadConfig.ITEM_START ? START : BACK;
            Button b = button(mask);
            if (b != null) { hx = b.x; hy = b.y; hr = Math.max(b.w, b.h) * 0.6f + 6 * unit; }
            break;
        }
        }
        if (hr > 0) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.6f * unit);
            paint.setColor(0xFF66D9FF);
            canvas.drawCircle(hx, hy, hr, paint);
        }
        // Top floating editor toolbar: [Reset] [ - ] [ Label 100% ] [ + ] [ OK ]
        float cx = getWidth() / 2f, top = editBarTop(), h = editBarH(), w = 310 * unit, left = cx - w / 2f;
        rect.set(left, top, left + w, top + h);
        paint.setStyle(Paint.Style.FILL); paint.setColor(0xE0101620);
        canvas.drawRoundRect(rect, 10 * unit, 10 * unit, paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.8f * unit); paint.setColor(0xFF66D9FF);
        canvas.drawRoundRect(rect, 10 * unit, 10 * unit, paint);
        float textY = top + h * 0.66f;
        paint.setStyle(Paint.Style.FILL); paint.setTextSize(12.5f * unit);
        paint.setColor(0xFFFF9E8A); canvas.drawText("Reset", left + 34 * unit, textY, paint);
        paint.setColor(0xFFFFFFFF); paint.setTextSize(17 * unit);
        canvas.drawText("−", left + 88 * unit, textY + 1 * unit, paint);
        canvas.drawText("+", left + 222 * unit, textY + 1 * unit, paint);
        paint.setTextSize(12 * unit); paint.setColor(0xFF66D9FF);
        String info = TouchPadConfig.LABELS[editSelected] + " " + Math.round(padConfig.scale(editSelected) * 100f) + "%";
        canvas.drawText(info, left + 155 * unit, textY, paint);
        paint.setTextSize(13 * unit); paint.setColor(0xFF9FD59A);
        canvas.drawText("OK ✓", left + 276 * unit, textY, paint);
    }

    /** Compact mode's +: it reveals or hides the D-pad, stick clicks and Back that sit around it. */
    private void drawMore(Canvas canvas) {
        boolean pressed = moreId >= 0;
        paint.setStyle(Paint.Style.FILL); paintColor(pressed ? 0x90FFFFFF : 0x38000000);
        canvas.drawCircle(moreX, moreY, moreR, paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit); paintColor(0x80FFFFFF);
        canvas.drawCircle(moreX, moreY, moreR, paint);
        paint.setStyle(Paint.Style.FILL); paintColor(pressed ? 0xFFFFFFFF : 0xB0FFFFFF);
        paint.setTextSize(18 * unit);
        canvas.drawText(extraShown ? "−" : "+", moreX, moreY + 6 * unit, paint);
    }

    /** The hide/show button: a pad-styled pill with a double chevron, down to hide the pad, up to bring it back. */
    private void drawToggle(Canvas canvas) {
        boolean pressed = toggleId >= 0;
        rect.set(toggleX - toggleW / 2, toggleY - toggleH / 2, toggleX + toggleW / 2, toggleY + toggleH / 2);
        float radius = toggleH / 2;
        paint.setStyle(Paint.Style.FILL); paintColor(pressed ? 0x90FFFFFF : 0x38000000);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit); paintColor(0x80FFFFFF);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paintColor(pressed ? 0xFFFFFFFF : 0xB0FFFFFF);
        paint.setStrokeWidth(2 * unit); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
        float half = 6 * unit, rise = 2.5f * unit, gap = 4 * unit, dir = userHidden ? -1 : 1;   // down: hide
        for (int k = 0; k < 2; ++k) {
            float tipY = toggleY + dir * (rise + (k == 0 ? -gap / 2 : gap / 2));   // the pair spans +-(rise + gap/2)
            float armY = tipY - dir * rise * 2;
            path.reset();
            path.moveTo(toggleX - half, armY); path.lineTo(toggleX, tipY); path.lineTo(toggleX + half, armY);
            canvas.drawPath(path, paint);
        }
        paint.setStrokeCap(Paint.Cap.BUTT); paint.setStrokeJoin(Paint.Join.MITER);
    }

    private void drawButton(Canvas canvas, Button b, boolean pressed, float alpha) {
        boolean isRound = b.round || (contextual && (b.mask == RT || b.mask == RB || b.mask == LB));
        boolean activeTint = contextual && ((b.mask == LB && touchContext.isDetectiveActive())
            || (b.mask == RT && touchContext.isCrouched()));
        int fill = pressed ? (b.face ? (b.color & 0x00FFFFFF) | 0xC0000000 : 0x90FFFFFF)
            : activeTint ? 0x603C82E0 : 0x38000000;
        paint.setStyle(Paint.Style.FILL); paintColor(fill, alpha);
        if (isRound) canvas.drawCircle(b.x, b.y, b.w / 2, paint);
        else { rect.set(b.x - b.w / 2, b.y - b.h / 2, b.x + b.w / 2, b.y + b.h / 2); canvas.drawRoundRect(rect, 8 * unit, 8 * unit, paint); }
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit);
        paintColor(b.face ? (b.color & 0x00FFFFFF) | 0xB0000000 : activeTint ? 0xD08FB2D9 : 0x80FFFFFF, alpha);
        if (isRound) canvas.drawCircle(b.x, b.y, b.w / 2, paint);
        else canvas.drawRoundRect(rect, 8 * unit, 8 * unit, paint);
        paint.setStyle(Paint.Style.FILL);
        paintColor(pressed ? 0xFFFFFFFF : b.face ? (b.color & 0x00FFFFFF) | 0xD0000000 : activeTint ? 0xFFFFFFFF : 0xB0FFFFFF, alpha);
        if (contextual) {
            TouchPadIcons.drawButtonIcon(canvas, paint, path, rect, b.mask, b.x, b.y, Math.min(b.w, b.h) / 2f, unit);
            return;
        }
        float size = b.label.length() > 2 ? 11 * unit : b.face ? 24 * unit : 15 * unit;
        paint.setTextSize(size);
        canvas.drawText(b.label, b.x, b.y + size * 0.36f, paint);
    }
}
