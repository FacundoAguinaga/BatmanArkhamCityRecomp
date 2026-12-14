package com.arkhamrecomp.port;

/** Pure-Java storage for per-control contextual layout offsets (normalized to screen size) and scale.
 *  Serializes cleanly to a compact string for SharedPreferences persistence. */
final class TouchPadConfig {
    static final int ITEM_STICK = 0, ITEM_FACE = 1, ITEM_GADGET = 2, ITEM_WHEEL = 3;
    static final int ITEM_RT = 4, ITEM_RB = 5, ITEM_LB = 6, ITEM_RS = 7, ITEM_START = 8, ITEM_BACK = 9;
    static final int ITEM_AIM_FIRE = 10, ITEM_AIM_SEC = 11;
    static final int COUNT = 12;

    static final float MIN_SCALE = 0.70f, MAX_SCALE = 1.50f;

    static final String[] LABELS = {
        "Stick", "Combate", "Gadget", "Rueda",
        "Agachar", "Garfio", "Detective", "Zoom", "Pausa", "Mapa",
        "Disparo", "Secund."
    };

    private final float[] dx = new float[COUNT];
    private final float[] dy = new float[COUNT];
    private final float[] scale = new float[COUNT];

    TouchPadConfig() {
        reset();
    }

    void reset() {
        for (int i = 0; i < COUNT; ++i) {
            dx[i] = 0f;
            dy[i] = 0f;
            scale[i] = 1f;
        }
    }

    float dx(int id) { return valid(id) ? dx[id] : 0f; }
    float dy(int id) { return valid(id) ? dy[id] : 0f; }
    float scale(int id) { return valid(id) ? scale[id] : 1f; }

    void nudge(int id, float deltaXNorm, float deltaYNorm) {
        if (!valid(id)) return;
        dx[id] = clamp(dx[id] + deltaXNorm, -0.45f, 0.45f);
        dy[id] = clamp(dy[id] + deltaYNorm, -0.45f, 0.45f);
    }

    void adjustScale(int id, float delta) {
        if (!valid(id)) return;
        scale[id] = clamp(scale[id] + delta, MIN_SCALE, MAX_SCALE);
    }

    String encode() {
        StringBuilder sb = new StringBuilder(COUNT * 24);
        for (int i = 0; i < COUNT; ++i) {
            if (i > 0) sb.append(';');
            sb.append(Math.round(dx[i] * 10000f))
              .append(',').append(Math.round(dy[i] * 10000f))
              .append(',').append(Math.round(scale[i] * 100f));
        }
        return sb.toString();
    }

    void decode(String encoded) {
        reset();
        if (encoded == null || encoded.isEmpty()) return;
        String[] entries = encoded.split(";");
        int n = Math.min(COUNT, entries.length);
        for (int i = 0; i < n; ++i) {
            String[] parts = entries[i].split(",");
            if (parts.length != 3) continue;
            try {
                dx[i] = clamp(Integer.parseInt(parts[0]) / 10000f, -0.45f, 0.45f);
                dy[i] = clamp(Integer.parseInt(parts[1]) / 10000f, -0.45f, 0.45f);
                scale[i] = clamp(Integer.parseInt(parts[2]) / 100f, MIN_SCALE, MAX_SCALE);
            } catch (NumberFormatException ignored) {}
        }
    }

    private static boolean valid(int id) { return id >= 0 && id < COUNT; }
    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }
}
