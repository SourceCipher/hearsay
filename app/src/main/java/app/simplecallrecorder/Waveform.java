package app.simplecallrecorder;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * Works out how loud a recording is along its length, for the player's waveform.
 *
 * Each piece of audio takes the decoder a moment, so the work is capped: short recordings
 * are decoded completely, longer ones are sampled with a few frames from the middle of each
 * stretch, fed to the decoder as one continuous run. That is plenty to show where people
 * were talking. Results are kept in the app's cache, so each recording is only worked out
 * once. Runs on a background thread.
 */
final class Waveform {

    private static final String TAG = "CallRecorder";
    private static final long FRAME_US = 1024 * 1_000_000L / 44_100;   // one AAC frame, about 23 ms
    private static final int MAX_POINTS = 100;
    private static final int FRAMES_PER_POINT = 3;                     // when sampling
    private static final long MIN_POINT_US = 50_000;
    private static final long OUTPUT_TIMEOUT_US = 2_000;
    private static final int MAX_IDLE_WAITS = 500;                     // give up after ~1 s without output
    private static final long TIME_LIMIT_MS = 20_000;                  // never block the next waveform for long

    private Waveform() {
    }

    /** Levels from 0 to 1, from the cache if possible. Null if the file can't be read. */
    static float[] get(Context context, Uri uri, long sizeBytes) {
        File cached = cacheFile(context, uri, sizeBytes);
        try {
            if (cached.exists()) {
                byte[] bytes = Files.readAllBytes(cached.toPath());
                float[] levels = new float[bytes.length];
                for (int i = 0; i < bytes.length; i++) levels[i] = (bytes[i] & 0xFF) / 255f;
                return levels;
            }
        } catch (IOException e) {
            Log.w(TAG, "Could not read cached waveform", e);
        }

        float[] levels = compute(context, uri);
        if (levels != null) {
            byte[] bytes = new byte[levels.length];
            for (int i = 0; i < levels.length; i++) bytes[i] = (byte) Math.round(levels[i] * 255);
            cached.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(cached)) {
                out.write(bytes);
            } catch (IOException e) {
                Log.w(TAG, "Could not cache waveform", e);
            }
        }
        return levels;
    }

    private static File cacheFile(Context context, Uri uri, long sizeBytes) {
        // The MediaStore id stays the same when a recording is renamed; the size changes
        // if the file is replaced.
        return new File(new File(context.getCacheDir(), "waveforms"),
                uri.getLastPathSegment() + "-" + sizeBytes);
    }

    private static float[] compute(Context context, Uri uri) {
        long started = SystemClock.elapsedRealtime();
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(context, uri, null);
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    extractor.selectTrack(i);
                    format = f;
                    break;
                }
            }
            if (format == null || !format.containsKey(MediaFormat.KEY_DURATION)) return null;
            long durationUs = format.getLong(MediaFormat.KEY_DURATION);
            if (durationUs <= 0) return null;

            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            int points = (int) Math.max(8, Math.min(MAX_POINTS, durationUs / MIN_POINT_US));
            boolean full = durationUs / FRAME_US <= (long) points * FRAMES_PER_POINT;
            long[] from;
            long[] to;
            if (full) {
                from = new long[]{0};
                to = new long[]{durationUs};
            } else {
                // Single frames spread evenly across each point's stretch, so a pause between
                // sentences doesn't make a stretch of conversation look silent.
                int n = points * FRAMES_PER_POINT;
                from = new long[n];
                to = new long[n];
                for (int i = 0; i < n; i++) {
                    from[i] = durationUs * (2L * i + 1) / (2L * n);
                    to[i] = from[i] + FRAME_US / 2;
                }
            }

            double[] sums = new double[points];
            long[] counts = new long[points];
            if (!decode(extractor, codec, info, from, to, durationUs, sums, counts)) return null;

            float[] levels = new float[points];
            for (int p = 0; p < points; p++) {
                levels[p] = counts[p] == 0 ? 0f : (float) (Math.sqrt(sums[p] / counts[p]) / 32768.0);
            }
            normalise(levels);
            Log.i(TAG, "Waveform of " + durationUs / 1000 + " ms" + (full ? "" : ", sampled")
                    + ", took " + (SystemClock.elapsedRealtime() - started) + " ms");
            return levels;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not read waveform of " + uri, e);
            return null;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (RuntimeException ignored) {
                }
                codec.release();
            }
            extractor.release();
        }
    }

    /**
     * Decodes the stretches {@code from[i]..to[i]} one after another in a single run, adding
     * each sample's square to the point its time falls in. Jumping between stretches without
     * resetting the decoder blurs a few milliseconds at each jump, which doesn't matter here.
     * Returns false if interrupted, or if the decoder stalls.
     */
    private static boolean decode(MediaExtractor extractor, MediaCodec codec, MediaCodec.BufferInfo info,
                                  long[] from, long[] to, long durationUs, double[] sums, long[] counts) {
        int points = sums.length;
        int stretch = 0;
        extractor.seekTo(from[0], MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        boolean inputDone = false;
        int idle = 0;
        long deadline = SystemClock.elapsedRealtime() + TIME_LIMIT_MS;
        while (true) {
            if (Thread.currentThread().isInterrupted()) return false;
            if (SystemClock.elapsedRealtime() > deadline) {
                Log.w(TAG, "Waveform took too long, giving up");
                return false;
            }

            // Give the decoder as much as it will take, without waiting.
            while (!inputDone) {
                int in = codec.dequeueInputBuffer(0);
                if (in < 0) break;
                ByteBuffer buffer = codec.getInputBuffer(in);
                int size = extractor.readSampleData(buffer, 0);
                long time = extractor.getSampleTime();
                // Past the end of this stretch (or of the file): jump to the next stretch.
                while (size < 0 || time > to[stretch]) {
                    if (++stretch >= from.length) break;
                    extractor.seekTo(from[stretch], MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    size = extractor.readSampleData(buffer, 0);
                    time = extractor.getSampleTime();
                }
                if (stretch >= from.length) {
                    codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    inputDone = true;
                } else {
                    codec.queueInputBuffer(in, 0, size, time, 0);
                    extractor.advance();
                }
            }

            int out = codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US);
            if (out < 0) {
                if (out == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone && ++idle > MAX_IDLE_WAITS) {
                    return true;   // the decoder never confirmed the end; use what we have
                }
                continue;
            }
            idle = 0;
            long time = info.presentationTimeUs;
            if (info.size > 0 && time >= 0) {
                ByteBuffer buffer = codec.getOutputBuffer(out);
                if (buffer != null) {
                    int p = (int) Math.min(points - 1, time * points / durationUs);
                    buffer.position(info.offset);
                    buffer.limit(info.offset + info.size);
                    ShortBuffer samples = buffer.order(ByteOrder.nativeOrder()).asShortBuffer();
                    double sum = 0;
                    int n = samples.remaining();
                    while (samples.hasRemaining()) {
                        int v = samples.get();
                        sum += (double) v * v;
                    }
                    sums[p] += sum;
                    counts[p] += n;
                }
            }
            codec.releaseOutputBuffer(out, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
        }
    }

    /** Scales so the loudest moment fills the height, and lifts quiet speech a little. */
    private static void normalise(float[] levels) {
        float max = 0;
        for (float v : levels) max = Math.max(max, v);
        normalise(levels, max);
    }

    /** Scales so that {@code max} fills the height, and lifts quiet speech a little. */
    static void normalise(float[] levels, float max) {
        if (max < 0.0005f) {
            Arrays.fill(levels, 0f);   // silence
            return;
        }
        for (int i = 0; i < levels.length; i++) {
            levels[i] = (float) Math.pow(levels[i] / max, 0.8);
        }
    }
}
