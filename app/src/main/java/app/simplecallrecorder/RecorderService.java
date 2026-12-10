package app.simplecallrecorder;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.CallLog;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Records every phone call.
 *
 * Android only lets accessibility services use the microphone while a call is active,
 * so the recorder lives here. The service ignores the screen completely: it listens for
 * the phone's call state and records from the microphone between "call started" and
 * "call ended".
 */
public class RecorderService extends AccessibilityService {

    private static final String TAG = "CallRecorder";
    private static final String CHANNEL_ID = "recording";
    private static final int NOTIFICATION_RECORDING = 1;
    private static final int NOTIFICATION_PROBLEM = 2;

    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss", Locale.ROOT);

    private final Handler handler = new Handler(Looper.getMainLooper());

    private BroadcastReceiver callStateReceiver;
    private long ringingSince;          // 0 when the phone is not ringing

    // The recording in progress, or null.
    private MediaRecorder recorder;
    private ParcelFileDescriptor outputFile;
    private Uri outputUri;
    private long callStartedAt;         // when the call began (ring start for incoming calls)
    private long recordingStartedAt;
    private String direction;

    /** Stops the recording once Android confirms that no call is left. */
    private final Runnable stopWhenCallEnds = new Runnable() {
        @Override
        public void run() {
            if (recorder == null) return;
            if (isStillInCall()) {
                handler.postDelayed(this, 1000);
            } else {
                stopRecording();
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW);
        notificationManager().createNotificationChannel(channel);

        if (callStateReceiver == null) {
            callStateReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    onCallState(intent.getStringExtra(TelephonyManager.EXTRA_STATE));
                }
            };
            IntentFilter filter = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
            // This broadcast can only be sent by Android itself.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(callStateReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(callStateReceiver, filter);
            }
        }
        Log.i(TAG, "Call recorder service connected");

        // Switched on from the setup screen: take the user back there, closing the
        // Settings pages it opened on top of itself.
        if (SetupState.takeServiceWaiter()) {
            try {
                startActivity(new Intent(this, SetupActivity.class).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            } catch (RuntimeException e) {
                Log.w(TAG, "Couldn't return to setup", e);
            }
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Not used. The service only exists so Android allows recording during calls.
    }

    @Override
    public void onInterrupt() {
        // Nothing to interrupt.
    }

    @Override
    public void onDestroy() {
        // The service was switched off: save whatever is being recorded.
        if (recorder != null) stopRecording();
        if (callStateReceiver != null) {
            unregisterReceiver(callStateReceiver);
            callStateReceiver = null;
        }
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ---------------------------------------------------------------- call state

    private void onCallState(String state) {
        if (state == null) return;
        if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
            if (recorder == null && ringingSince == 0) ringingSince = System.currentTimeMillis();
        } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) {
            // A call was answered or dialled.
            handler.removeCallbacks(stopWhenCallEnds);
            if (recorder == null && Prefs.isEnabled(this)) {
                boolean incoming = ringingSince != 0;
                startRecording(incoming ? "incoming" : "outgoing",
                        incoming ? ringingSince : System.currentTimeMillis());
            }
            ringingSince = 0;
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) {
            // Missed call, or a call ended.
            ringingSince = 0;
            if (recorder != null) {
                handler.removeCallbacks(stopWhenCallEnds);
                handler.postDelayed(stopWhenCallEnds, 300);
            }
        }
    }

    /** On dual-SIM phones, one SIM can report "idle" while a call on the other is still going. */
    private boolean isStillInCall() {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        try {
            TelecomManager telecom = getSystemService(TelecomManager.class);
            return telecom != null && telecom.isInCall();
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- recording

    private void startRecording(String callDirection, long callStart) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            showProblem(getString(R.string.problem_no_mic));
            return;
        }
        direction = callDirection;
        callStartedAt = callStart;
        recordingStartedAt = System.currentTimeMillis();
        String fileName = FILE_TIME.format(Instant.ofEpochMilli(recordingStartedAt)
                .atZone(ZoneId.systemDefault())) + " " + callDirection + ".m4a";

        int source = Prefs.getSource(this);
        boolean started = tryStart(fileName, source);
        if (!started && source != MediaRecorder.AudioSource.MIC) {
            Log.w(TAG, "Audio source " + source + " refused, falling back to the microphone");
            started = tryStart(fileName, MediaRecorder.AudioSource.MIC);
        }
        if (started) {
            showRecordingNotification();
        } else {
            showProblem(getString(R.string.problem_start_failed));
        }
    }

    private boolean tryStart(String fileName, int source) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        ContentResolver resolver = getContentResolver();
        Uri uri = null;
        ParcelFileDescriptor file = null;
        MediaRecorder r = null;
        try {
            uri = Recordings.create(resolver, fileName);
            if (uri == null) throw new IOException("Could not create the file");
            file = resolver.openFileDescriptor(uri, "rw");
            if (file == null) throw new IOException("Could not open the file");

            r = new MediaRecorder(this);
            r.setAudioSource(source);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioChannels(1);
            r.setAudioSamplingRate(44100);
            r.setAudioEncodingBitRate(64000);   // about 29 MB per hour
            r.setOutputFile(file.getFileDescriptor());
            r.prepare();
            r.start();

            recorder = r;
            outputFile = file;
            outputUri = uri;
            Log.i(TAG, "Recording started with audio source " + source);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Could not start recording with audio source " + source, e);
            if (r != null) r.release();
            closeQuietly(file);
            if (uri != null) deleteQuietly(uri);
            return false;
        }
    }

    private void stopRecording() {
        handler.removeCallbacks(stopWhenCallEnds);
        MediaRecorder r = recorder;
        ParcelFileDescriptor file = outputFile;
        Uri uri = outputUri;
        final long callStart = callStartedAt;
        final String dir = direction;
        recorder = null;
        outputFile = null;
        outputUri = null;
        notificationManager().cancel(NOTIFICATION_RECORDING);
        if (r == null) return;

        boolean saved = true;
        try {
            r.stop();
        } catch (RuntimeException e) {
            // Happens when nothing at all was recorded.
            Log.w(TAG, "Recording was empty", e);
            saved = false;
        }
        r.release();
        closeQuietly(file);

        if (!saved) {
            deleteQuietly(uri);
            return;
        }
        try {
            Recordings.publish(getContentResolver(), uri);
            Log.i(TAG, "Recording saved: " + uri);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not publish recording", e);
            return;
        }
        // The phone writes the call log a moment after the call ends.
        handler.postDelayed(() -> addCallerToName(uri, callStart, dir, true), 2500);
        if (Prefs.isBoostOn(this)) prepareBoost(uri);
    }

    /** Makes the copy with the quieter voice raised now, so it's ready when the call is played. */
    private void prepareBoost(Uri uri) {
        try (ParcelFileDescriptor file = getContentResolver().openFileDescriptor(uri, "r")) {
            if (file == null) return;
            VoiceBoost.prepare(this, uri, file.getStatSize(), () -> true, null);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not prepare the boosted copy", e);
        }
    }

    /** Puts the caller's name and number into the file name, if the call log can be read. */
    private void addCallerToName(Uri uri, long callStart, String dir, boolean retryIfMissing) {
        if (checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        String[] projection = {CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME};
        String selection = CallLog.Calls.DATE + " >= ? AND " + CallLog.Calls.DATE + " <= ?";
        String[] args = {String.valueOf(callStart - 5000), String.valueOf(callStart + 10000)};
        String number = null;
        String name = null;
        boolean found = false;
        try (Cursor c = getContentResolver().query(CallLog.Calls.CONTENT_URI, projection,
                selection, args, CallLog.Calls.DATE + " DESC")) {
            if (c != null && c.moveToFirst()) {
                number = c.getString(0);
                name = c.getString(1);
                found = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read the call log", e);
            return;
        }
        if (!found) {
            if (retryIfMissing) {
                handler.postDelayed(() -> addCallerToName(uri, callStart, dir, false), 5000);
            }
            return;
        }
        String who = Recordings.describeCaller(name, number);
        if (who == null) return;
        String newName = FILE_TIME.format(Instant.ofEpochMilli(callStart)
                .atZone(ZoneId.systemDefault())) + " " + dir + " " + who + ".m4a";
        Recordings.rename(getContentResolver(), uri, newName);
    }

    // ---------------------------------------------------------------- notifications

    private void showRecordingNotification() {
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.notif_recording))
                .setOngoing(true)
                .setContentIntent(openAppIntent())
                .build();
        notificationManager().notify(NOTIFICATION_RECORDING, n);
    }

    private void showProblem(String text) {
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openAppIntent())
                .build();
        notificationManager().notify(NOTIFICATION_PROBLEM, n);
    }

    private PendingIntent openAppIntent() {
        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private NotificationManager notificationManager() {
        return getSystemService(NotificationManager.class);
    }

    // ---------------------------------------------------------------- helpers

    private void deleteQuietly(Uri uri) {
        try {
            getContentResolver().delete(uri, null, null);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not delete " + uri, e);
        }
    }

    private static void closeQuietly(ParcelFileDescriptor file) {
        if (file == null) return;
        try {
            file.close();
        } catch (IOException ignored) {
        }
    }
}
