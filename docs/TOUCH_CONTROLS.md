# Contextual Touch Controls

The Android port includes a two-thumb `contextual` touch layout designed for phones alongside the classic `compact` and `complete` Xbox layouts (`touch_layout` in `android/port.json`).

## Controls and Gestures

- **Movement stick (left side):** Configurable via `touch_stick_mode`: `anchored` (semi-fixed where your thumb lands, default), `follow` (drags the base past the rim), or `fixed`.
- **Camera (right side):** Configurable via `touch_camera_mode`: `stick` (linear analog right stick, default — as in the original port, and the only style that keeps turning while walking) or `direct` (1:1 relative mouse look with zero deadzone or acceleration; the game ignores the mouse camera while the left stick is engaged). Optional release inertia is controlled by `touch_look_inertia`. `touch_look_sensitivity` (25–400%, default 175%) scales the camera in both styles (mouse counts in direct mode, in a fixed reference space that does not change with the render resolution; stick deflection speed in stick mode); `camera_sensitivity` remains the stick/gamepad speed cap. `touch_mouse_smoothing` (off by default) re-enables the game's own per-tick averaging of mouse counts on top of the direct camera.
- **Combat diamond:** Strike (`X`), Counter (`Y`), Cape Stun (`B`), and Run/Evade/Glide (`A`) with button-to-button sliding and four corner chords (`Y+B`, `X+A`, `X+Y`, `A+B`) for special combo takedowns.
- **Dive Bomb slide:** Holding `A` reveals the Dive target (`A+RT`); sliding onto it dives and sliding back to `A` pulls up without breaking glide.
- **Gadget button:**
  - Tap: quickfire Batarang (`LT`).
  - Flick left / up / right / down: quickfire Explosive Gel (`LT+X`), Batclaw (`LT+Y`), REC (`LT+B`), or Freeze Blast (`RT` double-tap).
  - Hold (>180 ms): aims (`LT`) while the same thumb steers the camera. By default (`touch_aim_fire=button`), separate `RT` (primary) and `RB` (secondary, e.g. REC reverse polarity) buttons appear on the opposite side; `touch_aim_fire=release` fires `RT` on lift with a drag-to-`×` cancel zone. Optional tilt aiming is controlled by `touch_aim_gyro` and `touch_gyro_sensitivity`.
- **Gadget wheel:** Hold the wheel button and slide into any of 8 radial sectors (4 cardinal + 4 diagonal D-pad) and release to equip without firing.
- **On-screen layout editor:** Long-press (~0.6 s) the bottom hide/show pill (`⌄⌄`) in play to drag any control or group, resize it (`70%–150%`), reset, or save (`SharedPreferences`, separate profiles for right- and left-handed modes).

## Native Game Context (`ac_objects.c`)

`ac_gameplay_tick()` polls UE3 properties on `RPlayerController` and `RPawnPlayer` and publishes bit flags through `GameActivity.nativeTouchPadState()`:

- `AC_STATE_CROUCH` (`RPawnPlayer.bIsCrouched`): highlights Crouch (`RT`).
- `AC_STATE_GLIDE` (`RPawnPlayer.bGliding`): surfaces the Dive Bomb slide target in mid-air.
- `AC_STATE_COMBAT` (`RPawnPlayer.bIsCurrentCombatant`, `CombatMove`, `RPlayerController.CombatCameraScore`): dims peripheral buttons (`RB`, `LB`, `Back`, `Start`) to `touch_combat_dim` while keeping `RT` visible for Ground Takedowns.
- `AC_STATE_DETECTIVE` (`RPlayerController.ForensicsBloomValue`, `CurrentForensicsDevice`): highlights Detective (`LB`) and reveals Zoom (`RS`).

## Architecture and Tests

All gesture, camera, context, and layout-config state machines live in pure Java classes under `android/app/src/com/arkhamrecomp/port/` (`PulseQueue`, `GadgetController`, `DiveSlide`, `TouchContext`, `TouchCamera`, `TouchPadConfig`) with host unit tests in `tests/test_contextual_touch.py`:

```bash
python3 -m unittest tests.test_contextual_touch -v
```
