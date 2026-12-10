package app.simplecallrecorder;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

/** What the app needs from the phone to record calls, and whether it has it. */
final class SetupState {

    /** How long after leaving for Accessibility settings the app brings the user back. */
    private static final long RETURN_WINDOW_MS = 10 * 60 * 1000;
    private static volatile long waitingForServiceSince;

    private SetupState() {
    }

    static boolean has(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasRequiredPermissions(Context context) {
        return has(context, Manifest.permission.RECORD_AUDIO)
                && has(context, Manifest.permission.READ_PHONE_STATE);
    }

    static boolean isServiceEnabled(Context context) {
        String enabled = Settings.Secure.getString(
                context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        ComponentName me = new ComponentName(context, RecorderService.class);
        for (String entry : enabled.split(":")) {
            if (me.equals(ComponentName.unflattenFromString(entry))) return true;
        }
        return false;
    }

    /** True when the phone won't stop the app in the background to save battery. */
    static boolean isBackgroundAllowed(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        return power != null && power.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    /** Everything needed to record calls. Running in the background is recommended, not needed. */
    static boolean isReady(Context context) {
        return hasRequiredPermissions(context) && isServiceEnabled(context);
    }

    /**
     * True if Android probably blocks the Accessibility switch: from Android 13 it does that
     * for apps installed from a file (a download, or an APK copied to the phone) until the
     * user allows "restricted settings" in App info. Whether they already have is kept where
     * apps can't read it, so this can't tell.
     */
    static boolean isAccessibilityProbablyBlocked(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false;
        try {
            InstallSourceInfo source =
                    context.getPackageManager().getInstallSourceInfo(context.getPackageName());
            int from = source.getPackageSource();
            return from == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE
                    || from == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------ coming back from Accessibility settings

    /** The setup screen sent the user to Accessibility settings to switch the service on. */
    static void waitForService() {
        waitingForServiceSince = SystemClock.elapsedRealtime();
    }

    static void stopWaitingForService() {
        waitingForServiceSince = 0;
    }

    /** True once, if the service was just switched on from the setup screen. */
    static boolean takeServiceWaiter() {
        long since = waitingForServiceSince;
        waitingForServiceSince = 0;
        return since != 0 && SystemClock.elapsedRealtime() - since < RETURN_WINDOW_MS;
    }
}
