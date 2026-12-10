package app.simplecallrecorder;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The player panel at the bottom of the screen, and the MediaPlayer behind it. */
final class Player {

    interface Listener {
        /** A different recording is loaded, playback started or stopped, or the panel opened or closed. */
        void onPlayerChanged();

        /** The Share key was pressed. */
        void onPlayerShare(Recordings.Item item);

        /** The Erase key was pressed. */
        void onPlayerErase(Recordings.Item item);
    }

    private static final String TAG = "CallRecorder";
    private static final float[] SPEEDS = {1f, 1.5f, 2f};
    private static final int SKIP_MS = 10_000;
    private static final long TICK_MS = 50;

    private static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    private final Activity activity;
    private final Listener listener;
    private final View panel;
    private final TextView title;
    private final TextView slot;
    private final TextView subtitle;
    private final TextView position;
    private final TextView duration;
    private final TextView speedLcd;
    private final TextView boostLcd;
    private final WaveformView waveform;
    private final View playKey;
    private final ImageView playIcon;
    private final TextView playLabel;
    private final View speedKey;
    private final TextView speedValue;
    private final View boostKey;
    private final View boostLed;
    private final TextView boostState;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LruCache<Uri, float[]> waveforms = new LruCache<>(30);
    private final AudioManager audioManager;
    private final AudioFocusRequest focusRequest;

    private MediaPlayer mediaPlayer;
    private Recordings.Item item;
    private int speedIndex;
    private boolean scrubbing;
    private boolean open;
    private int waveformRequest;

    // Raising the quieter voice: what was worked out for the current recording, if anything.
    private VoiceBoost.Result boost;
    private boolean boostWorking;
    private volatile int boostRequest;
    private boolean playingBoosted;
    private ObjectAnimator boostPulse;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            showProgress();
            if (isPlaying()) handler.postDelayed(this, TICK_MS);
        }
    };

    Player(Activity activity, View panel, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        this.panel = panel;
        title = panel.findViewById(R.id.player_title);
        slot = panel.findViewById(R.id.player_slot);
        subtitle = panel.findViewById(R.id.player_subtitle);
        position = panel.findViewById(R.id.player_position);
        duration = panel.findViewById(R.id.player_duration);
        speedLcd = panel.findViewById(R.id.player_speed_lcd);
        boostLcd = panel.findViewById(R.id.player_boost_lcd);
        waveform = panel.findViewById(R.id.waveform);
        playKey = panel.findViewById(R.id.player_play);
        playIcon = panel.findViewById(R.id.player_play_icon);
        playLabel = panel.findViewById(R.id.player_play_label);
        speedKey = panel.findViewById(R.id.player_speed);
        speedValue = panel.findViewById(R.id.player_speed_value);
        boostKey = panel.findViewById(R.id.player_boost);
        boostLed = panel.findViewById(R.id.player_boost_led);
        boostState = panel.findViewById(R.id.player_boost_state);

        audioManager = activity.getSystemService(AudioManager.class);
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(ATTRIBUTES)
                .setOnAudioFocusChangeListener(change -> {
                    // Another app started playing, or a call came in.
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        pause();
                    }
                }, handler)
                .build();

        playKey.setOnClickListener(v -> toggle());
        panel.findViewById(R.id.player_back).setOnClickListener(v -> skip(-SKIP_MS));
        panel.findViewById(R.id.player_forward).setOnClickListener(v -> skip(SKIP_MS));
        panel.findViewById(R.id.player_close).setOnClickListener(v -> close());
        panel.findViewById(R.id.player_share).setOnClickListener(v -> {
            if (item != null) listener.onPlayerShare(item);
        });
        panel.findViewById(R.id.player_erase).setOnClickListener(v -> {
            if (item != null) listener.onPlayerErase(item);
        });
        speedKey.setOnClickListener(v -> {
            speedIndex = (speedIndex + 1) % SPEEDS.length;
            showSpeed();
            applySpeed();
        });
        showSpeed();

        boostKey.setOnClickListener(v -> toggleBoost());
        boostKey.setTooltipText(activity.getString(R.string.boost_voice));
        boostKey.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setCheckable(true);
                info.setChecked(Prefs.isBoostOn(activity));
            }
        });
        showBoost();

        waveform.setListener(new WaveformView.Listener() {
            @Override
            public void onScrub(float fraction) {
                if (mediaPlayer == null) return;
                scrubbing = true;
                position.setText(Formats.clock((long) (fraction * mediaPlayer.getDuration())));
            }

            @Override
            public void onSeek(float fraction) {
                scrubbing = false;
                if (mediaPlayer == null) return;
                seekTo((int) (fraction * mediaPlayer.getDuration()));
            }
        });
    }

    Uri currentUri() {
        return item == null ? null : item.uri;
    }

    boolean isOpen() {
        return open;
    }

    boolean isPlaying() {
        return mediaPlayer != null && mediaPlayer.isPlaying();
    }

    /**
     * Plays a recording. Tapping the one already loaded pauses or resumes it.
     * {@code number} is its place in the list, oldest first, as shown on the card.
     */
    void play(Recordings.Item newItem, int number) {
        if (item != null && mediaPlayer != null && item.uri.equals(newItem.uri)) {
            toggle();
            return;
        }
        releaseMediaPlayer();

        // If the boosted copy was made earlier, start with it straight away.
        VoiceBoost.Result made = VoiceBoost.cached(activity, newItem.uri, newItem.sizeBytes);
        boolean boosted = Prefs.isBoostOn(activity) && made != null && made.audio != null;
        MediaPlayer mp = boosted ? createPlayer(Uri.fromFile(made.audio)) : null;
        if (mp == null) {
            boosted = false;
            mp = createPlayer(newItem.uri);
        }
        if (mp == null) {
            Toast.makeText(activity, R.string.cannot_play, Toast.LENGTH_SHORT).show();
            return;
        }
        mediaPlayer = mp;
        playingBoosted = boosted;
        item = newItem;
        boost = made;
        boostWorking = false;

        title.setText(newItem.title(activity));
        slot.setText(activity.getString(R.string.lcd_slot, number));
        subtitle.setText(describe(newItem));
        duration.setText("/ " + Formats.clock(mp.getDuration()));
        duration.setContentDescription(Formats.clock(mp.getDuration()));
        waveform.setProgress(0f);
        loadWaveform(newItem);
        if (boost == null && Prefs.isBoostOn(activity)) requestBoost(false);
        showBoost();
        show();
        resume();
    }

    private MediaPlayer createPlayer(Uri uri) {
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(ATTRIBUTES);
            mp.setDataSource(activity, uri);
            mp.setOnCompletionListener(p -> onFinished());
            mp.setOnErrorListener((p, what, extra) -> {
                Log.w(TAG, "Playback error " + what + "/" + extra);
                Toast.makeText(activity, R.string.cannot_play, Toast.LENGTH_SHORT).show();
                close();
                return true;
            });
            mp.prepare();
            return mp;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not play " + uri, e);
            mp.release();
            return null;
        }
    }

    void toggle() {
        if (isPlaying()) pause();
        else resume();
    }

    void pause() {
        if (mediaPlayer == null) return;
        if (mediaPlayer.isPlaying()) mediaPlayer.pause();
        audioManager.abandonAudioFocusRequest(focusRequest);
        handler.removeCallbacks(tick);
        showProgress();
        showPlayButton();
        listener.onPlayerChanged();
    }

    private void resume() {
        if (mediaPlayer == null) return;
        audioManager.requestAudioFocus(focusRequest);
        mediaPlayer.start();
        applySpeed();
        handler.removeCallbacks(tick);
        handler.post(tick);
        showPlayButton();
        listener.onPlayerChanged();
    }

    /** Played to the end: go back to the start, ready to play again. */
    private void onFinished() {
        if (mediaPlayer == null) return;
        mediaPlayer.seekTo(0);
        pause();
    }

    private void skip(int deltaMs) {
        if (mediaPlayer == null) return;
        int target = mediaPlayer.getCurrentPosition() + deltaMs;
        seekTo(Math.max(0, Math.min(target, mediaPlayer.getDuration())));
    }

    private void seekTo(int ms) {
        if (mediaPlayer == null) return;
        mediaPlayer.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
        showProgress(ms);
    }

    /** Stops playback and hides the panel. */
    void close() {
        releaseMediaPlayer();
        item = null;
        hide();
        listener.onPlayerChanged();
    }

    /** Call when the screen is destroyed. */
    void release() {
        releaseMediaPlayer();
        worker.shutdownNow();
    }

    private void releaseMediaPlayer() {
        handler.removeCallbacks(tick);
        waveformRequest++;   // ignore a waveform still being worked out
        boostRequest++;      // and a boosted copy nobody is waiting for
        boost = null;
        boostWorking = false;
        showBoost();
        if (mediaPlayer != null) {
            mediaPlayer.release();
            mediaPlayer = null;
            audioManager.abandonAudioFocusRequest(focusRequest);
        }
    }

    private void applySpeed() {
        // Only while playing: setting the speed of a paused player would start it.
        if (!isPlaying()) return;
        try {
            mediaPlayer.setPlaybackParams(
                    mediaPlayer.getPlaybackParams().setSpeed(SPEEDS[speedIndex]));
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not change speed", e);
        }
    }

    // ---------------------------------------------------------------- the quieter voice

    private void toggleBoost() {
        boolean on = !Prefs.isBoostOn(activity);
        Prefs.setBoostOn(activity, on);
        if (item != null && on && boost == null && !boostWorking) requestBoost(true);
        applyBoost();
        if (item != null && on && boost != null && boost.audio == null) {
            Toast.makeText(activity, R.string.boost_not_needed, Toast.LENGTH_SHORT).show();
        }
    }

    /** Works out the boosted copy in the background, playing the original meanwhile. */
    private void requestBoost(boolean asked) {
        int request = ++boostRequest;
        boostWorking = true;
        showBoost();
        VoiceBoost.prepare(activity, item.uri, item.sizeBytes, () -> request == boostRequest, result -> {
            if (request != boostRequest) return;
            boostWorking = false;
            boost = result;
            if (result == null) {
                showBoost();
                if (asked) Toast.makeText(activity, R.string.boost_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            applyBoost();
            if (asked && result.audio == null && Prefs.isBoostOn(activity)) {
                Toast.makeText(activity, R.string.boost_not_needed, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** Plays the boosted copy or the original, whichever is wanted, and shows its waveform. */
    private void applyBoost() {
        boolean on = Prefs.isBoostOn(activity);
        if (mediaPlayer != null && boost != null) {
            boolean wanted = on && boost.audio != null;
            if (wanted != playingBoosted) switchTo(wanted);
            waveform.morphTo(on ? boost.after : boost.before);
        }
        showBoost();
    }

    /** Swaps the sound under the player, carrying on from the same moment. */
    private void switchTo(boolean boosted) {
        Uri uri = boosted ? Uri.fromFile(boost.audio) : item.uri;
        MediaPlayer mp = createPlayer(uri);
        if (mp == null) return;
        int at = mediaPlayer.getCurrentPosition();
        boolean wasPlaying = mediaPlayer.isPlaying();
        handler.removeCallbacks(tick);
        mediaPlayer.release();
        mediaPlayer = mp;
        playingBoosted = boosted;
        mp.seekTo(at, MediaPlayer.SEEK_CLOSEST);
        if (wasPlaying) {
            mp.start();
            applySpeed();
            handler.post(tick);
        } else {
            showProgress(at);
        }
    }

    private void showBoost() {
        boolean on = Prefs.isBoostOn(activity);
        boostKey.setActivated(on);
        boostLed.setBackgroundResource(on ? R.drawable.led_boost_on : R.drawable.led_boost_off);
        boostState.setText(on ? R.string.boost_on : R.string.boost_off);
        boostLcd.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        boostKey.setContentDescription(activity.getString(R.string.boost_voice));
        boolean pulse = on && boostWorking;
        // Screen readers say "on" or "off" by themselves; this adds that it is still working.
        boostKey.setStateDescription(pulse ? activity.getString(R.string.boost_working) : null);
        // While the boosted copy is being made, its light and the LCD blink.
        if (pulse && boostPulse == null) {
            boostPulse = ObjectAnimator.ofFloat(boostLed, View.ALPHA, 1f, 0.2f);
            boostPulse.addUpdateListener(a -> boostLcd.setAlpha(boostLed.getAlpha()));
            boostPulse.setDuration(700);
            boostPulse.setRepeatMode(ValueAnimator.REVERSE);
            boostPulse.setRepeatCount(ValueAnimator.INFINITE);
            boostPulse.start();
        } else if (!pulse && boostPulse != null) {
            boostPulse.cancel();
            boostPulse = null;
            boostLed.setAlpha(1f);
            boostLcd.setAlpha(1f);
        }
    }

    // ---------------------------------------------------------------- display

    /**
     * "Incoming call today at 14:03", with the number first if the title shows a name.
     * Just "Today at 14:03" if the title already says "Incoming call".
     */
    private String describe(Recordings.Item it) {
        String line = Formats.when(activity, it.dateMillis);
        boolean titleIsCaller = it.callerName != null || it.callerNumber != null;
        if (it.incoming != null && titleIsCaller) {
            String direction = activity.getString(it.incoming ? R.string.incoming_call : R.string.outgoing_call);
            line = direction.toLowerCase(Locale.getDefault()) + " " + line;
        }
        if (it.callerName != null && it.callerNumber != null) {
            return it.callerNumber + ", " + line;
        }
        return Formats.capitalize(line);
    }

    private void showProgress() {
        if (mediaPlayer == null) return;
        showProgress(mediaPlayer.getCurrentPosition());
    }

    private void showProgress(int ms) {
        if (mediaPlayer == null || scrubbing) return;
        int total = mediaPlayer.getDuration();
        position.setText(Formats.clock(ms));
        waveform.setProgress(total > 0 ? ms / (float) total : 0f);
    }

    private void showPlayButton() {
        boolean playing = isPlaying();
        playIcon.setImageResource(playing ? R.drawable.ic_key_pause : R.drawable.ic_key_play);
        playLabel.setText(playing ? R.string.pause : R.string.play);
    }

    private void showSpeed() {
        String text = Formats.speed(SPEEDS[speedIndex]);
        speedValue.setText(text);
        speedLcd.setText(text);
        speedKey.setContentDescription(activity.getString(R.string.playback_speed, text));
    }

    private void loadWaveform(Recordings.Item it) {
        if (boost != null) {
            // Worked out together with the boosted copy, on the same scale.
            waveform.setLevels(Prefs.isBoostOn(activity) ? boost.after : boost.before, false);
            return;
        }
        Uri uri = it.uri;
        float[] cached = waveforms.get(uri);
        if (cached != null) {
            waveform.setLevels(cached, false);
            return;
        }
        waveform.setLevels(null, false);
        int request = ++waveformRequest;
        Context appContext = activity.getApplicationContext();
        worker.execute(() -> {
            float[] levels = Waveform.get(appContext, uri, it.sizeBytes);
            if (levels == null) return;
            handler.post(() -> {
                waveforms.put(uri, levels);
                // The boosted copy's waveform may have arrived first; it is more exact.
                if (request == waveformRequest && boost == null) waveform.setLevels(levels, true);
            });
        });
    }

    private void show() {
        if (open) return;
        open = true;
        panel.setVisibility(View.VISIBLE);
        panel.setAlpha(0f);
        panel.post(() -> {
            panel.setTranslationY(panel.getHeight() / 2f);
            panel.animate().translationY(0f).alpha(1f).setDuration(220)
                    .setInterpolator(new DecelerateInterpolator()).start();
        });
    }

    private void hide() {
        if (!open) return;
        open = false;
        panel.animate().translationY(panel.getHeight() / 2f).alpha(0f).setDuration(160)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    if (!open) panel.setVisibility(View.GONE);
                })
                .start();
    }
}
