package app.simplecallrecorder;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaRecorder;

/** The app's settings, stored privately on the phone. */
final class Prefs {

    private static final String FILE = "settings";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SOURCE = "audio_source";
    private static final String KEY_BOOST = "boost_quiet_voice";

    /** Same order as the "audio_sources" list in strings.xml. */
    static final int[] SOURCES = {
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_CALL,
    };

    private Prefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    static int getSource(Context context) {
        return prefs(context).getInt(KEY_SOURCE, MediaRecorder.AudioSource.VOICE_RECOGNITION);
    }

    static void setSource(Context context, int source) {
        prefs(context).edit().putInt(KEY_SOURCE, source).apply();
    }

    /** Whether the player raises the quieter voice. On unless switched off. */
    static boolean isBoostOn(Context context) {
        return prefs(context).getBoolean(KEY_BOOST, true);
    }

    static void setBoostOn(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_BOOST, on).apply();
    }

    static int indexOfSource(int source) {
        for (int i = 0; i < SOURCES.length; i++) {
            if (SOURCES[i] == source) return i;
        }
        return 0;
    }
}
