/**
 * Measures one second of stereo samples on the playback capture worker. Each frequency is
 * measured independently per channel to avoid phase cancellation. Keeps only running sums.
 */
package app.lumoremote.fixture.probe;

import java.util.Locale;

final class Levels {
    static final int RATE = 48000;
    private final Bin a = new Bin(440);
    private final Bin b = new Bin(1000);
    private final Bin c = new Bin(1600);
    private final Bin d = new Bin(2100);
    private int frames;
    private int peak;
    private double energy;

    void add(int left, int right) {
        a.add(left, right);
        b.add(left, right);
        c.add(left, right);
        d.add(left, right);
        peak = Math.max(peak, Math.max(Math.abs(left), Math.abs(right)));
        energy += (double) left * left + (double) right * right;
        frames++;
    }

    boolean complete() {
        return frames == RATE;
    }

    String report(int second) {
        return String.format(Locale.ROOT,
                "stage=window second=%d f440=%.1f f1000=%.1f f1600=%.1f f2100=%.1f peak=%.1f total=%.1f",
                second, db(a.amplitude()), db(b.amplitude()), db(c.amplitude()), db(d.amplitude()),
                db(peak), db(Math.sqrt(energy / (2.0 * RATE))));
    }

    private static double db(double magnitude) {
        return 20 * Math.log10(Math.max(1e-6, magnitude / 32768.0));
    }

    /** Goertzel bins at exact integer cycles per window. Report stereo mean-square peak amplitude. */
    private static final class Bin {
        private final double factor;
        private double l1, l2, r1, r2;

        Bin(int frequency) {
            factor = 2 * Math.cos(2 * Math.PI * frequency / RATE);
        }

        void add(int left, int right) {
            double l = left + factor * l1 - l2;
            double r = right + factor * r1 - r2;
            l2 = l1;
            l1 = l;
            r2 = r1;
            r1 = r;
        }

        double amplitude() {
            double power = l1 * l1 + l2 * l2 - factor * l1 * l2 + r1 * r1 + r2 * r2 - factor * r1 * r2;
            return Math.sqrt(2.0 * Math.max(0, power)) / RATE;
        }
    }
}
