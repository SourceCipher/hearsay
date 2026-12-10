package app.simplecallrecorder;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/**
 * Makes a copy of a recording with the quieter voice raised to match the louder one
 * (see {@link BoostPlan}). The recording itself is never changed: the copy lives in the
 * app's cache, so the player can switch between the two and Android can clear the copies
 * when space runs low. Each copy is made once, on one background thread shared by the
 * player and the recorder.
 */
final class VoiceBoost {

    /** What was worked out for one recording. */
    static final class Result {
        /** The boosted copy, or null if both voices are already about as loud. */
        final File audio;
        /** The waveform before and after boosting, on the same scale. */
        final float[] before;
        final float[] after;

        Result(File audio, float[] before, float[] after) {
            this.audio = audio;
            this.before = before;
            this.after = after;
        }
    }

    interface Callback {
        /** Called on the main thread. {@code result} is null if the recording couldn't be read. */
        void onDone(Result result);
    }

    private static final String TAG = "CallRecorder";
    private static final int CACHE_VERSION = 1;
    private static final int BIT_RATE = 64_000;   // same as the recorder
    private static final long TIMEOUT_US = 10_000;
    private static final int MAX_IDLE_WAITS = 300;  // about 3 s without progress
    private static final int MAX_POINTS = 100;    // waveform points, as in Waveform
    private static final long MIN_POINT_US = 50_000;
    private static final long MAX_KEPT_BYTES = 400L << 20;   // about 75 minutes
    private static final long MIN_FREE_BYTES = 200L << 20;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            r.run();
        }, "VoiceBoost");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private VoiceBoost() {
    }

    /** What was worked out earlier, or null. Reads one small file. */
    static Result cached(Context context, Uri uri, long sizeBytes) {
        File levels = levelsFile(context, uri, sizeBytes);
        if (!levels.exists()) return null;
        try {
            byte[] bytes = Files.readAllBytes(levels.toPath());
            if (bytes.length < 3 || bytes[0] != CACHE_VERSION) return null;
            boolean hasAudio = bytes[1] != 0;
            int points = bytes[2] & 0xFF;
            if (bytes.length != 3 + 2 * points) return null;
            float[] before = new float[points];
            float[] after = new float[points];
            for (int i = 0; i < points; i++) {
                before[i] = (bytes[3 + i] & 0xFF) / 255f;
                after[i] = (bytes[3 + points + i] & 0xFF) / 255f;
            }
            File audio = audioFile(context, uri, sizeBytes);
            if (hasAudio && !audio.exists()) return null;   // the copy was cleared away
            return new Result(hasAudio ? audio : null, before, after);
        } catch (IOException e) {
            Log.w(TAG, "Could not read cached voice boost", e);
            return null;
        }
    }

    /**
     * Makes the boosted copy in the background, unless it exists already.
     * {@code wanted} is asked just before starting, so requests nobody needs any more are
     * skipped. {@code callback} may be null.
     */
    static void prepare(Context context, Uri uri, long sizeBytes, BooleanSupplier wanted, Callback callback) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            Result result = cached(app, uri, sizeBytes);
            if (result == null) {
                if (!wanted.getAsBoolean()) return;
                result = make(app, uri, sizeBytes);
            }
            if (callback != null) {
                Result done = result;
                MAIN.post(() -> callback.onDone(done));
            }
        });
    }

    /** Removes the copy of a deleted recording. */
    static void forget(Context context, Uri uri) {
        String prefix = uri.getLastPathSegment() + "-";
        File[] files = cacheDir(context).listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().startsWith(prefix)) f.delete();
        }
    }

    private static File cacheDir(Context context) {
        return new File(context.getCacheDir(), "boosted");
    }

    private static File audioFile(Context context, Uri uri, long sizeBytes) {
        return new File(cacheDir(context), uri.getLastPathSegment() + "-" + sizeBytes + ".m4a");
    }

    private static File levelsFile(Context context, Uri uri, long sizeBytes) {
        return new File(cacheDir(context), uri.getLastPathSegment() + "-" + sizeBytes + ".levels");
    }

    // ---------------------------------------------------------------- making the copy

    private static Result make(Context context, Uri uri, long sizeBytes) {
        long started = SystemClock.elapsedRealtime();
        File dir = cacheDir(context);
        dir.mkdirs();
        // Decoding is the slow part, so the decoded sound is kept for the second pass when
        // there is room for it (about 5 MB a minute).
        File decoded = new File(dir, "decoded.pcm");
        long decodedBytes = sizeBytes * 12;   // AAC at 64 kbit/s to 16-bit samples at 44.1 kHz
        boolean keep = decodedBytes < MAX_KEPT_BYTES && dir.getUsableSpace() > decodedBytes * 2 + MIN_FREE_BYTES;
        Analysis analysis = new Analysis(keep ? decoded : null);
        try {
            if (!decode(context, uri, analysis)) return null;
            analysis.finish();
            BoostPlan plan = BoostPlan.make(analysis.rmsDb, analysis.peak, analysis.frames);
            long analysed = SystemClock.elapsedRealtime();

            File audio = audioFile(context, uri, sizeBytes);
            if (plan.needed()) {
                File partial = new File(dir, audio.getName() + ".partial");
                Writer writer = new Writer(partial, analysis, plan.gainDb);
                boolean written;
                try {
                    written = (analysis.kept() ? replay(decoded, analysis.sampleRate, writer)
                            : decode(context, uri, writer)) && writer.finish();
                } catch (RuntimeException e) {
                    Log.w(TAG, "Could not write the boosted copy", e);
                    written = false;
                } finally {
                    writer.release();
                }
                if (!written || !partial.renameTo(audio)) {
                    partial.delete();
                    return null;
                }
            }

            float[][] levels = waveforms(analysis, plan);
            Result result = new Result(plan.needed() ? audio : null, levels[0], levels[1]);
            save(levelsFile(context, uri, sizeBytes), result);
            Log.i(TAG, "Voice boost: " + plan + ", took " + (analysed - started) + " + "
                    + (SystemClock.elapsedRealtime() - analysed) + " ms for "
                    + analysis.frames * BoostPlan.FRAME_MS + " ms of audio");
            return result;
        } finally {
            analysis.close();
            decoded.delete();
        }
    }

    /** Feeds the sound decoded in the first pass to the second. */
    private static boolean replay(File decoded, int sampleRate, Sink sink) {
        sink.start(sampleRate);
        byte[] bytes = new byte[32_768];
        float[] samples = new float[bytes.length / 2];
        try (java.io.InputStream in = new java.io.BufferedInputStream(new java.io.FileInputStream(decoded), 1 << 16)) {
            int carry = 0;
            while (true) {
                int read = in.read(bytes, carry, bytes.length - carry);
                if (read < 0) break;
                int available = carry + read;
                int count = available / 2;
                for (int i = 0; i < count; i++) {
                    samples[i] = (short) ((bytes[2 * i] & 0xFF) | (bytes[2 * i + 1] << 8)) / 32768f;
                }
                if (!sink.write(samples, count)) return false;
                carry = available - count * 2;
                if (carry > 0) bytes[0] = bytes[available - 1];
            }
            return true;
        } catch (IOException e) {
            Log.w(TAG, "Could not read back the decoded sound", e);
            return false;
        }
    }

    private static void save(File file, Result result) {
        int points = result.before.length;
        byte[] bytes = new byte[3 + 2 * points];
        bytes[0] = CACHE_VERSION;
        bytes[1] = (byte) (result.audio != null ? 1 : 0);
        bytes[2] = (byte) points;
        for (int i = 0; i < points; i++) {
            bytes[3 + i] = (byte) Math.round(result.before[i] * 255);
            bytes[3 + points + i] = (byte) Math.round(result.after[i] * 255);
        }
        File partial = new File(file.getPath() + ".partial");
        try (FileOutputStream out = new FileOutputStream(partial)) {
            out.write(bytes);
        } catch (IOException e) {
            Log.w(TAG, "Could not save voice boost", e);
            partial.delete();
            return;
        }
        if (!partial.renameTo(file)) partial.delete();
    }

    /** The waveform before and after, from the frames, scaled together. */
    private static float[][] waveforms(Analysis a, BoostPlan plan) {
        long durationUs = (long) a.frames * BoostPlan.FRAME_MS * 1000;
        if (a.durationUs > 0) durationUs = a.durationUs;
        int points = (int) Math.max(8, Math.min(MAX_POINTS, durationUs / MIN_POINT_US));
        double[] before = new double[points];
        double[] after = new double[points];
        int[] counts = new int[points];
        for (int f = 0; f < a.frames; f++) {
            int p = (int) Math.min(points - 1, (long) f * points / Math.max(1, a.frames));
            double energy = Math.pow(10, a.rmsDb[f] / 10.0);
            float gain = plan.needed() ? plan.gainDb[f] : 0f;
            before[p] += energy;
            after[p] += energy * Math.pow(10, gain / 10.0);
            counts[p]++;
        }
        float[] b = new float[points];
        float[] c = new float[points];
        float max = 0f;
        for (int p = 0; p < points; p++) {
            if (counts[p] == 0) continue;
            b[p] = (float) Math.sqrt(before[p] / counts[p]);
            c[p] = (float) Math.sqrt(after[p] / counts[p]);
            max = Math.max(max, Math.max(b[p], c[p]));
        }
        Waveform.normalise(b, max);
        Waveform.normalise(c, max);
        return new float[][]{b, c};
    }

    // ---------------------------------------------------------------- decoding

    /** Receives the decoded sound, mixed down to one channel, from -1 to 1. */
    private interface Sink {
        void start(int sampleRate);

        /** Returns false to stop. */
        boolean write(float[] samples, int count);
    }

    /** Decodes the whole recording into {@code sink}. Returns false if it couldn't. */
    private static boolean decode(Context context, Uri uri, Sink sink) {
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
            if (format == null) return false;
            if (sink instanceof Analysis && format.containsKey(MediaFormat.KEY_DURATION)) {
                ((Analysis) sink).durationUs = format.getLong(MediaFormat.KEY_DURATION);
            }
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();

            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 1);
            int sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 44_100);
            boolean floats = false;
            boolean started = false;
            float[] mono = new float[0];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            int idle = 0;
            while (true) {
                if (Thread.currentThread().isInterrupted()) return false;
                while (!inputDone) {
                    int in = codec.dequeueInputBuffer(0);
                    if (in < 0) break;
                    ByteBuffer buffer = codec.getInputBuffer(in);
                    int size = buffer == null ? -1 : extractor.readSampleData(buffer, 0);
                    if (size < 0) {
                        codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(in, 0, size, extractor.getSampleTime(), 0);
                        extractor.advance();
                    }
                }

                int out = codec.dequeueOutputBuffer(info, TIMEOUT_US);
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat f = codec.getOutputFormat();
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, channels);
                    sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE, sampleRate);
                    floats = f.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            == AudioFormat.ENCODING_PCM_FLOAT;
                    continue;
                }
                if (out < 0) {
                    if (++idle > MAX_IDLE_WAITS) {
                        Log.w(TAG, "Decoder stopped responding");
                        return false;
                    }
                    continue;
                }
                idle = 0;
                if (!started) {
                    sink.start(sampleRate);
                    started = true;
                }
                if (info.size > 0) {
                    ByteBuffer buffer = codec.getOutputBuffer(out);
                    if (buffer != null) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        buffer.order(ByteOrder.nativeOrder());
                        int count = info.size / (floats ? 4 : 2) / Math.max(1, channels);
                        if (mono.length < count) mono = new float[count];
                        mixDown(buffer, floats, channels, mono, count);
                        if (!sink.write(mono, count)) {
                            codec.releaseOutputBuffer(out, false);
                            return false;
                        }
                    }
                }
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return started;
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not decode " + uri, e);
            return false;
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

    private static void mixDown(ByteBuffer buffer, boolean floats, int channels, float[] mono, int count) {
        if (floats) {
            FloatBuffer in = buffer.asFloatBuffer();
            for (int i = 0; i < count; i++) {
                float sum = 0f;
                for (int c = 0; c < channels; c++) sum += in.get();
                mono[i] = sum / channels;
            }
        } else {
            ShortBuffer in = buffer.asShortBuffer();
            for (int i = 0; i < count; i++) {
                int sum = 0;
                for (int c = 0; c < channels; c++) sum += in.get();
                mono[i] = sum / (32768f * channels);
            }
        }
    }

    /** First pass: the level and peak of every 20 ms frame, and optionally the sound itself. */
    private static final class Analysis implements Sink {
        long durationUs;
        int sampleRate;
        int frameLength;
        float[] rmsDb = new float[3000];
        float[] peak = new float[3000];
        int frames;
        private double sum;
        private float max;
        private int filled;
        private java.io.OutputStream keep;   // 16-bit samples, or null
        private boolean keptAll;
        private byte[] bytes = new byte[0];

        Analysis(File decoded) {
            if (decoded == null) return;
            try {
                keep = new java.io.BufferedOutputStream(new FileOutputStream(decoded), 1 << 16);
            } catch (IOException e) {
                Log.w(TAG, "Could not keep the decoded sound", e);
            }
        }

        @Override
        public void start(int sampleRate) {
            this.sampleRate = sampleRate;
            frameLength = Math.max(1, sampleRate * BoostPlan.FRAME_MS / 1000);
        }

        @Override
        public boolean write(float[] samples, int count) {
            for (int i = 0; i < count; i++) {
                float v = samples[i];
                sum += v * v;
                max = Math.max(max, Math.abs(v));
                if (++filled == frameLength) addFrame();
            }
            if (keep != null) {
                if (bytes.length < count * 2) bytes = new byte[count * 2];
                for (int i = 0; i < count; i++) {
                    int s = Math.round(Math.max(-1f, Math.min(1f, samples[i])) * 32767f);
                    bytes[2 * i] = (byte) s;
                    bytes[2 * i + 1] = (byte) (s >> 8);
                }
                try {
                    keep.write(bytes, 0, count * 2);
                } catch (IOException e) {
                    Log.w(TAG, "Could not keep the decoded sound", e);
                    close();
                }
            }
            return true;
        }

        /** Call when everything was decoded. */
        void finish() {
            if (keep == null) return;
            try {
                keep.close();
                keptAll = true;
            } catch (IOException e) {
                Log.w(TAG, "Could not keep the decoded sound", e);
            }
            keep = null;
        }

        /** True if the whole sound was kept, so it needn't be decoded again. */
        boolean kept() {
            return keptAll;
        }

        void close() {
            if (keep == null) return;
            try {
                keep.close();
            } catch (IOException ignored) {
            }
            keep = null;
        }

        private void addFrame() {
            if (frames == rmsDb.length) {
                rmsDb = Arrays.copyOf(rmsDb, frames * 2);
                peak = Arrays.copyOf(peak, frames * 2);
            }
            rmsDb[frames] = (float) (10 * Math.log10(Math.max(sum / filled, 1e-10)));
            peak[frames] = max;
            frames++;
            sum = 0;
            max = 0f;
            filled = 0;
        }
    }

    // ---------------------------------------------------------------- encoding

    /** Second pass: applies the gains and encodes the result. */
    private static final class Writer implements Sink {
        private final File file;
        private final Analysis analysis;
        private final float[] gains;   // linear, one per frame
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private MediaCodec encoder;
        private MediaMuxer muxer;
        private int track = -1;
        private boolean muxing;
        private int sampleRate;
        private long position;     // samples read
        private long queued;       // samples given to the encoder

        Writer(File file, Analysis analysis, float[] gainDb) {
            this.file = file;
            this.analysis = analysis;
            gains = new float[gainDb.length];
            for (int i = 0; i < gainDb.length; i++) gains[i] = (float) Math.pow(10, gainDb[i] / 20.0);
        }

        @Override
        public void start(int sampleRate) {
            this.sampleRate = sampleRate;
            try {
                MediaFormat format = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1);
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
                // Large input buffers: fewer trips to the encoder, about twice as fast.
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 << 16);
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                encoder.start();
                muxer = new MediaMuxer(file.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            } catch (IOException e) {
                throw new IllegalStateException("Could not set up the encoder", e);
            }
        }

        @Override
        public boolean write(float[] samples, int count) {
            if (encoder == null) return false;
            int frameLength = analysis.frameLength;
            int half = frameLength / 2;
            int last = gains.length - 1;
            for (int i = 0; i < count; i++, position++) {
                // The gain moves smoothly from the middle of one frame to the middle of the next.
                long offset = position - half;
                int f = (int) Math.floorDiv(offset, (long) frameLength);
                float t = (offset - (long) f * frameLength) / (float) frameLength;
                float g0 = gains[Math.max(0, Math.min(last, f))];
                float g1 = gains[Math.max(0, Math.min(last, f + 1))];
                float v = samples[i] * (g0 + (g1 - g0) * t);
                samples[i] = Math.max(-1f, Math.min(1f, v));
            }
            return feed(samples, count, false);
        }

        boolean finish() {
            return encoder != null && feed(null, 0, true) && drain(true) && stopMuxer();
        }

        private boolean feed(float[] samples, int count, boolean end) {
            int done = 0;
            int waits = 0;
            while (done < count || end) {
                int in = encoder.dequeueInputBuffer(TIMEOUT_US);
                if (in < 0) {
                    if (!drain(false) || ++waits > MAX_IDLE_WAITS) return false;
                    continue;
                }
                waits = 0;
                long timeUs = queued * 1_000_000L / sampleRate;
                if (end) {
                    encoder.queueInputBuffer(in, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    return true;
                }
                ByteBuffer buffer = encoder.getInputBuffer(in);
                if (buffer == null) return false;
                buffer.clear();
                buffer.order(ByteOrder.nativeOrder());
                int n = Math.min(count - done, buffer.remaining() / 2);
                for (int i = 0; i < n; i++) buffer.putShort((short) Math.round(samples[done + i] * 32767f));
                encoder.queueInputBuffer(in, 0, n * 2, timeUs, 0);
                queued += n;
                done += n;
                if (!drain(false)) return false;
            }
            return true;
        }

        /** Moves finished audio from the encoder into the file. */
        private boolean drain(boolean untilEnd) {
            int waits = 0;
            while (true) {
                int out = encoder.dequeueOutputBuffer(info, untilEnd ? TIMEOUT_US : 0);
                if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!untilEnd) return true;
                    if (++waits > MAX_IDLE_WAITS) return false;
                    continue;
                }
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(encoder.getOutputFormat());
                    muxer.start();
                    muxing = true;
                    continue;
                }
                if (out < 0) continue;
                waits = 0;
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0 && muxing) {
                    ByteBuffer buffer = encoder.getOutputBuffer(out);
                    if (buffer != null) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        muxer.writeSampleData(track, buffer, info);
                    }
                }
                encoder.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
            }
        }

        private boolean stopMuxer() {
            if (!muxing) return false;
            muxer.stop();
            muxing = false;
            return true;
        }

        void release() {
            if (encoder != null) {
                try {
                    encoder.stop();
                } catch (RuntimeException ignored) {
                }
                encoder.release();
                encoder = null;
            }
            if (muxer != null) {
                try {
                    if (muxing) muxer.stop();
                } catch (RuntimeException ignored) {
                }
                muxer.release();
                muxer = null;
            }
        }
    }
}
