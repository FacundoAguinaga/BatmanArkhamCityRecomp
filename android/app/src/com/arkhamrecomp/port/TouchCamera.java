package com.arkhamrecomp.port;

/** Converts finger movement deltas into an XInput right-stick deflection for UE3 camera look.
 *  This is the original port's algorithm (as still used by the Arkham Asylum port): frame-based,
 *  intentionally not normalized by frame dt, so the feel matches the original on every display.
 *  About 7 units of finger travel per display frame turns at full rate (at 100% sensitivity). */
final class TouchCamera {
    private float lookX, lookY;

    void reset() {
        lookX = lookY = 0f;
    }

    /** Backwards-compatible overload (inertia is ignored: the original algorithm has no release coast
     *  beyond the faster decay once the finger lifts). */
    boolean step(long timeNanos, float dx, float dy, float unit, float sensitivity, float vertical,
                 boolean invertY, boolean fingerDown) {
        return step(timeNanos, dx, dy, unit, sensitivity, vertical, invertY, fingerDown, 0f);
    }

    /** Advances one display frame with accumulated pixel deltas (dx, dy) and returns true while active.
     *  timeNanos and inertia are accepted for call-site compatibility and ignored, as in the original. */
    boolean step(long timeNanos, float dx, float dy, float unit, float sensitivity, float vertical,
                 boolean invertY, boolean fingerDown, float inertia) {
        float scale = sensitivity / (7f * unit);
        float targetX = clamp(dx * scale);
        float targetY = clamp(-dy * scale * vertical);
        if (invertY) targetY = -targetY;
        float keep = fingerDown ? 0.45f : 0.2f;
        lookX = lookX * keep + targetX * (1f - keep);
        lookY = lookY * keep + targetY * (1f - keep);
        if (Math.abs(lookX) < 0.01f) lookX = 0f;
        if (Math.abs(lookY) < 0.01f) lookY = 0f;
        return fingerDown || lookX != 0f || lookY != 0f;
    }

    private static float clamp(float v) {
        return v > 1f ? 1f : v < -1f ? -1f : v;
    }

    float x() { return lookX; }
    float y() { return lookY; }
}
