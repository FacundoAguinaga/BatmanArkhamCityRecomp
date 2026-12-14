"""Host unit tests for the contextual two-thumb touch controls (PulseQueue, GadgetController, DiveSlide, TouchContext) and port.json options."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PORT_JAVA = ROOT / 'android/app/src/com/arkhamrecomp/port'


def _java_tool(name: str) -> str:
    java_home = os.environ.get('JAVA_HOME')
    if java_home:
        for suffix in ('', '.exe'):
            candidate = Path(java_home) / 'bin' / f'{name}{suffix}'
            if candidate.exists():
                return str(candidate)
    found = shutil.which(name)
    if not found:
        raise RuntimeError(f'{name} not found in JAVA_HOME or PATH')
    return found


class ContextualTouchTest(unittest.TestCase):
    def test_java_state_machines(self):
        harness = r'''
package com.arkhamrecomp.port;

public class ContextualTouchCheck {
    static final class TestSink implements GadgetController.Sink {
        final PulseQueue queue = new PulseQueue();
        int pulses, doubleTaps, fireReleases, haptics, lastHaptic;
        int lastMask;
        float lookDX, lookDY;

        @Override public void pulse(int mask, long nowMs, long durationMs) {
            ++pulses; lastMask = mask; queue.pulse(mask, nowMs, durationMs);
        }
        @Override public void doubleTap(int mask, long nowMs, long holdMs, long gapMs) {
            ++doubleTaps; lastMask = mask; queue.doubleTap(mask, nowMs, holdMs, gapMs);
        }
        @Override public void fireAndRelease(int aimMask, int fireMask, long nowMs, long fireMs) {
            ++fireReleases; lastMask = aimMask | fireMask; queue.fireAndRelease(aimMask, fireMask, nowMs, fireMs);
        }
        @Override public void onAimLook(float dx, float dy) { lookDX += dx; lookDY += dy; }
        @Override public void onHaptic(int kind) { ++haptics; lastHaptic = kind; }
    }

    static void testPulseQueue() {
        PulseQueue q = new PulseQueue();
        assert q.maskAt(0) == 0 && q.nextChangeMs(0) == -1;

        q.pulse(GadgetController.LT | GadgetController.X, 100, 70);
        assert q.maskAt(100) == (GadgetController.LT | GadgetController.X);
        assert q.maskAt(169) == (GadgetController.LT | GadgetController.X);
        assert q.nextChangeMs(100) == 170;
        assert q.maskAt(170) == 0 && q.nextChangeMs(170) == -1;

        // Freeze Blast RT double-tap: 65ms ON -> 65ms OFF -> 65ms ON.
        q.doubleTap(GadgetController.RT, 1000, 65, 65);
        assert q.maskAt(1000) == GadgetController.RT;
        assert q.maskAt(1064) == GadgetController.RT;
        assert q.maskAt(1065) == 0;
        assert q.maskAt(1129) == 0;
        assert q.maskAt(1130) == GadgetController.RT;
        assert q.maskAt(1194) == GadgetController.RT;
        assert q.maskAt(1195) == 0 && !q.isActive(1195);

        // Release-fire holds LT + RT together then drops both.
        q.fireAndRelease(GadgetController.LT, GadgetController.RT, 2000, 70);
        assert q.maskAt(2000) == (GadgetController.LT | GadgetController.RT);
        assert q.maskAt(2069) == (GadgetController.LT | GadgetController.RT);
        assert q.maskAt(2070) == 0;
    }

    static void testGadgetQuickfiresAndAim() {
        TestSink sink = new TestSink();
        GadgetController gc = new GadgetController(sink, false);
        gc.setThresholds(25f, 15f);

        // Quick tap -> Batarang (LT).
        gc.onGadgetDown(100, 100, 0);
        gc.onGadgetUp(50);
        assert sink.pulses == 1 && sink.lastMask == GadgetController.LT;
        assert sink.queue.maskAt(50) == GadgetController.LT;

        // Flick left -> Explosive Gel (LT+X).
        gc.onGadgetDown(100, 100, 200);
        gc.onGadgetMove(60, 100, 230);
        gc.onGadgetUp(240);
        assert sink.pulses == 2 && sink.lastMask == (GadgetController.LT | GadgetController.X);

        // Flick up -> Batclaw (LT+Y).
        gc.onGadgetDown(100, 100, 400);
        gc.onGadgetMove(100, 60, 430);
        gc.onGadgetUp(440);
        assert sink.pulses == 3 && sink.lastMask == (GadgetController.LT | GadgetController.Y);

        // Flick right -> REC (LT+B).
        gc.onGadgetDown(100, 100, 600);
        gc.onGadgetMove(140, 100, 630);
        gc.onGadgetUp(640);
        assert sink.pulses == 4 && sink.lastMask == (GadgetController.LT | GadgetController.B);

        // Flick down -> Freeze Blast (RT double-tap).
        gc.onGadgetDown(100, 100, 800);
        gc.onGadgetMove(100, 140, 830);
        gc.onGadgetUp(840);
        assert sink.doubleTaps == 1 && sink.lastMask == GadgetController.RT;

        // Hold -> Aim mode (separate fire buttons: RT primary + RB secondary).
        gc.onGadgetDown(100, 100, 1000);
        assert !gc.onGadgetTick(1100);
        assert gc.onGadgetTick(1180) && gc.isAiming();
        assert gc.heldMask() == GadgetController.LT;
        gc.onGadgetMove(112, 95, 1190);
        assert Math.abs(sink.lookDX - 12f) < 0.01f && Math.abs(sink.lookDY - (-5f)) < 0.01f;
        gc.onAimPrimary(true);
        assert gc.heldMask() == (GadgetController.LT | GadgetController.RT);
        gc.onAimPrimary(false);
        gc.onAimSecondary(true);
        assert gc.heldMask() == (GadgetController.LT | GadgetController.RB);
        gc.onAimSecondary(false);
        gc.onGadgetUp(1300);
        assert !gc.isAiming() && gc.heldMask() == 0 && sink.fireReleases == 0;
    }

    static void testGadgetFireOnReleaseAndCancel() {
        TestSink sink = new TestSink();
        GadgetController gc = new GadgetController(sink, true);
        gc.setThresholds(25f, 15f);
        gc.setCancelZone(100, 20, 20);

        // Aim and release outside cancel -> fires LT+RT.
        gc.onGadgetDown(100, 100, 0);
        assert gc.onGadgetTick(180);
        gc.onGadgetUp(250);
        assert sink.fireReleases == 1 && sink.lastMask == (GadgetController.LT | GadgetController.RT);

        // Aim and drag into cancel zone -> no fire on release.
        gc.onGadgetDown(100, 100, 500);
        assert gc.onGadgetTick(680);
        gc.onGadgetMove(100, 20, 700);
        assert gc.isOverCancel();
        gc.onGadgetUp(720);
        assert sink.fireReleases == 1;
    }

    static void testWheel8Sectors() {
        TestSink sink = new TestSink();
        GadgetController gc = new GadgetController(sink, false);
        gc.setThresholds(25f, 15f);

        // Release in deadzone -> cancel.
        gc.onWheelDown(100, 100);
        gc.onWheelMove(105, 105);
        gc.onWheelUp(50);
        assert sink.pulses == 0;

        // 8 directions clockwise from North (0 = Up, 1 = NE, 2 = E, 3 = SE, 4 = S, 5 = SW, 6 = W, 7 = NW).
        float[][] dirs = {
            {0, -40}, {30, -30}, {40, 0}, {30, 30},
            {0, 40}, {-30, 30}, {-40, 0}, {-30, -30}
        };
        for (int i = 0; i < 8; ++i) {
            gc.onWheelDown(100, 100);
            assert gc.onWheelMove(100 + dirs[i][0], 100 + dirs[i][1]);
            assert gc.wheelSector() == i;
            gc.onWheelUp(100 + i * 100L);
            assert sink.lastMask == GadgetController.WHEEL_MASKS[i];
        }
        assert sink.pulses == 8;
    }

    static void testDiveSlide() {
        DiveSlide ds = new DiveSlide();
        ds.setTarget(50, 50, 20);
        ds.start();
        assert !ds.isDiving();
        assert !ds.update(100, 100);
        assert ds.update(55, 55) && ds.isDiving();
        // Hysteresis keeps diving slightly outside radius (20..27).
        assert !ds.update(74, 50) && ds.isDiving();
        // Sliding far back releases dive.
        assert ds.update(100, 100) && !ds.isDiving();
        ds.stop();
        assert !ds.isTracking() && !ds.isDiving();
    }

    static void testTouchContext() {
        TouchContext ctx = new TouchContext(0.25f, 5000);
        assert ctx.mode(0) == TouchContext.MODE_EXPLORE;
        assert ctx.buttonAlpha(TouchContext.RTHUMB, 0) == 0f;
        assert !ctx.isButtonInteractive(TouchContext.RTHUMB, 0);

        // Detective toggle shows RS zoom.
        ctx.onDetectiveToggle();
        assert ctx.mode(100) == TouchContext.MODE_DETECTIVE;
        assert ctx.buttonAlpha(TouchContext.RTHUMB, 100) == 1f;

        // Combat input dims RB/LB/BACK/START to 0.25f, keeps RT (Ground Takedown) at 1.0f.
        ctx.onCombatInput(1000);
        assert ctx.mode(1000) == TouchContext.MODE_COMBAT;
        assert ctx.buttonAlpha(TouchContext.RT, 2000) == 1f;
        assert ctx.buttonAlpha(TouchContext.X, 2000) == 1f;
        assert Math.abs(ctx.buttonAlpha(TouchContext.RB, 2000) - 0.25f) < 0.001f;
        assert Math.abs(ctx.buttonAlpha(TouchContext.BACK, 2000) - 0.25f) < 0.001f;
        // Expires after 5000 ms.
        assert !ctx.isInCombat(6000);
        assert ctx.buttonAlpha(TouchContext.RB, 6000) == 1f;

        // 0% dim hides secondary buttons cleanly.
        TouchContext hideCtx = new TouchContext(0f, 5000);
        hideCtx.onCombatInput(100);
        assert !hideCtx.isButtonInteractive(TouchContext.RB, 200);
        assert hideCtx.isButtonInteractive(TouchContext.RT, 200);

        // Native combat override wins over heuristic.
        ctx.setNativeCombat(Boolean.TRUE);
        assert ctx.isInCombat(999999);
        ctx.setNativeCombat(Boolean.FALSE);
        ctx.onCombatInput(999999);
        assert !ctx.isInCombat(999999);

        // Native detective / crouch / glide sync.
        ctx.setNativeDetective(Boolean.FALSE);
        assert !ctx.isDetectiveActive() && ctx.buttonAlpha(TouchContext.RTHUMB, 1000) == 0f;
        ctx.setNativeDetective(Boolean.TRUE);
        assert ctx.isDetectiveActive() && ctx.buttonAlpha(TouchContext.RTHUMB, 1000) == 1f;
        ctx.setNativeCrouch(true);
        ctx.setNativeGlide(true);
        assert ctx.isCrouched() && ctx.isGliding();
    }

    static void testTouchCamera() {
        TouchCamera c60 = new TouchCamera();
        TouchCamera c120 = new TouchCamera();
        long t0 = 1_000_000_000L;
        c60.step(t0, 0f, 0f, 3f, 1.5f, 1f, false, true);
        c120.step(t0, 0f, 0f, 3f, 1.5f, 1f, false, true);
        // Same physical swipe velocity: 10px per 16.67ms at 60Hz == 5px per 8.33ms at 120Hz.
        c60.step(t0 + 16_666_667L, 10f, 0f, 3f, 1.5f, 1f, false, true);
        c120.step(t0 + 8_333_333L, 5f, 0f, 3f, 1.5f, 1f, false, true);
        assert Math.abs(c60.x() - c120.x()) < 0.02f;
        // Slow drag lifts past UE3 0.20 deadzone on frame 1.
        TouchCamera slow = new TouchCamera();
        slow.step(t0, 0f, 0f, 3f, 1.5f, 1f, false, true);
        slow.step(t0 + 16_666_667L, 1.5f, 0f, 3f, 1.5f, 1f, false, true);
        assert slow.x() > 0.20f;
        // Stopping finger on glass decays to 0 cleanly even with inertia enabled.
        for (int i = 2; i <= 6; ++i) slow.step(t0 + i * 16_666_667L, 0f, 0f, 3f, 1.5f, 1f, false, true, 0.7f);
        assert slow.x() == 0f && slow.y() == 0f;
        // Release inertia: fast flick then lift coasts smoothly when inertia > 0, stops fast when inertia == 0.
        TouchCamera coast = new TouchCamera();
        TouchCamera crisp = new TouchCamera();
        coast.step(t0, 0f, 0f, 3f, 1.5f, 1f, false, true, 0.7f);
        crisp.step(t0, 0f, 0f, 3f, 1.5f, 1f, false, true, 0.0f);
        coast.step(t0 + 16_666_667L, 25f, 0f, 3f, 1.5f, 1f, false, true, 0.7f);
        crisp.step(t0 + 16_666_667L, 25f, 0f, 3f, 1.5f, 1f, false, true, 0.0f);
        coast.step(t0 + 33_333_334L, 0f, 0f, 3f, 1.5f, 1f, false, false, 0.7f);
        crisp.step(t0 + 33_333_334L, 0f, 0f, 3f, 1.5f, 1f, false, false, 0.0f);
        assert coast.x() > 0.4f && crisp.x() == 0f;
    }

    static void testPadConfig() {
        TouchPadConfig cfg = new TouchPadConfig();
        cfg.nudge(TouchPadConfig.ITEM_GADGET, 0.12f, -0.08f);
        cfg.adjustScale(TouchPadConfig.ITEM_GADGET, 0.25f);
        cfg.adjustScale(TouchPadConfig.ITEM_STICK, -0.99f); // clamps to MIN_SCALE
        String encoded = cfg.encode();
        TouchPadConfig loaded = new TouchPadConfig();
        loaded.decode(encoded);
        assert Math.abs(loaded.dx(TouchPadConfig.ITEM_GADGET) - 0.12f) < 0.001f;
        assert Math.abs(loaded.dy(TouchPadConfig.ITEM_GADGET) - (-0.08f)) < 0.001f;
        assert Math.abs(loaded.scale(TouchPadConfig.ITEM_GADGET) - 1.25f) < 0.01f;
        assert Math.abs(loaded.scale(TouchPadConfig.ITEM_STICK) - TouchPadConfig.MIN_SCALE) < 0.01f;
        loaded.reset();
        assert loaded.dx(TouchPadConfig.ITEM_GADGET) == 0f && loaded.scale(TouchPadConfig.ITEM_GADGET) == 1f;
    }

    public static void main(String[] args) {
        testPulseQueue();
        testGadgetQuickfiresAndAim();
        testGadgetFireOnReleaseAndCancel();
        testWheel8Sectors();
        testDiveSlide();
        testTouchContext();
        testTouchCamera();
        testPadConfig();
        System.out.println("PASS all contextual touch control state-machine checks");
    }
}
'''
        with tempfile.TemporaryDirectory(prefix='arkham-contextual-test-') as tmp:
            out = Path(tmp)
            harness_path = out / 'ContextualTouchCheck.java'
            harness_path.write_text(harness, encoding='utf-8')
            javac = _java_tool('javac')
            java = _java_tool('java')
            sources = [
                PORT_JAVA / 'PulseQueue.java',
                PORT_JAVA / 'DiveSlide.java',
                PORT_JAVA / 'GadgetController.java',
                PORT_JAVA / 'TouchContext.java',
                PORT_JAVA / 'TouchCamera.java',
                PORT_JAVA / 'TouchPadConfig.java',
                harness_path,
            ]
            compile_res = subprocess.run([javac, '-d', str(out), *map(str, sources)], capture_output=True, text=True)
            self.assertEqual(compile_res.returncode, 0, compile_res.stdout + compile_res.stderr)
            run_res = subprocess.run([java, '-ea', '-cp', str(out), 'com.arkhamrecomp.port.ContextualTouchCheck'],
                                     capture_output=True, text=True)
            self.assertEqual(run_res.returncode, 0, run_res.stdout + run_res.stderr)
            self.assertIn('PASS', run_res.stdout)

    def test_port_json_touch_options(self):
        spec = json.loads((ROOT / 'android/port.json').read_text(encoding='utf-8'))
        langs = set(spec['app']['languages'])
        options = {o['key']: o for o in spec['options']}
        for key in ('touch_layout', 'touch_aim_fire', 'touch_stick_mode', 'touch_combat_dim',
                    'touch_button_spacing', 'touch_left_handed', 'touch_haptics',
                    'touch_look_inertia', 'touch_aim_gyro', 'touch_gyro_sensitivity'):
            self.assertIn(key, options, f'Missing option {key}')
            opt = options[key]
            self.assertEqual(opt['page'], 'controls')
            self.assertTrue(langs.issubset(opt['title'].keys()), f'{key} title missing language')
            self.assertTrue(langs.issubset(opt['hint'].keys()), f'{key} hint missing language')
        layout_values = [c['value'] for c in options['touch_layout']['choices']]
        self.assertEqual(layout_values, ['contextual', 'compact', 'complete'])
        aim_values = [c['value'] for c in options['touch_aim_fire']['choices']]
        self.assertEqual(aim_values, ['button', 'release'])
        stick_values = [c['value'] for c in options['touch_stick_mode']['choices']]
        self.assertEqual(stick_values, ['anchored', 'follow', 'fixed'])


if __name__ == '__main__':
    unittest.main()
