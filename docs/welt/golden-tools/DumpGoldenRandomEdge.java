import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/**
 * Generates the edge case golden file of {@link java.util.Random}.
 *
 * <p>Complements {@link DumpGoldenRandom} with:
 * <ol>
 *   <li><b>Extreme seeds</b> {Long.MIN_VALUE, Long.MAX_VALUE, -1, 1}: complete series
 *       (nextInt, nextInt(1), nextInt(1000), nextLong, nextDouble, nextFloat, nextBoolean)
 *       and 5100 nextGaussian per seed, which exercise the fdlibm logarithm thoroughly.</li>
 *   <li><b>The rejection path of nextInt(bound)</b>: the loop
 *       {@code u - (r = u % bound) + m < 0} (with i32 wraparound) only runs for
 *       u ≥ 2^31 - bound + 1, with a probability of ~3e-7 for bound=1000 and ~9e-8 for
 *       bound=3, so the main golden file almost certainly never covers it. This tool
 *       CONSTRUCTS seeds whose FIRST next(31) is exactly a rejected value (in O(1), by
 *       inverting the generator mod 2^48; M is odd and therefore invertible), CONFIRMS the
 *       rejection by counting the calls to next() (CountingRandom: at least 2), and then
 *       writes 100 nextInt(bound) for those seeds. (Scanning consecutive seeds would not
 *       work well: they produce strongly correlated next(31) values, ~288k apart.)</li>
 *   <li><b>Checks</b> on stderr that nextInt(0) and nextInt(-5) throw
 *       IllegalArgumentException.</li>
 * </ol>
 *
 * <p>Run normally ({@code java DumpGoldenRandomEdge <outfile>}); {@code -Xint} is not
 * needed: since JDK 17 {@code Random.nextGaussian()} uses {@code StrictMath.log} and
 * {@code StrictMath.sqrt} (fdlibm), which are deterministic whether compiled or
 * interpreted. Only {@code Math.log} is affected by the Intel LIBM intrinsic, which
 * Random does not use. This is checked at startup.
 *
 * <p>The format is the same as the main golden file: "kind seed index value" (ASCII).
 */
public class DumpGoldenRandomEdge {
    private static final long[] EDGE_SEEDS = {Long.MIN_VALUE, Long.MAX_VALUE, -1L, 1L};
    private static final int SMALL_COUNT = 100;
    private static final int FLOAT_BOOL_COUNT = 200;
    private static final int GAUSSIAN_COUNT = 5100;
    private static final int REJECT_SEEDS_PER_BOUND = 4;
    private static final int REJECT_SERIES_COUNT = 100;

    private static final long MULTIPLIER = 0x5DEECE66DL;
    private static final long ADDEND = 0xBL;
    private static final long SCRAMBLE = 0x5DEECE66DL;
    private static final long MASK48 = (1L << 48) - 1;

    /** Exposes next(), which is protected in java.util.Random. */
    static class ExposedRandom extends Random {
        ExposedRandom(long seed) { super(seed); }
        int nextBits(int bits) { return next(bits); }
    }

    /** Counts the calls to next() made by the real nextInt(bound); 2 or more means the rejection loop ran. */
    static class CountingRandom extends Random {
        int calls;
        CountingRandom(long seed) { super(seed); }
        @Override protected int next(int bits) { calls++; return super.next(bits); }
    }

    public static void main(String[] args) throws IOException {
        checkGaussianSemantics();
        sanityInlineLcg();
        checkIllegalBounds();

        // Rejected ranges, from the JDK algorithm, with u the first next(31) in [0, 2^31):
        //  bound=1000 (m=999): rejected if u - u%1000 + 999 ≥ 2^31, i.e. u ≥ 2147483000;
        //  bound=3    (m=2):   rejected if u ∈ {2147483646, 2147483647}
        final int[] targetsB1000 = {2147483000, 2147483137, 2147483333, 2147483647};
        final int[] targetsB3 = {2147483646, 2147483647, 2147483646, 2147483647};
        final int[] offsetsB3 = {0x00000, 0x03333, 0x05555, 0x07B7B};
        final long[] rejectSeeds1000 = new long[REJECT_SEEDS_PER_BOUND];
        final long[] rejectSeeds3 = new long[REJECT_SEEDS_PER_BOUND];
        for (int i = 0; i < REJECT_SEEDS_PER_BOUND; i++) {
            rejectSeeds1000[i] = constructValidatedRejectionSeed(targetsB1000[i], 0x01234, 1000);
            rejectSeeds3[i] = constructValidatedRejectionSeed(targetsB3[i], offsetsB3[i], 3);
            System.err.println("DumpGoldenRandomEdge: rejection seed bound=1000 #" + i + ": " + rejectSeeds1000[i]);
            System.err.println("DumpGoldenRandomEdge: rejection seed bound=3 #" + i + ": " + rejectSeeds3[i]);
        }

        final Path outPath = (args.length > 0) ? Path.of(args[0]) : null;
        final Writer w = (outPath != null)
                ? Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)
                : new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        long total = 0;
        try {
            emitHeaders(w);
            for (long seed : EDGE_SEEDS) {
                Random r = new Random(seed);
                for (int i = 0; i < SMALL_COUNT; i++) {
                    write(w, "nextInt", seed, i, Integer.toHexString(r.nextInt()));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < SMALL_COUNT; i++) {
                    write(w, "nextInt-bound-1", seed, i, Integer.toHexString(r.nextInt(1)));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < SMALL_COUNT; i++) {
                    write(w, "nextInt-bound-1000", seed, i, Integer.toHexString(r.nextInt(1000)));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < SMALL_COUNT; i++) {
                    write(w, "nextLong", seed, i, Long.toHexString(r.nextLong()));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < SMALL_COUNT; i++) {
                    write(w, "nextDouble", seed, i, Long.toHexString(Double.doubleToRawLongBits(r.nextDouble())));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < GAUSSIAN_COUNT; i++) {
                    write(w, "nextGaussian", seed, i, Long.toHexString(Double.doubleToRawLongBits(r.nextGaussian())));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < FLOAT_BOOL_COUNT; i++) {
                    write(w, "nextFloat", seed, i, Integer.toHexString(Float.floatToRawIntBits(r.nextFloat())));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < FLOAT_BOOL_COUNT; i++) {
                    write(w, "nextBoolean", seed, i, r.nextBoolean() ? "1" : "0");
                    total++;
                }
            }
            for (long seed : rejectSeeds3) {
                final Random r = new Random(seed);
                for (int i = 0; i < REJECT_SERIES_COUNT; i++) {
                    write(w, "nextInt-bound-3", seed, i, Integer.toHexString(r.nextInt(3)));
                    total++;
                }
            }
            for (long seed : rejectSeeds1000) {
                final Random r = new Random(seed);
                for (int i = 0; i < REJECT_SERIES_COUNT; i++) {
                    write(w, "nextInt-bound-1000", seed, i, Integer.toHexString(r.nextInt(1000)));
                    total++;
                }
            }
            w.write("# samples " + total + "\n");
        } finally {
            w.flush();
            w.close();
        }
        System.err.println("DumpGoldenRandomEdge: wrote " + total + " samples"
                + (outPath != null ? " to " + outPath : " to stdout"));
    }

    /**
     * The first next(31) of a seed, without allocating a Random, straight from the
     * java.util.Random specification:
     * seed48 = (seed ^ 0x5DEECE66D) & ((1<<48)-1) ; s = (s*0x5DEECE66D + 0xB) & mask ; u = s >>> (48-31).
     */
    static int firstNext31(long seed) {
        long s = (seed ^ SCRAMBLE) & MASK48;
        s = (s * MULTIPLIER + ADDEND) & MASK48;
        return (int) (s >>> 17);
    }

    /**
     * Construct a seed whose FIRST next(31) is exactly {@code target} (O(1), deterministic).
     * next(31) = ((seed48 * M + B) mod 2^48) >>> 17 with seed48 = (seed ^ K) & mask48.
     * M is odd and therefore invertible mod 2^48: for any s1 in [target<<17, (target<<17)+2^17),
     * seed48 = (s1 - B) * M^{-1} mod 2^48, and seed = seed48 ^ (K & mask48)
     * (setSeed ignores the bits of seed from 48 up). {@code offset} in [0, 2^17) selects s1.
     */
    private static long constructSeedForFirstNext31(int target, int offset) {
        // M^{-1} mod 2^48 by Newton-Hensel iteration (quadratic: 1, 2, 4, 8, 16, 32, >=48 bits)
        long inv = MULTIPLIER;
        for (int i = 0; i < 6; i++) {
            final long r = (MULTIPLIER * inv) & MASK48;
            inv = (inv * ((2 - r) & MASK48)) & MASK48;
        }
        if (((MULTIPLIER * inv) & MASK48) != 1L) {
            throw new IllegalStateException("inversion mod 2^48 failed");
        }
        final long s1 = ((long) target << 17) + offset;
        final long seed48 = ((s1 - ADDEND) * inv) & MASK48;
        return seed48 ^ (SCRAMBLE & MASK48);
    }

    /** Construct a seed and check it, with the inline generator and an actual rejection seen by CountingRandom. */
    private static long constructValidatedRejectionSeed(int target, int offset, int bound) {
        final long seed = constructSeedForFirstNext31(target, offset);
        final int u = firstNext31(seed);
        if (u != target) {
            System.err.println("FATAL: the seed constructed for u=" + target + " produced u=" + u);
            System.exit(6);
        }
        final CountingRandom c = new CountingRandom(seed);
        c.nextInt(bound);
        if (c.calls < 2) {
            System.err.println("FATAL: constructed seed " + seed + " does not trigger the rejection for bound=" + bound);
            System.exit(6);
        }
        return seed;
    }

    private static void sanityInlineLcg() {
        final Random probe = new Random(0x5EEDCA11L);
        for (int i = 0; i < 1000; i++) {
            final long s = probe.nextLong();
            final int inline = firstNext31(s);
            final int real = new ExposedRandom(s).nextBits(31);
            if (inline != real) {
                System.err.println("FATAL: inline generator != java.util.Random.next(31) for seed " + s);
                System.exit(4);
            }
        }
        System.err.println("DumpGoldenRandomEdge: inline LCG == Random.next(31) on 1000 seeds");
    }

    private static void checkIllegalBounds() {
        try {
            new Random(0L).nextInt(0);
            System.err.println("FATAL: nextInt(0) did not throw IllegalArgumentException");
            System.exit(5);
        } catch (IllegalArgumentException e) {
            System.err.println("DumpGoldenRandomEdge: nextInt(0) -> IllegalArgumentException");
        }
        try {
            new Random(0L).nextInt(-5);
            System.err.println("FATAL: nextInt(-5) did not throw IllegalArgumentException");
            System.exit(5);
        } catch (IllegalArgumentException e) {
            System.err.println("DumpGoldenRandomEdge: nextInt(-5) -> IllegalArgumentException");
        }
    }

    private static void emitHeaders(Writer w) throws IOException {
        w.write("# kind seed index value\n");
        w.write("# generated-by: DumpGoldenRandomEdge.java - edge cases beyond the main java.util.Random golden file\n");
        w.write("# run-with: java DumpGoldenRandomEdge <outfile> (no -Xint needed, cf. DumpGoldenRandom.java)\n");
        w.write("# contents: extreme seeds {Long.MIN_VALUE, Long.MAX_VALUE, -1, 1}: 100 nextInt; 100 nextInt-bound-1;"
                + " 100 nextInt-bound-1000; 100 nextLong; 100 nextDouble; " + GAUSSIAN_COUNT + " nextGaussian;"
                + " 200 nextFloat; 200 nextBoolean\n");
        w.write("#          + " + REJECT_SEEDS_PER_BOUND + " constructed seeds (inverting the generator mod 2^48) whose FIRST next(31) triggers"
                + " the rejection loop of nextInt(3), + " + REJECT_SEEDS_PER_BOUND + " for nextInt(1000) -"
                + " " + REJECT_SERIES_COUNT + " draws each (the main golden file never covers this path: probability ~3e-7 per draw)\n");
        w.write("# value-formats: as in java-random-golden.txt\n");
    }

    private static void write(Writer w, String kind, long seed, long index, String value) throws IOException {
        w.write(kind);
        w.write(' ');
        w.write(Long.toString(seed));
        w.write(' ');
        w.write(Long.toString(index));
        w.write(' ');
        w.write(value);
        w.write('\n');
    }

    /** The same safeguard as DumpGoldenRandom: nextGaussian must be derivable from nextDouble and StrictMath (fdlibm). */
    private static void checkGaussianSemantics() {
        final int n = 50;
        for (int i = 0; i < n; i++) {
            final long seed = 0x5EEDF00DL + i * 104729L;
            final Random r = new Random(seed);
            final double g1 = r.nextGaussian();
            final double g2 = r.nextGaussian();
            final Random r2 = new Random(seed);
            double v1, v2, s;
            do {
                v1 = 2 * r2.nextDouble() - 1;
                v2 = 2 * r2.nextDouble() - 1;
                s = v1 * v1 + v2 * v2;
            } while (s >= 1 || s == 0);
            final double mult = StrictMath.sqrt(-2 * StrictMath.log(s) / s);
            if (Double.doubleToRawLongBits(g1) != Double.doubleToRawLongBits(v1 * mult)
                    || Double.doubleToRawLongBits(g2) != Double.doubleToRawLongBits(v2 * mult)) {
                System.err.println("FATAL: nextGaussian() differs from its derivation from nextDouble() and StrictMath for seed " + seed);
                System.exit(2);
            }
        }
        System.err.println("DumpGoldenRandomEdge: nextGaussian == nextDouble()+StrictMath(fdlibm) on " + n + " seeds");
    }
}
