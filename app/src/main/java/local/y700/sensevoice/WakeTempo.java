package local.y700.sensevoice;

/** Optional second view of 16 kHz PCM. No phrase, speaker or recording templates. */
final class WakeTempo {
    static final int FRAME = 320;
    private static final int HISTORY = 48;
    private final float[][] frames = new float[HISTORY][FRAME];
    private final int[] lengths = new int[HISTORY];
    private final float[][] partial = new float[FRAME][];
    private int write, queued, steady, tail;
    private double previousEnergy;
    private boolean opening;

    void reset() {
        write = queued = steady = tail = 0;
        previousEnergy = 0;
        opening = false;
    }

    // Prefer a whole number of pitch periods near 10 ms. Score both the
    // waveform and its first difference to avoid treating DC as voicing.
    private int splice(float[] x) {
        double energy = 0, diff = 0;
        for (int i = 1; i < FRAME; i++) {
            energy += x[i]*x[i];
            double d = x[i]-x[i-1];
            diff += d*d;
        }
        double last = previousEnergy;
        previousEnergy = energy;
        if (energy < FRAME*1e-6 || diff < energy*0.00025 ||
                energy > last*3 || last > energy*3) {
            steady = 0;
            return 0;
        }
        int best = 0;
        double score = 0.72;
        for (int lag = 88; lag <= 208; lag++) {
            double ab = 0, sum = 0;
            for (int i = 1; i < FRAME-lag; i++) {
                int j = i+lag;
                float a = x[i], b = x[j], da = a-x[i-1], db = b-x[j-1];
                ab += a*b + 2*da*db;
                sum += a*a + b*b + 2*(da*da+db*db);
            }
            double value = 2*ab/(sum+1e-12) - 0.0006*Math.abs(lag-160);
            if (value > score) { best = lag; score = value; }
        }
        steady = best == 0 ? 0 : Math.min(5,steady+1);
        return steady >= 5 ? best : 0;
    }

    void push(float[] input) {
        int skip = splice(input);
        int size = FRAME-skip;
        float[] out = frames[write];
        if (skip == 0) {
            System.arraycopy(input,0,out,0,FRAME);
        } else {
            // Crossfade aligned waveforms without resampling the pitch.
            for (int i = 0; i < size; i++) {
                float mix = (float)i/(size-1);
                out[i] = input[i] + mix*(input[i+skip]-input[i]);
            }
            if (partial[size] == null) partial[size] = new float[size];
            if (tail == 0) opening = true;
            tail = 60;
        }
        lengths[write] = size;
        write = (write+1)%HISTORY;
        queued = Math.min(HISTORY,queued+1);
        if (tail > 0) tail--;
    }


    boolean active() { return tail > 0; }
    boolean start() { boolean result = opening; opening = false; return result; }

    // Caller consumes immediately. Keep the original stream on real time.
    float[] poll() {
        if (!active() || queued == 0) return null;
        int index = (write+HISTORY-queued--)%HISTORY;
        int size = lengths[index];
        if (size == FRAME) return frames[index];
        float[] result = partial[size];
        System.arraycopy(frames[index],0,result,0,size);
        return result;
    }
}
