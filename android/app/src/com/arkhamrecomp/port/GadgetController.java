package com.arkhamrecomp.port;

/** Pure-Java state machine for Batman: Arkham City's two-control gadget system:
 *  - GADGET button: tap = quickfire Batarang (LT), 4-way flick = quickfire Gel/Batclaw/REC/Freeze,
 *    hold (>180 ms) = Aim mode (LT held, same thumb steers camera; fire via separate RT/RB buttons or on release).
 *  - WHEEL button: hold + single slide into 8 radial sectors (4 cardinal + 4 diagonal D-pad) + release equips gadget. */
final class GadgetController {
    static final int DPAD_UP = 0x1, DPAD_DOWN = 0x2, DPAD_LEFT = 0x4, DPAD_RIGHT = 0x8;
    static final int RB = 0x200, B = 0x2000, X = 0x4000, Y = 0x8000, LT = 0x10000, RT = 0x20000;

    static final int HAPTIC_TAP = 1, HAPTIC_AIM = 2, HAPTIC_SECTOR = 3;

    /** Default pulse timings chosen for 30+ FPS XInput polling (triggers are not latched in host). */
    static final long QUICKFIRE_HOLD_MS = 70;
    static final long DOUBLE_TAP_HOLD_MS = 65;
    static final long DOUBLE_TAP_GAP_MS = 65;
    static final long DPAD_HOLD_MS = 60;
    static final long AIM_HOLD_MS = 180;

    /** 8 radial sectors clockwise starting from North (Up). */
    static final int[] WHEEL_MASKS = {
        DPAD_UP,
        DPAD_UP | DPAD_RIGHT,
        DPAD_RIGHT,
        DPAD_DOWN | DPAD_RIGHT,
        DPAD_DOWN,
        DPAD_DOWN | DPAD_LEFT,
        DPAD_LEFT,
        DPAD_UP | DPAD_LEFT,
    };

    interface Sink {
        void pulse(int mask, long nowMs, long durationMs);
        void doubleTap(int mask, long nowMs, long holdMs, long gapMs);
        void fireAndRelease(int aimMask, int fireMask, long nowMs, long fireMs);
        void onAimLook(float dx, float dy);
        void onHaptic(int kind);
    }

    static final int STATE_IDLE = 0, STATE_PENDING = 1, STATE_FLICK_DONE = 2, STATE_AIMING = 3;

    private final Sink sink;
    private final boolean fireOnRelease;
    private float flickDist = 26f;
    private float wheelDeadzone = 18f;
    private float cancelX, cancelY, cancelRadius;

    private int state = STATE_IDLE;
    private long downTimeMs;
    private float startX, startY, lastX, lastY;
    private boolean overCancel;
    private boolean aimPrimaryHeld, aimSecondaryHeld;

    private boolean wheelOpen;
    private float wheelCenterX, wheelCenterY;
    private int wheelSector = -1;

    GadgetController(Sink sink, boolean fireOnRelease) {
        this.sink = sink;
        this.fireOnRelease = fireOnRelease;
    }

    void setThresholds(float flickDist, float wheelDeadzone) {
        this.flickDist = flickDist;
        this.wheelDeadzone = wheelDeadzone;
    }

    void setCancelZone(float x, float y, float radius) {
        cancelX = x;
        cancelY = y;
        cancelRadius = radius;
    }

    void onGadgetDown(float x, float y, long nowMs) {
        state = STATE_PENDING;
        downTimeMs = nowMs;
        startX = lastX = x;
        startY = lastY = y;
        overCancel = false;
    }

    /** Called when the hold timer expires (at downTimeMs + AIM_HOLD_MS). Returns true if it entered AIMING. */
    boolean onGadgetTick(long nowMs) {
        if (state == STATE_PENDING && nowMs - downTimeMs >= AIM_HOLD_MS) {
            enterAim();
            return true;
        }
        return false;
    }

    void onGadgetMove(float x, float y, long nowMs) {
        float dx = x - lastX, dy = y - lastY;
        lastX = x;
        lastY = y;
        if (state == STATE_PENDING) {
            if (nowMs - downTimeMs >= AIM_HOLD_MS) {
                enterAim();
            } else {
                float ox = x - startX, oy = y - startY;
                if ((float) Math.hypot(ox, oy) >= flickDist) {
                    commitFlick(ox, oy, nowMs);
                    return;
                }
            }
        }
        if (state == STATE_AIMING) {
            if (fireOnRelease && cancelRadius > 0) {
                float cx = x - cancelX, cy = y - cancelY;
                overCancel = (float) Math.hypot(cx, cy) <= cancelRadius;
            } else {
                overCancel = false;
            }
            if (!overCancel) sink.onAimLook(dx, dy);
        }
    }

    void onGadgetUp(long nowMs) {
        if (state == STATE_PENDING) {
            // Quick tap -> Batarang (LT).
            sink.pulse(LT, nowMs, QUICKFIRE_HOLD_MS);
            sink.onHaptic(HAPTIC_TAP);
        } else if (state == STATE_AIMING) {
            if (fireOnRelease && !overCancel && !aimPrimaryHeld && !aimSecondaryHeld) {
                sink.fireAndRelease(LT, RT, nowMs, QUICKFIRE_HOLD_MS);
                sink.onHaptic(HAPTIC_TAP);
            }
        }
        state = STATE_IDLE;
        overCancel = false;
        aimPrimaryHeld = false;
        aimSecondaryHeld = false;
    }

    void onAimPrimary(boolean down) {
        aimPrimaryHeld = down && state == STATE_AIMING;
        if (aimPrimaryHeld) sink.onHaptic(HAPTIC_TAP);
    }

    void onAimSecondary(boolean down) {
        aimSecondaryHeld = down && state == STATE_AIMING;
        if (aimSecondaryHeld) sink.onHaptic(HAPTIC_TAP);
    }

    void onWheelDown(float centerX, float centerY) {
        wheelOpen = true;
        wheelCenterX = centerX;
        wheelCenterY = centerY;
        wheelSector = -1;
        sink.onHaptic(HAPTIC_TAP);
    }

    /** Updates active 8-way sector. Returns true if the highlighted sector changed. */
    boolean onWheelMove(float x, float y) {
        if (!wheelOpen) return false;
        float dx = x - wheelCenterX, dy = y - wheelCenterY;
        int next;
        if ((float) Math.hypot(dx, dy) < wheelDeadzone) {
            next = -1;
        } else {
            // Angle clockwise from North (-Y): 0 = Up, 1 = Up-Right, 2 = Right, ...
            double angle = Math.atan2(dx, -dy);
            if (angle < 0) angle += 2 * Math.PI;
            next = (int) Math.floor((angle + Math.PI / 8.0) / (Math.PI / 4.0)) & 7;
        }
        if (next == wheelSector) return false;
        wheelSector = next;
        if (next >= 0) sink.onHaptic(HAPTIC_SECTOR);
        return true;
    }

    void onWheelUp(long nowMs) {
        if (wheelOpen && wheelSector >= 0 && wheelSector < WHEEL_MASKS.length) {
            sink.pulse(WHEEL_MASKS[wheelSector], nowMs, DPAD_HOLD_MS);
            sink.onHaptic(HAPTIC_TAP);
        }
        wheelOpen = false;
        wheelSector = -1;
    }

    void reset() {
        state = STATE_IDLE;
        overCancel = false;
        aimPrimaryHeld = false;
        aimSecondaryHeld = false;
        wheelOpen = false;
        wheelSector = -1;
    }

    private void enterAim() {
        state = STATE_AIMING;
        sink.onHaptic(HAPTIC_AIM);
    }

    private void commitFlick(float ox, float oy, long nowMs) {
        state = STATE_FLICK_DONE;
        if (Math.abs(ox) >= Math.abs(oy)) {
            if (ox < 0) {
                // Flick left: Explosive Gel (LT+X).
                sink.pulse(LT | X, nowMs, QUICKFIRE_HOLD_MS);
            } else {
                // Flick right: REC (LT+B).
                sink.pulse(LT | B, nowMs, QUICKFIRE_HOLD_MS);
            }
        } else {
            if (oy < 0) {
                // Flick up: Batclaw (LT+Y).
                sink.pulse(LT | Y, nowMs, QUICKFIRE_HOLD_MS);
            } else {
                // Flick down: Freeze Blast (RT double-tap).
                sink.doubleTap(RT, nowMs, DOUBLE_TAP_HOLD_MS, DOUBLE_TAP_GAP_MS);
            }
        }
        sink.onHaptic(HAPTIC_TAP);
    }

    /** Returns the continuously held XInput mask from aiming and aim-fire buttons. */
    int heldMask() {
        if (state != STATE_AIMING) return 0;
        int m = LT;
        if (aimPrimaryHeld) m |= RT;
        if (aimSecondaryHeld) m |= RB;
        return m;
    }

    int state() { return state; }
    boolean isAiming() { return state == STATE_AIMING; }
    boolean isOverCancel() { return overCancel; }
    boolean fireOnRelease() { return fireOnRelease; }
    boolean isWheelOpen() { return wheelOpen; }
    int wheelSector() { return wheelSector; }
    float wheelCenterX() { return wheelCenterX; }
    float wheelCenterY() { return wheelCenterY; }
}
