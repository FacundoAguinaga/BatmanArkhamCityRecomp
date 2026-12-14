package com.arkhamrecomp.port;

/** Single-thumb Dive Bomb gesture: holding A glides, sliding onto the Dive target holds A+RT,
 *  and sliding back toward A releases RT to pull up smoothly without breaking glide. */
final class DiveSlide {
    private boolean tracking;
    private boolean diving;
    private float targetX, targetY, targetRadius;

    void setTarget(float x, float y, float radius) {
        targetX = x;
        targetY = y;
        targetRadius = radius;
    }

    void start() {
        tracking = true;
        diving = false;
    }

    /** Updates dive state for the A finger's current position. Returns true when diving state toggled. */
    boolean update(float x, float y) {
        if (!tracking) return false;
        float dx = x - targetX, dy = y - targetY;
        float dist = (float) Math.hypot(dx, dy);
        // Hysteresis prevents jitter at the rim of the dive target.
        boolean next = diving ? dist <= targetRadius * 1.35f : dist <= targetRadius;
        if (next == diving) return false;
        diving = next;
        return true;
    }

    void stop() {
        tracking = false;
        diving = false;
    }

    boolean isTracking() { return tracking; }
    boolean isDiving() { return diving; }
    float targetX() { return targetX; }
    float targetY() { return targetY; }
    float targetRadius() { return targetRadius; }
}
