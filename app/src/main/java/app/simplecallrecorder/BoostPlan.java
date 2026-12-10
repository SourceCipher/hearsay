package app.simplecallrecorder;

import java.util.Arrays;

/**
 * Decides how much to raise each moment of a call so the quieter voice matches the louder one.
 *
 * Android records a call as one mixed track, so the two voices can't be separated. They can
 * be told apart by loudness, though: the phone's own user speaks right into the microphone,
 * while the other person only reaches it faintly. The recording is cut into 20 ms frames,
 * frames with speech are split into a loud group and a quiet group, and frames in the quiet
 * group are raised by the difference between the two. Pauses inside the quiet person's turn
 * are raised too, so the background hiss doesn't pump between their words. The loud voice
 * and long silences stay as they are.
 *
 * Plain Java, so it can be tried out off the phone.
 */
final class BoostPlan {

    static final int FRAME_MS = 20;

    private static final float MIN_DIFFERENCE_DB = 7f;  // voices closer than this are left alone
    private static final float MAX_BOOST_DB = 24f;
    private static final float SPEECH_ABOVE_NOISE_DB = 9f;
    private static final float HYSTERESIS_DB = 1.5f;     // stops flickering between the groups
    private static final float PEAK_LIMIT = 0.9f;        // never push a sample above this
    private static final int MIN_RUN = 10;               // 200 ms: shorter flips are absorbed
    private static final int MIN_RUN_NEIGHBOUR_GAP = 15; // 300 ms
    private static final int HOLD = 30;                  // 600 ms pause inside a quiet turn
    private static final int LEAD_IN = 5;                // 100 ms before the quiet voice starts
    private static final int LEAD_OUT = 10;              // 200 ms after it stops
    private static final int SMOOTHING = 3;              // 60 ms each side
    private static final int WORD_RADIUS = 12;           // 240 ms each side
    private static final int MAX_GAP_IN_WORD = 2;        // 40 ms

    private static final int NOISE = 0;
    private static final int QUIET = 1;
    private static final int LOUD = 2;

    /** Background level, typical level of each voice, and how much the quiet one is raised. */
    final float noiseDb;
    final float quietDb;
    final float loudDb;
    final float boostDb;
    /** Gain for each frame, in dB, 0 or more. Empty if nothing needs raising. */
    final float[] gainDb;

    private BoostPlan(float noiseDb, float quietDb, float loudDb, float boostDb, float[] gainDb) {
        this.noiseDb = noiseDb;
        this.quietDb = quietDb;
        this.loudDb = loudDb;
        this.boostDb = boostDb;
        this.gainDb = gainDb;
    }

    boolean needed() {
        return gainDb.length > 0;
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT,
                "noise %.1f dB, quiet voice %.1f dB, loud voice %.1f dB, boost %.1f dB",
                noiseDb, quietDb, loudDb, boostDb);
    }

    /**
     * @param rmsDb each frame's level in dB below full scale
     * @param peak  each frame's highest sample, from 0 to 1
     * @param n     how many frames are filled in
     */
    static BoostPlan make(float[] rmsDb, float[] peak, int n) {
        float none = Float.NaN;
        if (n < 50) return new BoostPlan(none, none, none, 0f, new float[0]);

        float noise = Math.max(-90f, percentile(Arrays.copyOf(rmsDb, n), 0.10f));
        float[] level = smooth(rmsDb, n, 2);   // 100 ms, enough to follow syllables
        boolean[] active = new boolean[n];
        for (int i = 0; i < n; i++) active[i] = level[i] > noise + SPEECH_ABOVE_NOISE_DB;
        // Judge each moment by the loudest point of the word around it, so the start and
        // end of a loud word, which pass through the quiet range, count as loud.
        float[] word = wordPeaks(level, active, n);

        // Split the frames with speech into a loud and a quiet group.
        float[] speech = new float[n];
        int speechCount = 0;
        for (int i = 0; i < n; i++) {
            if (active[i]) speech[speechCount++] = word[i];
        }
        if (speechCount < 25) return new BoostPlan(noise, none, none, 0f, new float[0]);
        speech = Arrays.copyOf(speech, speechCount);
        float split = otsu(speech);
        float[] loudLevels = new float[speechCount];
        float[] quietLevels = new float[speechCount];
        int loudCount = 0;
        int quietCount = 0;
        for (float v : speech) {
            if (v > split) loudLevels[loudCount++] = v;
            else quietLevels[quietCount++] = v;
        }
        if (loudCount < speechCount * 0.03f || quietCount < speechCount * 0.03f) {
            return new BoostPlan(noise, none, none, 0f, new float[0]);
        }
        float loud = percentile(Arrays.copyOf(loudLevels, loudCount), 0.5f);
        float quiet = percentile(Arrays.copyOf(quietLevels, quietCount), 0.5f);
        if (loud - quiet < MIN_DIFFERENCE_DB) return new BoostPlan(noise, quiet, loud, 0f, new float[0]);
        float boost = Math.min(MAX_BOOST_DB, loud - quiet - 1f);

        int[] label = label(word, active, n, split);
        absorbShortRuns(label, n);

        // How far each frame is from the quiet voice, without crossing the loud one.
        int far = Integer.MAX_VALUE / 2;
        int[] sinceQuiet = new int[n];
        int[] untilQuiet = new int[n];
        int d = far;
        for (int i = 0; i < n; i++) {
            if (label[i] == QUIET) d = 0;
            else if (label[i] == LOUD) d = far;
            else d = Math.min(far, d + 1);
            sinceQuiet[i] = d;
        }
        d = far;
        for (int i = n - 1; i >= 0; i--) {
            if (label[i] == QUIET) d = 0;
            else if (label[i] == LOUD) d = far;
            else d = Math.min(far, d + 1);
            untilQuiet[i] = d;
        }

        float[] gain = new float[n];
        for (int i = 0; i < n; i++) {
            float g;
            if (label[i] == QUIET) {
                g = boost;
            } else if (label[i] == LOUD) {
                g = 0f;
            } else {
                boolean insideTurn = sinceQuiet[i] <= HOLD && untilQuiet[i] <= HOLD;
                g = insideTurn || untilQuiet[i] <= LEAD_IN || sinceQuiet[i] <= LEAD_OUT ? boost : 0f;
            }
            // Never louder than the loud voice, and never clipping.
            if (active[i]) g = Math.min(g, loud + 2f - word[i]);
            if (peak[i] > 0f) g = Math.min(g, (float) (20 * Math.log10(PEAK_LIMIT / peak[i])));
            gain[i] = Math.max(0f, g);
        }

        // Smooth the steps. Taking the minimum first means the average never exceeds what
        // each frame allows, so the loud voice is never raised and peaks stay below the limit.
        float[] smoothed = boxAverage(minimum(gain, n, SMOOTHING), n, SMOOTHING);
        return new BoostPlan(noise, quiet, loud, boost, smoothed);
    }

    /**
     * For each frame with speech, the highest level within {@code WORD_RADIUS} frames, not
     * looking past a pause. Frames without speech get their own level.
     */
    private static float[] wordPeaks(float[] level, boolean[] active, int n) {
        // Number each stretch of speech; gaps of up to two frames don't end a stretch.
        int[] stretch = new int[n];
        int current = 0;
        int lastActive = -100;
        for (int i = 0; i < n; i++) {
            if (!active[i]) {
                stretch[i] = -1;
                continue;
            }
            if (i - lastActive > MAX_GAP_IN_WORD + 1) current++;
            stretch[i] = current;
            lastActive = i;
        }
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            if (!active[i]) {
                out[i] = level[i];
                continue;
            }
            float max = level[i];
            for (int j = Math.max(0, i - WORD_RADIUS); j <= Math.min(n - 1, i + WORD_RADIUS); j++) {
                if (stretch[j] == stretch[i]) max = Math.max(max, level[j]);
            }
            out[i] = max;
        }
        return out;
    }

    /** Noise, quiet voice or loud voice for each frame. */
    private static int[] label(float[] word, boolean[] active, int n, float split) {
        int[] label = new int[n];
        boolean loud = true;
        boolean first = true;
        for (int i = 0; i < n; i++) {
            float v = word[i];
            if (!active[i]) {
                label[i] = NOISE;
                continue;
            }
            if (first) {
                loud = v > split;
                first = false;
            } else if (loud && v < split - HYSTERESIS_DB) {
                loud = false;
            } else if (!loud && v > split + HYSTERESIS_DB) {
                loud = true;
            }
            label[i] = loud ? LOUD : QUIET;
        }
        return label;
    }

    /**
     * A blip of one group in the middle of the other, like the end of a loud word fading
     * through the quiet range, takes the label around it. Pauses don't break a run.
     */
    private static void absorbShortRuns(int[] label, int n) {
        // Runs of speech frames with the same label: start, end (exclusive), speech frames.
        int[] starts = new int[n];
        int[] ends = new int[n];
        int[] sizes = new int[n];
        int runs = 0;
        for (int i = 0; i < n; i++) {
            if (label[i] == NOISE) continue;
            if (runs > 0 && label[starts[runs - 1]] == label[i]) {
                ends[runs - 1] = i + 1;
                sizes[runs - 1]++;
            } else {
                starts[runs] = i;
                ends[runs] = i + 1;
                sizes[runs] = 1;
                runs++;
            }
        }
        for (int r = 1; r < runs - 1; r++) {
            if (sizes[r] >= MIN_RUN) continue;
            if (starts[r] - ends[r - 1] > MIN_RUN_NEIGHBOUR_GAP) continue;
            if (starts[r + 1] - ends[r] > MIN_RUN_NEIGHBOUR_GAP) continue;
            int other = label[starts[r - 1]];
            for (int i = starts[r]; i < ends[r]; i++) {
                if (label[i] != NOISE) label[i] = other;
            }
            // Joined with its neighbours, so later runs compare against the merged run.
            starts[r] = starts[r - 1];
            sizes[r] += sizes[r - 1];
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Average loudness over {@code radius} frames either side, in dB. */
    static float[] smooth(float[] db, int n, int radius) {
        double[] sums = new double[n + 1];
        for (int i = 0; i < n; i++) sums[i + 1] = sums[i] + Math.pow(10, db[i] / 10.0);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            int from = Math.max(0, i - radius);
            int to = Math.min(n, i + radius + 1);
            double mean = (sums[to] - sums[from]) / (to - from);
            out[i] = (float) (10 * Math.log10(Math.max(mean, 1e-12)));
        }
        return out;
    }

    private static float[] minimum(float[] v, int n, int radius) {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            float m = Float.MAX_VALUE;
            for (int j = Math.max(0, i - radius); j <= Math.min(n - 1, i + radius); j++) m = Math.min(m, v[j]);
            out[i] = m;
        }
        return out;
    }

    private static float[] boxAverage(float[] v, int n, int radius) {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            float sum = 0f;
            int count = 0;
            for (int j = Math.max(0, i - radius); j <= Math.min(n - 1, i + radius); j++) {
                sum += v[j];
                count++;
            }
            out[i] = sum / count;
        }
        return out;
    }

    /** Sorts {@code v}. */
    private static float percentile(float[] v, float p) {
        Arrays.sort(v);
        return v[Math.min(v.length - 1, (int) (p * v.length))];
    }

    /** The level that best splits the values into two groups (Otsu's method). */
    private static float otsu(float[] values) {
        float min = Float.MAX_VALUE;
        float max = -Float.MAX_VALUE;
        for (float v : values) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        float binWidth = 0.5f;
        int bins = Math.max(2, (int) Math.ceil((max - min) / binWidth) + 1);
        int[] histogram = new int[bins];
        for (float v : values) histogram[(int) ((v - min) / binWidth)]++;

        double total = values.length;
        double sumAll = 0;
        for (int b = 0; b < bins; b++) sumAll += (double) b * histogram[b];
        double sumBelow = 0;
        double countBelow = 0;
        double best = -1;
        int bestBin = 0;
        for (int b = 0; b < bins; b++) {
            countBelow += histogram[b];
            sumBelow += (double) b * histogram[b];
            double countAbove = total - countBelow;
            if (countBelow == 0 || countAbove == 0) continue;
            double meanBelow = sumBelow / countBelow;
            double meanAbove = (sumAll - sumBelow) / countAbove;
            double between = countBelow * countAbove * (meanBelow - meanAbove) * (meanBelow - meanAbove);
            if (between > best) {
                best = between;
                bestBin = b;
            }
        }
        return min + (bestBin + 1) * binWidth;
    }
}
