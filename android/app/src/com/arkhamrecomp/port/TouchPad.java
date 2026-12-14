package com.arkhamrecomp.port;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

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
    private static final int KIND_STICK = 1, KIND_LOOK = 2, KIND_BUTTON = 3, KIND_TOGGLE = 4;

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
    /** Launcher "touch_layout": compact hides the D-pad, stick clicks and Back behind the + button. */
    private final boolean compact;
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
    // Camera: finger travel since the last frame and the smoothed right stick.
    private float lookDX, lookDY, lookX, lookY;
    /* The launcher's touch_look_sensitivity (PORT_OPTION_TOUCH_LOOK_SENSITIVITY, percent, 25-200; 150 when unset). */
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
    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long time) { frameQueued = false; stepLook(); }
    };

    TouchPad(Context context, String option, int alphaPercent) {
        super(context);
        mode = "always".equals(option) || "visible".equals(option) ? MODE_ALWAYS
            : "hidden".equals(option) ? MODE_HIDDEN : MODE_AUTO;
        compact = compactLayout();
        setAlpha(Math.max(10, Math.min(100, alphaPercent)) / 100f);
        for (int i = 0; i < touches.length; ++i) touches[i] = new Touch();
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        setHapticFeedbackEnabled(true);
    }

    void start() { handler.removeCallbacks(poll); handler.post(poll); }
    void stop() { handler.removeCallbacks(poll); show(false); menu = false; menuCancel(); }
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
            send();
            invalidate();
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
        moreId = -1;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        unit = Math.min(w, h) / 400f * controlScale;
        float u = unit;
        stickRadius = 52 * u; stickHomeX = 115 * u; stickHomeY = h - 110 * u; stickSplit = w * 0.42f;
        float fx = w - 100 * u, fy = h - 110 * u, gap = 52 * u, face = 50 * u;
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

    private boolean toggleHit(float x, float y) {
        return Math.abs(x - toggleX) <= toggleW / 2 + 8 * unit && Math.abs(y - toggleY) <= toggleH / 2 + 8 * unit;   // a finger's slop
    }

    /** The hide/show button: a finger that lands on it and lifts on it switches the pad. */
    private boolean toggleTouch(MotionEvent event) {
        int action = event.getActionMasked(), index = event.getActionIndex();
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && toggleId < 0 &&
            toggleHit(event.getX(index), event.getY(index))) {
            toggleId = event.getPointerId(index);
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            return true;
        }
        if (toggleId < 0 || event.getPointerId(index) != toggleId) return action == MotionEvent.ACTION_MOVE && toggleId >= 0 && event.getPointerCount() == 1;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            toggleId = -1;
            if (toggleHit(event.getX(index), event.getY(index))) {
                userHidden = !userHidden;
                if (userHidden) extraShown = false;
                releaseAll();
                send();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) { toggleId = -1; return true; }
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

    private boolean visible(Button b) { return !compact || extraShown || !extraButton(b); }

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
        int corner = corner(x - dpadX, y - dpadY, dpadStep / 2, dpadStep * 1.5f + 6 * unit);
        if (corner >= 0) return (corner & 1) != 0 ? ((corner & 2) != 0 ? DPAD_RIGHT | DPAD_DOWN : DPAD_RIGHT | DPAD_UP)
            : ((corner & 2) != 0 ? DPAD_LEFT | DPAD_DOWN : DPAD_LEFT | DPAD_UP);
        corner = corner(x - faceX, y - faceY, faceSize / 2, faceStep + faceSize / 2 + 6 * unit);
        if (corner >= 0) return ((corner & 1) != 0 ? B : X) | ((corner & 2) != 0 ? A : Y);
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
            t.id = event.getPointerId(index); t.startX = t.x = t.lastX = x; t.startY = t.y = t.lastY = y;
            Button b = buttonAt(x, y, false);
            int chord = b == null ? chordAt(x, y) : 0;
            if (b != null || chord != 0) {
                t.kind = KIND_BUTTON; t.button = b; t.mask = b != null ? b.mask : chord; t.plain = false;
                if (t.mask == RT) {
                    long now = android.os.SystemClock.uptimeMillis();
                    /* While LT aims, RT throws: quick throws never latch. */
                    boolean aiming = false;
                    for (Touch o : touches) aiming |= o != t && o.id >= 0 && (o.mask & LT) != 0;
                    if (rtLatched) rtLatched = false;   // this press holds RT on until it lifts, then crouch ends
                    else if (aiming) rtUpTime = 0;
                    else if (now - rtUpTime <= LATCH_TAP_MS) { rtLatched = true; rtUpTime = 0; }
                    else t.plain = true;
                    performHapticFeedback(rtLatched ? HapticFeedbackConstants.LONG_PRESS : HapticFeedbackConstants.VIRTUAL_KEY);
                } else performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            } else if (x < stickSplit) {
                t.kind = KIND_STICK; stickX = x; stickY = y; moveX = moveY = 0;
            } else t.kind = KIND_LOOK;
            break;
        }
        case MotionEvent.ACTION_MOVE:
            for (int i = 0; i < event.getPointerCount(); ++i) {
                Touch t = touch(event.getPointerId(i));
                if (t == null) continue;
                t.x = event.getX(i); t.y = event.getY(i);
                if (t.kind == KIND_STICK) {
                    float dx = (t.x - stickX) / stickRadius, dy = (t.y - stickY) / stickRadius, len = (float) Math.hypot(dx, dy);
                    /* Past the rim the stick follows the thumb, so turning back answers at once. */
                    if (len > 1) { stickX += (dx - dx / len) * stickRadius; stickY += (dy - dy / len) * stickRadius; dx /= len; dy /= len; }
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
                    } else { lookDX += t.x - t.lastX; lookDY += t.y - t.lastY; queueFrame(); }
                } else if (t.kind == KIND_BUTTON && t.mask != 0 && ((t.mask & FACE) == t.mask || (t.mask & DPAD) == t.mask)) {
                    /* A finger slides between the face buttons (combat: strike, counter) button to button: a
                     * pair there only from where the finger lands, so a slide from X to Y never passes X+Y (a
                     * special combo takedown). Around the d-pad it slides through the corners too. */
                    if (t.button != null && t.button.hit(t.x, t.y, 4 * unit)) { t.lastX = t.x; t.lastY = t.y; continue; }
                    boolean face = (t.mask & FACE) != 0;
                    Button over = face ? buttonAt(t.x, t.y, true) : null;
                    int next = face ? (over != null ? over.mask : 0) : groupAt(DPAD, t.x, t.y);
                    if (next != 0 && next != t.mask) {
                        t.mask = next; t.button = button(next);
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        redraw = true;
                    }
                }
                t.lastX = t.x; t.lastY = t.y;
            }
            break;
        case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP: {
            Touch t = touch(event.getPointerId(index));
            if (t != null) {
                if (t.kind == KIND_STICK) moveX = moveY = 0;
                else if (t.kind == KIND_LOOK && minigame) lookX = lookY = 0;
                if (t.kind != KIND_LOOK || minigame) redraw = true;
                if (t.plain && t.mask == RT) rtUpTime = android.os.SystemClock.uptimeMillis();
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
            int percent = value == null ? 150 : Integer.parseInt(value.trim());
            return Math.max(25, Math.min(200, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 1.5f;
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

    /** The launcher's touch_layout (PORT_OPTION_TOUCH_LAYOUT): "complete" keeps every button, else compact. */
    private static boolean compactLayout() {
        String value = android.system.Os.getenv("PORT_OPTION_TOUCH_LAYOUT");
        return value == null || !"complete".equalsIgnoreCase(value.trim());
    }

    /** The camera stick from the finger's speed: about 3 units a frame turns at full tilt (at 100%). Full tilt is the
     *  game's top turn rate, which the launcher's camera_sensitivity sets for every controller (BmInput.ini,
     *  ArkhamConfig.cameraSpeed), so an ordinary swipe reaches it. */
    private void stepLook() {
        if (minigame) return;   // the camera finger sets the stick itself
        boolean looking = false;
        for (Touch t : touches) looking |= t.id >= 0 && t.kind == KIND_LOOK;
        float scale = lookSensitivity / (4.5f * unit);
        float targetX = clamp(lookDX * scale), targetY = clamp(-lookDY * scale * lookVertical);
        if (lookInvertY) targetY = -targetY;
        lookDX = lookDY = 0;
        float keep = looking ? 0.3f : 0.2f;   // light smoothing: the stick follows the finger within a frame or two
        lookX = lookX * keep + targetX * (1 - keep);
        lookY = lookY * keep + targetY * (1 - keep);
        if (Math.abs(lookX) < 0.01f) lookX = 0;
        if (Math.abs(lookY) < 0.01f) lookY = 0;
        send();
        if (looking || lookX != 0 || lookY != 0) queueFrame();
    }

    private static float clamp(float v) { return v > 1 ? 1 : v < -1 ? -1 : v; }

    private void send() {
        int mask = rtLatched ? RT : 0;
        for (Touch t : touches) if (t.id >= 0) mask |= t.mask;
        int lx = Math.round(moveX * 32767), ly = Math.round(moveY * 32767);
        int rx = Math.round(lookX * 32767), ry = Math.round(lookY * 32767);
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
        int held = rtLatched ? RT : 0;
        for (Touch t : touches) if (t.id >= 0) held |= t.mask;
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
        for (Button b : buttons) if (visible(b)) drawButton(canvas, b, (held & b.mask) != 0);
        if (rtLatched) {   // a dot under RT: crouch stays on
            Button rt = button(RT);
            paint.setStyle(Paint.Style.FILL); paintColor(0xE0FFFFFF);
            canvas.drawCircle(rt.x, rt.y + rt.h / 2 + 7 * unit, 3.5f * unit, paint);
        }
        /* Faint dots in the corners between face buttons: a finger there presses both. */
        paint.setStyle(Paint.Style.FILL); paintColor(0x40FFFFFF);
        for (int[] pair : FACE_PAIRS) {
            Button p = button(pair[0]), q = button(pair[1]);
            canvas.drawCircle((p.x + q.x) / 2, (p.y + q.y) / 2, 2.5f * unit, paint);
        }
        if (compact) drawMore(canvas);
    }

    /** Paint a colour with the launcher's opacity applied to its own alpha. */
    private void paintColor(int argb) {
        paint.setColor(argb);
        if (controlOpacity != 1f) paint.setAlpha(Math.round((argb >>> 24) * controlOpacity));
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

    private void drawButton(Canvas canvas, Button b, boolean pressed) {
        int fill = pressed ? (b.face ? (b.color & 0x00FFFFFF) | 0xC0000000 : 0x90FFFFFF) : 0x38000000;
        paint.setStyle(Paint.Style.FILL); paintColor(fill);
        if (b.round) canvas.drawCircle(b.x, b.y, b.w / 2, paint);
        else { rect.set(b.x - b.w / 2, b.y - b.h / 2, b.x + b.w / 2, b.y + b.h / 2); canvas.drawRoundRect(rect, 8 * unit, 8 * unit, paint); }
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * unit);
        paintColor(b.face ? (b.color & 0x00FFFFFF) | 0xB0000000 : 0x80FFFFFF);
        if (b.round) canvas.drawCircle(b.x, b.y, b.w / 2, paint);
        else canvas.drawRoundRect(rect, 8 * unit, 8 * unit, paint);
        paint.setStyle(Paint.Style.FILL);
        paintColor(pressed ? 0xFFFFFFFF : b.face ? (b.color & 0x00FFFFFF) | 0xD0000000 : 0xB0FFFFFF);
        float size = b.label.length() > 2 ? 11 * unit : b.face ? 24 * unit : 15 * unit;
        paint.setTextSize(size);
        canvas.drawText(b.label, b.x, b.y + size * 0.36f, paint);
    }
}
