package com.arkhamrecomp.port;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The launcher's game options (port.json "resolution", "graphics" and "game_language") applied to Arkham
 *  City's own settings before each start: BmEngine.ini (what the game reads) and UserEngine.ini (the layer
 *  the game merges in when it regenerates BmEngine.ini); video in [SystemSettings], the language in
 *  [Engine.Engine] Language (the Steam build reads it there, not from Steam). "game" leaves the game's
 *  values, so its own menu stays in charge. When the game has no settings yet, a starting UserEngine.ini is
 *  written first (seed). Each file keeps its encoding. */
final class ArkhamConfig {
    static final String CONFIG = "Documents/WB Games/Batman Arkham City GOTY/BmGame/Config";

    private ArkhamConfig() {}

    /** [SystemSettings] values for the two options; empty when both are "game" or unknown. */
    static Map<String, String> settings(String resolution, String graphics) {
        return settings(resolution, graphics, null, 0, 0);
    }

    /** shape: the launcher's picture_shape; "wide" gives the frame the display's shape at the chosen
     *  height. displayWidth/displayHeight are the render size passed to the host (VOID_RENDER_*), whose mode list
     *  holds the same shaped sizes, computed the same way. */
    static Map<String, String> settings(String resolution, String graphics, String shape, int displayWidth, int displayHeight) {
        return settings(resolution, graphics, shape, displayWidth, displayHeight, Collections.<String, String>emptyMap());
    }

    static Map<String, String> settings(String resolution, String graphics, String shape, int displayWidth, int displayHeight,
                                        Map<String, String> overrides) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        int[] size = resolution(resolution, shape, displayWidth, displayHeight);
        if (size != null) {
            values.put("ResX", Integer.toString(size[0]));
            values.put("ResY", Integer.toString(size[1]));
            /* Below 100 the upscale samples the whole buffer and the frame nests inside itself. */
            values.put("ScreenPercentage", "100.000000");
            values.put("Fullscreen", "True");   /* False crashes at startup */
        }
        values.putAll(graphics(graphics));
        values.putAll(overrides);
        return values;
    }

    static int[] resolution(String value) {
        if (value == null) return null;
        switch (value) {
            case "480": return new int[]{854, 480};
            case "540": return new int[]{960, 540};
            case "720": return new int[]{1280, 720};
            case "900": return new int[]{1600, 900};
            case "1080": return new int[]{1920, 1080};
            default: return null;
        }
    }

    static int[] resolution(String value, String shape, int displayWidth, int displayHeight) {
        int[] size = resolution(value);
        if (size == null || !fills(shape) || displayWidth < displayHeight || displayHeight <= 0) return size;
        return new int[]{GameSettings.renderWidth(displayWidth, displayHeight, size[1]), size[1]};
    }

    static boolean fills(String shape) {
        return "wide".equals(shape);
    }

    /** The game's own setting, kept for every shape: it holds the horizontal field of view, so a frame that fills
     *  a wider screen shows the 16:9 view larger, with a strip cut off the top and bottom. Written back so that an
     *  earlier build's AspectRatio_MaintainYFOV (more at the sides, but a small Batman when running) is undone. */
    static String axisConstraint(String shape) {
        return "AspectRatio_MaintainXFOV";
    }

    static Map<String, String> graphics(String preset) {
        if (preset == null) return Collections.emptyMap();
        LinkedHashMap<String, String> v = new LinkedHashMap<>();
        switch (preset) {
            case "low":
                v.put("DetailMode", "0");
                v.put("DynamicShadows", "False");
                v.put("LightEnvironmentShadows", "False");
                v.put("DynamicLights", "False");
                v.put("DynamicDecals", "False");
                v.put("MotionBlur", "False");
                v.put("DepthOfField", "False");
                v.put("AmbientOcclusion", "False");
                v.put("Bloom", "False");
                v.put("bAllowLightShafts", "False");
                v.put("LensFlares", "False");
                v.put("Distortion", "False");
                v.put("Reflections", "False");
                v.put("EffectsLevel", "1");
                v.put("MaxShadowResolution", "256");
                v.put("MaxAnisotropy", "2");
                break;
            case "medium":
                v.put("DetailMode", "1");
                v.put("DynamicShadows", "True");
                v.put("LightEnvironmentShadows", "True");
                v.put("DynamicLights", "True");
                v.put("DynamicDecals", "True");
                v.put("MotionBlur", "False");
                v.put("DepthOfField", "True");
                v.put("AmbientOcclusion", "False");
                v.put("Bloom", "True");
                v.put("bAllowLightShafts", "True");
                v.put("LensFlares", "True");
                v.put("Distortion", "True");
                v.put("Reflections", "False");
                v.put("EffectsLevel", "2");
                v.put("MaxShadowResolution", "512");
                v.put("MaxAnisotropy", "4");
                break;
            case "high":
                v.put("DetailMode", "2");
                v.put("DynamicShadows", "True");
                v.put("LightEnvironmentShadows", "True");
                v.put("DynamicLights", "True");
                v.put("DynamicDecals", "True");
                v.put("MotionBlur", "True");
                v.put("DepthOfField", "True");
                v.put("AmbientOcclusion", "True");
                v.put("Bloom", "True");
                v.put("bAllowLightShafts", "True");
                v.put("LensFlares", "True");
                v.put("Distortion", "True");
                v.put("Reflections", "True");
                v.put("EffectsLevel", "3");
                v.put("MaxShadowResolution", "1024");
                v.put("MaxAnisotropy", "8");
                break;
            case "ultra":
                v.put("DetailMode", "2");
                v.put("DynamicShadows", "True");
                v.put("LightEnvironmentShadows", "True");
                v.put("DynamicLights", "True");
                v.put("DynamicDecals", "True");
                v.put("MotionBlur", "True");
                v.put("DepthOfField", "True");
                v.put("AmbientOcclusion", "True");
                v.put("Bloom", "True");
                v.put("bAllowLightShafts", "True");
                v.put("LensFlares", "True");
                v.put("Distortion", "True");
                v.put("Reflections", "True");
                v.put("EffectsLevel", "3");
                v.put("MaxShadowResolution", "2048");
                v.put("MaxAnisotropy", "16");
                break;
            default:
                break;
        }
        return v;
    }

    /** Per-key graphics overrides on top of the preset (legacy 7-key form). */
    static Map<String, String> graphicsOverrides(String detail, String shadows, String shadowResolution,
                                                 String reflections, String ambientOcclusion, String effects, String anisotropy) {
        return graphicsOverrides(detail, shadows, shadowResolution, null, reflections, ambientOcclusion,
            effects, effects, effects, effects, null, null, anisotropy);
    }

    /** Per-key graphics overrides on top of the preset (the launcher's gfx_* options): "auto" or null
     *  keeps the preset's (or the game's) value; anything else replaces just that key in [SystemSettings]. */
    static Map<String, String> graphicsOverrides(String detail, String shadows, String shadowResolution,
                                                 String dynamicLights, String reflections, String ambientOcclusion,
                                                 String motionBlur, String depthOfField, String bloomShafts,
                                                 String distortion, String particles, String decals, String anisotropy) {
        LinkedHashMap<String, String> v = new LinkedHashMap<>();
        if (detail != null && detail.matches("[0-2]")) v.put("DetailMode", detail);
        String shadowsOnOff = onOff(shadows);
        if (shadowsOnOff != null) {
            v.put("DynamicShadows", shadowsOnOff);
            v.put("LightEnvironmentShadows", shadowsOnOff);
        }
        if (shadowResolution != null && shadowResolution.matches("[0-9]+")) v.put("MaxShadowResolution", shadowResolution);
        String lightsOnOff = onOff(dynamicLights);
        if (lightsOnOff != null) v.put("DynamicLights", lightsOnOff);
        String reflectionsOnOff = onOff(reflections);
        if (reflectionsOnOff != null) v.put("Reflections", reflectionsOnOff);
        String aoOnOff = onOff(ambientOcclusion);
        if (aoOnOff != null) v.put("AmbientOcclusion", aoOnOff);
        String mbOnOff = onOff(motionBlur);
        if (mbOnOff != null) v.put("MotionBlur", mbOnOff);
        String dofOnOff = onOff(depthOfField);
        if (dofOnOff != null) v.put("DepthOfField", dofOnOff);
        String bloomOnOff = onOff(bloomShafts);
        if (bloomOnOff != null) {
            v.put("Bloom", bloomOnOff);
            v.put("bAllowLightShafts", bloomOnOff);
            v.put("LensFlares", bloomOnOff);
        }
        String distOnOff = onOff(distortion);
        if (distOnOff != null) v.put("Distortion", distOnOff);
        if (particles != null && particles.matches("[1-3]")) v.put("EffectsLevel", particles);
        String decalsOnOff = onOff(decals);
        if (decalsOnOff != null) v.put("DynamicDecals", decalsOnOff);
        if (anisotropy != null && anisotropy.matches("[0-9]+")) v.put("MaxAnisotropy", anisotropy);
        return v;
    }

    private static String onOff(String value) {
        if ("on".equals(value)) return "True";
        if ("off".equals(value)) return "False";
        return null;
    }

    /** The localization folders of BmGame/Localization the launcher offers (port.json "game_language"). */
    static final String[] LANGUAGES = {"INT", "FRA", "DEU", "ITA", "ESN", "ESM", "POR", "POL", "RUS", "JPN", "KOR"};

    /** Texture streaming without visual change: evict what is not seen sooner
     *  (less pool pressure, fewer forced reloads of visible textures) and
     *  swap mips instantly instead of fading (no blend pass). The pool size in
     *  MB ("game" leaves the default 1024). */
    static Map<String, String> streaming(String poolSize) {
        LinkedHashMap<String, String> v = new LinkedHashMap<>();
        v.put("OnlyStreamInTextures", "True");
        v.put("MipFadeInSpeed0", "0");
        v.put("MipFadeInSpeed1", "0");
        if (poolSize != null && poolSize.matches("[0-9]+"))
            v.put("PoolSize", poolSize);
        return v;
    }

    /** Applies the options to both files under userdata; returns how many files changed. */
    static int apply(File userdata, String resolution, String graphics) throws IOException {
        return apply(userdata, resolution, graphics, null);
    }

    static int apply(File userdata, String resolution, String graphics, String language) throws IOException {
        return apply(userdata, resolution, graphics, language, 0, null, 0, 0, null);
    }

    /** fps: the port's frame cap; above 60 the game's own smoother (MaxSmoothedFrameRate 62) would stop it
     *  first, so its ceiling goes to the cap + 2 (62 at or below 60, the game's value). 0 leaves it.
     *  poolSize: the texture streaming pool in MB ("game" or null leaves the default 1024). */
    static int apply(File userdata, String resolution, String graphics, String language, int fps) throws IOException {
        return apply(userdata, resolution, graphics, language, fps, null, 0, 0, null);
    }

    static int apply(File userdata, String resolution, String graphics, String language, int fps,
                     String shape, int displayWidth, int displayHeight) throws IOException {
        return apply(userdata, resolution, graphics, language, fps, shape, displayWidth, displayHeight, null);
    }

    static int apply(File userdata, String resolution, String graphics, String language, int fps,
                     String shape, int displayWidth, int displayHeight, String poolSize) throws IOException {
        return apply(userdata, resolution, graphics, language, fps, shape, displayWidth, displayHeight, poolSize,
            Collections.<String, String>emptyMap());
    }

    static int apply(File userdata, String resolution, String graphics, String language, int fps,
                     String shape, int displayWidth, int displayHeight, String poolSize,
                     Map<String, String> graphicsOverrides) throws IOException {
        Map<String, Map<String, String>> sections = new LinkedHashMap<>();
        Map<String, String> video = settings(resolution, graphics, shape, displayWidth, displayHeight, graphicsOverrides);
        if (!video.isEmpty()) sections.put("SystemSettings", video);
        Map<String, String> streaming = streaming(poolSize);
        if (!video.isEmpty() && !streaming.isEmpty()) sections.put("TextureStreaming", streaming);
        if (shape != null && resolution(resolution) != null)
            sections.put("Engine.LocalPlayer", Collections.singletonMap("AspectRatioAxisConstraint", axisConstraint(shape)));
        if (language != null && Arrays.asList(LANGUAGES).contains(language))
            sections.put("Engine.Engine", Collections.singletonMap("Language", language));
        if (fps > 0) {
            Map<String, String> smooth = Collections.singletonMap("MaxSmoothedFrameRate", Integer.toString(Math.max(62, fps + 2)));
            sections.put("Engine.Engine", merged(sections.get("Engine.Engine"), smooth));
            sections.put("Engine.GameEngine", smooth);
        }
        int changed = seed(new File(userdata, CONFIG)) ? 1 : 0;
        if (sections.isEmpty()) return changed;
        for (String name : new String[]{"BmEngine.ini", "UserEngine.ini"})
            if (apply(new File(userdata, CONFIG + "/" + name), sections)) changed++;
        return changed;
    }

    /* What Steam's BmLauncher.exe writes into UserEngine.ini before the game's first start. Without it the game
       builds its settings from the defaults alone, then runs its one-time PhysX step, writes bPhysXPatched=True
       and quits (ExitProcess(0) right after its window opens), so the first start ends in nothing. The game
       merges UserEngine.ini in when it writes BmEngine.ini. Fullscreen=False crashes at startup. */
    static final String USER_ENGINE = String.join("\r\n",
        "[Configuration]",
        "BasedOn=..\\BmGame\\Config\\DefaultEngine.ini",
        "",
        "[SystemSettings]",
        "UseVsync=True",
        "AllowD3D10=False",
        "AllowD3D11=False",
        "EffectsLevel=3",
        "MultisampleMode=FXAA-HI",
        "DynamicLights=True",
        "IniVersion=6.9",
        "TessellationAdaptivePixelsPerTriangle=0",
        "Fullscreen=True",
        "",
        "[Engine.Engine]",
        "PhysXLevel=0",
        "bPhysXPatched=True",
        "",
        "[DevOptions.Shaders]",
        "bAllowMultiThreadedShaderCompile=False",
        "");

    /** Writes the launcher's UserEngine.ini (UTF-16 with a BOM, like the game's files) when the game has no
     *  settings yet; an existing set is left as the game keeps it. True when it wrote one. */
    static boolean seed(File config) throws IOException {
        File user = new File(config, "UserEngine.ini");
        if (user.exists() || new File(config, "BmEngine.ini").exists()) return false;
        if (!config.isDirectory() && !config.mkdirs()) throw new IOException("Cannot create " + config);
        byte[] body = USER_ENGINE.getBytes(StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[body.length + 2];
        bytes[0] = (byte)0xFF; bytes[1] = (byte)0xFE;
        System.arraycopy(body, 0, bytes, 2, body.length);
        Files.write(user.toPath(), bytes);
        return true;
    }

    static boolean apply(File file, Map<String, Map<String, String>> sections) throws IOException {
        if (!file.isFile()) return false;
        byte[] original = Files.readAllBytes(file.toPath());
        boolean utf16 = original.length >= 2 && (original[0] & 255) == 0xFF && (original[1] & 255) == 0xFE;
        String text = GameSettings.decode(original);
        String result = text;
        for (Map.Entry<String, Map<String, String>> section : sections.entrySet())
            if (!current(result, section.getKey(), section.getValue()))
                result = GameSettings.section(result, section.getKey(), section.getValue());
        if (result.equals(text)) return false;
        return write(file, original, result, utf16);
    }

    private static boolean write(File file, byte[] original, String result, boolean utf16) throws IOException {
        byte[] bytes;
        if (utf16) {
            byte[] body = result.getBytes(StandardCharsets.UTF_16LE);
            bytes = new byte[body.length + 2];
            bytes[0] = (byte)0xFF; bytes[1] = (byte)0xFE;
            System.arraycopy(body, 0, bytes, 2, body.length);
        } else bytes = result.getBytes(StandardCharsets.UTF_8);
        if (Arrays.equals(bytes, original)) return false;
        File temporary = new File(file.getParentFile(), file.getName() + ".port.tmp");
        Files.write(temporary.toPath(), bytes);
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    /** The right stick's camera speed for every controller, percent of the game's own (camera_sensitivity).
     *  The game turns at most at full stick tilt, at the Speed of its aTurn/aLookup bindings in
     *  [Engine.PlayerInput] of BmInput.ini; those become the shipped values (aTurn 1.0; aLookup 0.8, or 1.0 in
     *  the binding that also feeds aRawRHJoyUp) times the percent. The file exists after the first start.
     *  True when it changed. */
    static boolean cameraSpeed(File userdata, int percent) throws IOException {
        File file = new File(userdata, CONFIG + "/BmInput.ini");
        if (percent <= 0 || !file.isFile()) return false;
        byte[] original = Files.readAllBytes(file.toPath());
        boolean utf16 = original.length >= 2 && (original[0] & 255) == 0xFF && (original[1] & 255) == 0xFE;
        String text = GameSettings.decode(original);
        String result = cameraSpeed(text, Math.max(50, Math.min(300, percent)) / 100f);
        if (result.equals(text)) return false;
        write(file, original, result, utf16);
        return true;
    }

    private static final java.util.regex.Pattern RIGHT_STICK = java.util.regex.Pattern.compile(
        "(Bindings=\\(Name=\"XboxTypeS_Right[XY]\",Command=\"Axis (aTurn|aLookup) Speed=)[-+]?[0-9.]+([^\\r\\n]*)");

    static String cameraSpeed(String text, float scale) {
        StringBuilder out = new StringBuilder();
        boolean active = false;
        for (String line : text.split("(?<=\\n)")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) active = trimmed.equalsIgnoreCase("[Engine.PlayerInput]");
            java.util.regex.Matcher m = active ? RIGHT_STICK.matcher(line) : null;
            if (m != null && m.find()) {
                float base = "aTurn".equals(m.group(2)) || m.group(3).contains("aRawRHJoyUp") ? 1.0f : 0.8f;
                line = line.substring(0, m.start()) + m.group(1) + String.format(java.util.Locale.ROOT, "%.2f", base * scale)
                    + m.group(3) + line.substring(m.end());
            }
            out.append(line);
        }
        return out.toString();
    }

    /** bEnableMouseSmoothing in [Engine.PlayerInput] of BmInput.ini (touch_mouse_smoothing): the game's own
     *  averaging of mouse counts per tick, on top of the touch camera's raw deltas. Off (the option's default)
     *  makes the direct camera answer in the tick its counts arrive instead of smeared over several. The file
     *  exists after the first start. True when it changed. */
    static boolean mouseSmoothing(File userdata, boolean enabled) throws IOException {
        File file = new File(userdata, CONFIG + "/BmInput.ini");
        if (!file.isFile()) return false;
        byte[] original = Files.readAllBytes(file.toPath());
        boolean utf16 = original.length >= 2 && (original[0] & 255) == 0xFF && (original[1] & 255) == 0xFE;
        String text = GameSettings.decode(original);
        String result = mouseSmoothing(text, enabled);
        if (result.equals(text)) return false;
        write(file, original, result, utf16);
        return true;
    }

    private static final java.util.regex.Pattern MOUSE_SMOOTHING = java.util.regex.Pattern.compile(
        "(bEnableMouseSmoothing=)(?:true|false)", java.util.regex.Pattern.CASE_INSENSITIVE);

    static String mouseSmoothing(String text, boolean enabled) {
        StringBuilder out = new StringBuilder();
        boolean active = false;
        for (String line : text.split("(?<=\\n)")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) active = trimmed.equalsIgnoreCase("[Engine.PlayerInput]");
            java.util.regex.Matcher m = active ? MOUSE_SMOOTHING.matcher(line) : null;
            if (m != null && m.find()) {
                line = line.substring(0, m.start()) + m.group(1) + (enabled ? "true" : "false") + line.substring(m.end());
            }
            out.append(line);
        }
        return out.toString();
    }

    private static Map<String, String> merged(Map<String, String> a, Map<String, String> b) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (a != null) out.putAll(a);
        out.putAll(b);
        return out;
    }

    /** Whether every section of that name already holds exactly these values (the game reads the
     *  last occurrence of a key, so all of them must agree). */
    static boolean current(String text, String name, Map<String, String> values) {
        boolean active = false;
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                active = trimmed.equalsIgnoreCase("[" + name + "]");
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (!active || equals <= 0) continue;
            String key = trimmed.substring(0, equals).trim(), value = trimmed.substring(equals + 1).trim();
            for (Map.Entry<String, String> wanted : values.entrySet())
                if (wanted.getKey().equalsIgnoreCase(key)) {
                    if (!wanted.getValue().equalsIgnoreCase(value)) return false;
                    seen.put(wanted.getKey(), true);
                }
        }
        return seen.size() == values.size();
    }
}
