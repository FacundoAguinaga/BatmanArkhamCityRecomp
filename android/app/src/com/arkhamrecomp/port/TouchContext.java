package com.arkhamrecomp.port;

/** Contextual visibility & dimming model for the 2-thumb Arkham City touch layout.
 *  Phase 3 uses input heuristics (combat timer + Detective toggle + Aim state);
 *  Phase 4 can supply authoritative native signals via setNativeCombat / setNativeGlide. */
final class TouchContext {
    static final int DPAD_UP = 0x1, DPAD_DOWN = 0x2, DPAD_LEFT = 0x4, DPAD_RIGHT = 0x8;
    static final int START = 0x10, BACK = 0x20, LTHUMB = 0x40, RTHUMB = 0x80;
    static final int LB = 0x100, RB = 0x200, A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;
    static final int LT = 0x10000, RT = 0x20000;

    static final int MODE_EXPLORE = 0, MODE_COMBAT = 1, MODE_AIM = 2, MODE_DETECTIVE = 3;

    static final long DEFAULT_COMBAT_HOLD_MS = 5000;

    private final float combatDimAlpha;
    private final long combatHoldMs;
    private long lastCombatMs = -1;
    private boolean detectiveActive;
    private boolean aiming;
    /** Optional native overrides (Phase 4). Null means fall back to heuristics. */
    private Boolean nativeCombat;
    private Boolean nativeDetective;
    private boolean nativeCrouch;
    private boolean nativeGlide;

    TouchContext(float combatDimAlpha) {
        this(combatDimAlpha, DEFAULT_COMBAT_HOLD_MS);
    }

    TouchContext(float combatDimAlpha, long combatHoldMs) {
        this.combatDimAlpha = Math.max(0f, Math.min(1f, combatDimAlpha));
        this.combatHoldMs = combatHoldMs;
    }

    /** Record a combat-relevant button press (Strike X, Counter Y, Cape B, or face chord). */
    void onCombatInput(long nowMs) {
        lastCombatMs = nowMs;
    }

    void onDetectiveToggle() {
        detectiveActive = !detectiveActive;
    }

    void setAiming(boolean aiming) {
        this.aiming = aiming;
    }

    void setNativeCombat(Boolean inCombat) {
        this.nativeCombat = inCombat;
    }

    void setNativeDetective(Boolean active) {
        this.nativeDetective = active;
    }

    void setNativeCrouch(boolean crouched) {
        this.nativeCrouch = crouched;
    }

    void setNativeGlide(boolean gliding) {
        this.nativeGlide = gliding;
    }

    void reset() {
        lastCombatMs = -1;
        detectiveActive = false;
        aiming = false;
        nativeCrouch = false;
        nativeGlide = false;
    }

    boolean isDetectiveActive() {
        return nativeDetective != null ? nativeDetective : detectiveActive;
    }

    boolean isCrouched() {
        return nativeCrouch;
    }

    boolean isGliding() {
        return nativeGlide;
    }

    boolean isInCombat(long nowMs) {
        if (nativeCombat != null) return nativeCombat;
        return lastCombatMs >= 0 && (nowMs - lastCombatMs) < combatHoldMs;
    }

    /** Timestamp when heuristic combat mode expires, or -1 if not counting down. */
    long combatEndMs(long nowMs) {
        if (nativeCombat != null || lastCombatMs < 0) return -1;
        long end = lastCombatMs + combatHoldMs;
        return nowMs < end ? end : -1;
    }

    int mode(long nowMs) {
        if (aiming) return MODE_AIM;
        if (isInCombat(nowMs)) return MODE_COMBAT;
        if (isDetectiveActive()) return MODE_DETECTIVE;
        return MODE_EXPLORE;
    }

    /** Opacity multiplier (0..1) for a standard button mask in contextual mode.
     *  - RT (crouch) stays at 1.0 in combat for Ground Takedown (RT+Y).
     *  - Secondary buttons (RB, LB, BACK, START) dim to combatDimAlpha in combat (0 = hidden).
     *  - RTHUMB (RS zoom) is shown only while Detective mode is active.
     *  - During Aim, non-aim buttons dim strongly to prevent accidental taps. */
    float buttonAlpha(int mask, long nowMs) {
        if (mask == RTHUMB) {
            return (!aiming && isDetectiveActive()) ? 1f : 0f;
        }
        if (aiming) {
            return Math.min(combatDimAlpha, 0.15f);
        }
        if (isInCombat(nowMs)) {
            if (mask == RB || mask == LB || mask == BACK || mask == START) {
                return combatDimAlpha;
            }
        }
        return 1f;
    }

    /** Whether a button can receive touches in contextual mode (0 alpha means hidden). */
    boolean isButtonInteractive(int mask, long nowMs) {
        return buttonAlpha(mask, nowMs) > 0.001f;
    }
}
