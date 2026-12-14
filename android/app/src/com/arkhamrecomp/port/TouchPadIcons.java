package com.arkhamrecomp.port;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Vector icon drawing for Contextual touch controls (no Xbox letters). */
final class TouchPadIcons {
    private static final int START = 0x10, BACK = 0x20, RTHUMB = 0x80;
    private static final int LB = 0x100, RB = 0x200, A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;
    private static final int RT = 0x20000;

    private TouchPadIcons() {}

    /** Draws the icon for a standard button mask in contextual layout. */
    static void drawButtonIcon(Canvas canvas, Paint paint, Path path, RectF rect, int mask, float cx, float cy, float r, float u) {
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        float s = r * 0.56f;
        switch (mask) {
        case X: // Strike: impact fist / stylized punch burst
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.4f * u);
            path.reset();
            path.moveTo(cx - s * 0.7f, cy + s * 0.25f);
            path.lineTo(cx - s * 0.7f, cy - s * 0.35f);
            path.lineTo(cx + s * 0.45f, cy - s * 0.35f);
            path.lineTo(cx + s * 0.7f, cy);
            path.lineTo(cx + s * 0.45f, cy + s * 0.45f);
            path.lineTo(cx - s * 0.5f, cy + s * 0.45f);
            path.close();
            canvas.drawPath(path, paint);
            // Knuckle lines
            canvas.drawLine(cx - s * 0.25f, cy - s * 0.35f, cx - s * 0.25f, cy + s * 0.05f, paint);
            canvas.drawLine(cx + s * 0.12f, cy - s * 0.35f, cx + s * 0.12f, cy + s * 0.05f, paint);
            break;
        case Y: // Counter: Arkham counter lightning bolt
            paint.setStyle(Paint.Style.FILL_AND_STROKE);
            paint.setStrokeWidth(1.4f * u);
            path.reset();
            path.moveTo(cx + s * 0.15f, cy - s * 0.85f);
            path.lineTo(cx - s * 0.55f, cy + s * 0.08f);
            path.lineTo(cx - s * 0.02f, cy + s * 0.08f);
            path.lineTo(cx - s * 0.18f, cy + s * 0.85f);
            path.lineTo(cx + s * 0.55f, cy - s * 0.08f);
            path.lineTo(cx + s * 0.02f, cy - s * 0.08f);
            path.close();
            canvas.drawPath(path, paint);
            break;
        case B: // Cape stun: bat-wing sweep
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.4f * u);
            path.reset();
            path.moveTo(cx - s * 0.85f, cy - s * 0.25f);
            path.quadTo(cx - s * 0.35f, cy - s * 0.75f, cx, cy - s * 0.15f);
            path.quadTo(cx + s * 0.35f, cy - s * 0.75f, cx + s * 0.85f, cy - s * 0.25f);
            path.lineTo(cx + s * 0.55f, cy + s * 0.45f);
            path.quadTo(cx + s * 0.25f, cy + s * 0.15f, cx, cy + s * 0.55f);
            path.quadTo(cx - s * 0.25f, cy + s * 0.15f, cx - s * 0.55f, cy + s * 0.45f);
            path.close();
            canvas.drawPath(path, paint);
            break;
        case A: // Run / Evade / Glide: double forward chevron
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.6f * u);
            for (int k = -1; k <= 1; k += 2) {
                float ox = cx + k * s * 0.28f;
                path.reset();
                path.moveTo(ox - s * 0.28f, cy - s * 0.52f);
                path.lineTo(ox + s * 0.28f, cy);
                path.lineTo(ox - s * 0.28f, cy + s * 0.52f);
                canvas.drawPath(path, paint);
            }
            break;
        case RB: // Grapnel: upward hook + arrow
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.4f * u);
            canvas.drawLine(cx - s * 0.55f, cy + s * 0.55f, cx + s * 0.48f, cy - s * 0.48f, paint);
            path.reset();
            path.moveTo(cx - s * 0.1f, cy - s * 0.55f);
            path.lineTo(cx + s * 0.55f, cy - s * 0.55f);
            path.lineTo(cx + s * 0.55f, cy + s * 0.1f);
            canvas.drawPath(path, paint);
            break;
        case LB: // Detective mode: eye outline + pupil
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.2f * u);
            path.reset();
            path.moveTo(cx - s * 0.85f, cy);
            path.quadTo(cx, cy - s * 0.72f, cx + s * 0.85f, cy);
            path.quadTo(cx, cy + s * 0.72f, cx - s * 0.85f, cy);
            path.close();
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, s * 0.24f, paint);
            break;
        case RT: // Crouch: downward chevron + ground line
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.4f * u);
            path.reset();
            path.moveTo(cx - s * 0.58f, cy - s * 0.28f);
            path.lineTo(cx, cy + s * 0.28f);
            path.lineTo(cx + s * 0.58f, cy - s * 0.28f);
            canvas.drawPath(path, paint);
            canvas.drawLine(cx - s * 0.55f, cy + s * 0.55f, cx + s * 0.55f, cy + s * 0.55f, paint);
            break;
        case RTHUMB: // Zoom (RS): magnifying glass
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.2f * u);
            canvas.drawCircle(cx - s * 0.14f, cy - s * 0.14f, s * 0.45f, paint);
            canvas.drawLine(cx + s * 0.18f, cy + s * 0.18f, cx + s * 0.65f, cy + s * 0.65f, paint);
            break;
        case START: // Pause: two vertical bars
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.6f * u);
            canvas.drawLine(cx - s * 0.32f, cy - s * 0.48f, cx - s * 0.32f, cy + s * 0.48f, paint);
            canvas.drawLine(cx + s * 0.32f, cy - s * 0.48f, cx + s * 0.32f, cy + s * 0.48f, paint);
            break;
        case BACK: // Map: folded 3-panel map
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.0f * u);
            path.reset();
            path.moveTo(cx - s * 0.72f, cy - s * 0.38f);
            path.lineTo(cx - s * 0.22f, cy - s * 0.52f);
            path.lineTo(cx + s * 0.22f, cy - s * 0.32f);
            path.lineTo(cx + s * 0.72f, cy - s * 0.48f);
            path.lineTo(cx + s * 0.72f, cy + s * 0.38f);
            path.lineTo(cx + s * 0.22f, cy + s * 0.52f);
            path.lineTo(cx - s * 0.22f, cy + s * 0.32f);
            path.lineTo(cx - s * 0.72f, cy + s * 0.48f);
            path.close();
            canvas.drawPath(path, paint);
            canvas.drawLine(cx - s * 0.22f, cy - s * 0.52f, cx - s * 0.22f, cy + s * 0.32f, paint);
            canvas.drawLine(cx + s * 0.22f, cy - s * 0.32f, cx + s * 0.22f, cy + s * 0.52f, paint);
            break;
        default:
            break;
        }
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStrokeJoin(Paint.Join.MITER);
    }

    /** Draws a stylized Batarang for the GADGET button. */
    static void drawBatarang(Canvas canvas, Paint paint, Path path, float cx, float cy, float r, float u) {
        float s = r * 0.65f;
        paint.setStyle(Paint.Style.FILL_AND_STROKE);
        paint.setStrokeWidth(1.4f * u);
        paint.setStrokeJoin(Paint.Join.ROUND);
        path.reset();
        path.moveTo(cx - s * 0.92f, cy - s * 0.15f);
        path.quadTo(cx - s * 0.35f, cy - s * 0.55f, cx - s * 0.12f, cy - s * 0.15f);
        path.lineTo(cx, cy - s * 0.45f);
        path.lineTo(cx + s * 0.12f, cy - s * 0.15f);
        path.quadTo(cx + s * 0.35f, cy - s * 0.55f, cx + s * 0.92f, cy - s * 0.15f);
        path.quadTo(cx + s * 0.45f, cy + s * 0.15f, cx + s * 0.28f, cy + s * 0.42f);
        path.quadTo(cx + s * 0.12f, cy + s * 0.15f, cx, cy + s * 0.48f);
        path.quadTo(cx - s * 0.12f, cy + s * 0.15f, cx - s * 0.28f, cy + s * 0.42f);
        path.quadTo(cx - s * 0.45f, cy + s * 0.15f, cx - s * 0.92f, cy - s * 0.15f);
        path.close();
        canvas.drawPath(path, paint);
        paint.setStrokeJoin(Paint.Join.MITER);
    }

    /** Draws the 8-spoke wheel glyph for the gadget wheel button. */
    static void drawWheelGlyph(Canvas canvas, Paint paint, float cx, float cy, float r, float u) {
        float s = r * 0.52f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.0f * u);
        canvas.drawCircle(cx, cy, s, paint);
        canvas.drawCircle(cx, cy, s * 0.32f, paint);
        canvas.drawLine(cx, cy - s, cx, cy - s * 0.32f, paint);
        canvas.drawLine(cx, cy + s * 0.32f, cx, cy + s, paint);
        canvas.drawLine(cx - s, cy, cx - s * 0.32f, cy, paint);
        canvas.drawLine(cx + s * 0.32f, cy, cx + s, cy, paint);
    }

    /** Draws a reticle for primary aim fire (RT). */
    static void drawReticle(Canvas canvas, Paint paint, float cx, float cy, float r, float u) {
        float s = r * 0.55f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.2f * u);
        canvas.drawCircle(cx, cy, s * 0.65f, paint);
        canvas.drawLine(cx, cy - s, cx, cy - s * 0.35f, paint);
        canvas.drawLine(cx, cy + s * 0.35f, cx, cy + s, paint);
        canvas.drawLine(cx - s, cy, cx - s * 0.35f, cy, paint);
        canvas.drawLine(cx + s * 0.35f, cy, cx + s, cy, paint);
    }

    /** Draws an X cancel icon. */
    static void drawCancel(Canvas canvas, Paint paint, float cx, float cy, float r, float u) {
        float s = r * 0.42f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.6f * u);
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(cx - s, cy - s, cx + s, cy + s, paint);
        canvas.drawLine(cx + s, cy - s, cx - s, cy + s, paint);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }
}
