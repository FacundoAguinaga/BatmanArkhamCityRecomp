package com.arkhamrecomp.port;

/** Converts finger movement deltas into an XInput right-stick deflection for UE3 camera look.
 *  Normalizes by actual frame dt (so 60/90/120 Hz displays feel identical), lifts past UE3's
 *  0.20 right-stick deadzone, and supports smooth release inertia after fast flicks. */
final class TouchCamera {
    /** Matches XboxTypeS_RightX/Y DeadZone=0.2 in BmInput.ini, with a tiny margin. */
    static final float UE3_DEADZONE = 0.21f;
    static final float MIN_DT_SEC = 0.004f;
    static final float MAX_DT_SEC = 0.050f;
    static final float REF_FPS = 60f;

    private float lookX, lookY;
    private long lastFrameNanos;

    void reset() {
        lookX = lookY = 0f;
        lastFrameNanos = 0L;
    }

    /** Backwards-compatible overload with default 50% release inertia. */
    boolean step(long timeNanos, float dx, float dy, float unit, float sensitivity, float vertical,
                 boolean invertY, boolean fingerDown) {
        return step(timeNanos, dx, dy, unit, sensitivity, vertical, invertY, fingerDown, 0.50f);
    }

    /** Advances one display frame with accumulated pixel deltas (dx, dy) and returns true while active.
     *  @param inertia 0..1 release coasting strength (0 = instant stop, 1 = long flick glide). */
    boolean step(long timeNanos, float dx, float dy, float unit, float sensitivity, float vertical,
                 boolean invertY, boolean fingerDown, float inertia) {
        float dt = (lastFrameNanos > 0L && timeNanos > lastFrameNanos)
            ? (timeNanos - lastFrameNanos) * 1e-9f : (1f / REF_FPS);
        lastFrameNanos = timeNanos;
        if (dt < MIN_DT_SEC) dt = MIN_DT_SEC;
        else if (dt > MAX_DT_SEC) dt = MAX_DT_SEC;

        float frames = dt * REF_FPS;
        float timeScale = 1f / frames;
        // Linear, unaccelerated mapping so slow and fast swipes scale predictably.
        float denom = Math.max(1f, 12.0f * unit);
        float rawX = (dx * timeScale * sensitivity) / denom;
        float rawY = (-dy * timeScale * sensitivity * vertical) / denom;
        if (invertY) rawY = -rawY;

        float mag = (float) Math.hypot(rawX, rawY);
        float targetX = 0f, targetY = 0f;
        if (mag > 0.002f) {
            float clamped = Math.min(1f, mag);
            // Strictly linear above UE3's 0.20 deadzone (no sudden acceleration).
            float outMag = UE3_DEADZONE + (1f - UE3_DEADZONE) * clamped;
            targetX = (rawX / mag) * outMag;
            targetY = (rawY / mag) * outMag;
        }

        if (mag > 0.002f) {
            // Immediate response from rest so frame 1 clears UE3's deadzone; light smoothing while moving.
            float keep = (lookX == 0f && lookY == 0f) ? 0f : (float) Math.pow(0.20, frames);
            lookX = lookX * keep + targetX * (1f - keep);
            lookY = lookY * keep + targetY * (1f - keep);
        } else if (fingerDown) {
            // Thumb resting on screen stops quickly for precision aiming.
            float keep = (float) Math.pow(0.12, frames);
            lookX *= keep;
            lookY *= keep;
        } else {
            // Finger lifted after a swipe: smooth dt-normalized release inertia.
            float clampedInertia = Math.max(0f, Math.min(1f, inertia));
            float baseDecay = 0.08f + 0.84f * clampedInertia; // 0.08 (off) .. 0.92 (max)
            float keep = (float) Math.pow(baseDecay, frames);
            lookX *= keep;
            lookY *= keep;
        }

        float curMag = (float) Math.hypot(lookX, lookY);
        if (mag <= 0.002f && curMag < UE3_DEADZONE * 0.95f) {
            lookX = lookY = 0f;
        }
        return fingerDown || lookX != 0f || lookY != 0f;
    }

    float x() { return lookX; }
    float y() { return lookY; }
}
