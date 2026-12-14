package com.arkhamrecomp.port;

/** Timed XInput button/trigger pulse queue for touch gestures.
 *  Digital buttons are latched by the native host, but analog triggers (LT/RT) are not,
 *  so quickfire pulses and double-taps must stay held across at least two 30 FPS frames (~65-70 ms). */
final class PulseQueue {
    static final int MAX_STEPS = 8;

    private final int[] masks = new int[MAX_STEPS];
    private final long[] ends = new long[MAX_STEPS];
    private int head, tail;

    /** Enqueues a single hold pulse (durationMs > 0), replacing any pending sequence. */
    void pulse(int mask, long nowMs, long durationMs) {
        clear();
        append(mask, nowMs + durationMs);
    }

    /** Enqueues a double-tap sequence (mask ON -> 0 OFF -> mask ON), replacing any pending sequence. */
    void doubleTap(int mask, long nowMs, long holdMs, long gapMs) {
        clear();
        long t1 = nowMs + holdMs;
        long t2 = t1 + gapMs;
        long t3 = t2 + holdMs;
        append(mask, t1);
        append(0, t2);
        append(mask, t3);
    }

    /** Enqueues a release-fire sequence: keeps aimMask + fireMask held for fireMs, then releases both. */
    void fireAndRelease(int aimMask, int fireMask, long nowMs, long fireMs) {
        clear();
        append(aimMask | fireMask, nowMs + fireMs);
    }

    void clear() {
        head = tail = 0;
    }

    private void append(int mask, long endMs) {
        if (tail >= MAX_STEPS) return;
        masks[tail] = mask;
        ends[tail] = endMs;
        ++tail;
    }

    /** Advances past expired steps and returns the active bitmask at nowMs (0 when idle). */
    int maskAt(long nowMs) {
        while (head < tail && nowMs >= ends[head]) ++head;
        if (head >= tail) {
            head = tail = 0;
            return 0;
        }
        return masks[head];
    }

    /** Returns the timestamp of the next step transition, or -1 if the queue is idle. */
    long nextChangeMs(long nowMs) {
        while (head < tail && nowMs >= ends[head]) ++head;
        if (head >= tail) {
            head = tail = 0;
            return -1;
        }
        return ends[head];
    }

    boolean isActive(long nowMs) {
        return nextChangeMs(nowMs) >= 0;
    }
}
