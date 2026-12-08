package com.arkhamrecomp.port;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import com.arkhamrecomp.port.launcher.PortHooks;

/** The launcher's link to the port's own settings (port.json "app.hooks"): the renderer is kept in
 *  the port's preferences file (PortPreferences), which GameActivity reads as well, so both always
 *  agree; the game check asks for BmGame's cooked packages and localization. Runs in the launcher's
 *  process: no GameActivity, no native library. */
public final class LauncherHooks implements PortHooks {
    /** The internal settings file both processes share; the external folder only for the one-time import. */
    private static PortPreferences preferences(Context context) throws IOException {
        return new PortPreferences(context.getFilesDir(), context.getExternalFilesDir(null));
    }

    @Override public String renderer(Context context) {
        try {
            return preferences(context).getString("renderer", null);
        } catch (IOException error) {
            return null;
        }
    }

    @Override public void setRenderer(Context context, String mode) {
        try {
            PortPreferences preferences = preferences(context);
            preferences.put("renderer", mode);
            preferences.save();
        } catch (IOException error) {
            android.util.Log.w("Arkham", "launcher: renderer setting: " + error);
        }
    }

    /** The chosen language's localization folder and startup package, as GameActivity checks them. */
    @Override public List<String> missing(Context context, String distribution, String part, File folder) {
        if (!"game".equals(part) || folder == null || !folder.isDirectory()) return Collections.emptyList();
        String language = "INT";
        try {
            language = preferences(context).getString("language",
                GameSettings.defaultLanguage(folder, java.util.Locale.getDefault()));
        } catch (IOException error) {
            android.util.Log.w("Arkham", "launcher: language setting: " + error);
        }
        List<String> missing = new ArrayList<>();
        File game = child(folder, "BmGame");
        if (child(game, "CookedPCConsole") == null) missing.add("BmGame/CookedPCConsole/");
        if (child(game, "Localization") == null) missing.add("BmGame/Localization/");
        return missing;
    }

    /** A child by name ignoring case, as Windows games expect; null if absent. */
    private static File child(File parent, String name) {
        if (parent == null) return null;
        File direct = new File(parent, name);
        if (direct.exists()) return direct;
        File[] children = parent.listFiles();
        if (children != null) for (File item : children) if (item.getName().equalsIgnoreCase(name)) return item;
        return null;
    }
}
