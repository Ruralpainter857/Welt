import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/**
 * Generates the golden file of the 48-bit {@link java.util.Random} generator (JDK 17+ semantics).
 *
 * <p>Output: one line per sample, "kind seed index value", written to the file named by
 * args[0] (UTF-8/ASCII, LF line endings), or to stdout without arguments. Read by the
 * bit for bit tests in {@code welt-core/src/rng/java_random.rs}.
 *
 * <p><b>nextGaussian is deterministic</b>: since JDK 17 {@code Random.nextGaussian()} calls
 * {@code StrictMath.log(s)} and {@code StrictMath.sqrt} (the bytecode of Temurin 21.0.9 has
 * {@code mult = StrictMath.sqrt(-2 * StrictMath.log(s) / s)}), with fdlibm semantics
 * ({@code java.lang.FdLibm$Log}), identical whether compiled or interpreted. {@code Math.log}
 * and {@code StrictMath.log} can differ, but {@code Random.nextGaussian()} explicitly calls
 * {@code StrictMath}. At startup this tool CHECKS that {@code nextGaussian()} can be derived
 * from {@code nextDouble()} and {@code StrictMath} (exiting with status 2 otherwise) rather
 * than produce a golden file that cannot be reproduced.
 *
 * <p>Contents, for seeds 0, 12345 and -987654321:
 * <ul>
 *   <li>1000× {@code nextInt()}</li>
 *   <li>{@code nextInt(bound)} ×100 pour bound ∈ {2, 3, 16, 256, 1000, 2147483647, 1073741824}</li>
 *   <li>500× {@code nextLong()}, 500× {@code nextDouble()}, 500× {@code nextGaussian()}</li>
 *   <li>200× {@code nextFloat()}, 200× {@code nextBoolean()}</li>
 *   <li>the WorldPainter pattern: 100 pairs (x,y) of the grid [0..9]²:
 *       {@code new Random(42 + x*65537L + y*4099L).nextInt(256)}
 *       (see {@code Terrain.getSurfaceObject}), with index = 10*x+y</li>
 * </ul>
 * Total: 3×3600 + 100 = 10900 samples.
 */
public class DumpGoldenRandom {
    private static final long[] SEEDS = {0L, 12345L, -987654321L};
    private static final int[] BOUNDS = {2, 3, 16, 256, 1000, 2147483647, 1073741824};
    private static final int NEXT_INT_COUNT = 1000;
    private static final int BOUND_COUNT = 100;
    private static final int LONG_COUNT = 500;
    private static final int DOUBLE_COUNT = 500;
    private static final int GAUSSIAN_COUNT = 500;
    private static final int FLOAT_COUNT = 200;
    private static final int BOOLEAN_COUNT = 200;
    private static final int WP_GRID = 10; // 10×10 = 100 couples (x,y)

    public static void main(String[] args) throws IOException {
        checkGaussianSemantics();
        final Path outPath = (args.length > 0) ? Path.of(args[0]) : null;
        final Writer w = (outPath != null)
                ? Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)
                : new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        long total = 0;
        try {
            emitHeaders(w);
            for (long seed : SEEDS) {
                Random r = new Random(seed);
                for (int i = 0; i < NEXT_INT_COUNT; i++) {
                    write(w, "nextInt", seed, i, Integer.toHexString(r.nextInt()));
                    total++;
                }
                for (int bound : BOUNDS) {
                    r = new Random(seed);
                    for (int i = 0; i < BOUND_COUNT; i++) {
                        write(w, "nextInt-bound-" + bound, seed, i, Integer.toHexString(r.nextInt(bound)));
                        total++;
                    }
                }
                r = new Random(seed);
                for (int i = 0; i < LONG_COUNT; i++) {
                    write(w, "nextLong", seed, i, Long.toHexString(r.nextLong()));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < DOUBLE_COUNT; i++) {
                    write(w, "nextDouble", seed, i, Long.toHexString(Double.doubleToRawLongBits(r.nextDouble())));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < GAUSSIAN_COUNT; i++) {
                    write(w, "nextGaussian", seed, i, Long.toHexString(Double.doubleToRawLongBits(r.nextGaussian())));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < FLOAT_COUNT; i++) {
                    write(w, "nextFloat", seed, i, Integer.toHexString(Float.floatToRawIntBits(r.nextFloat())));
                    total++;
                }
                r = new Random(seed);
                for (int i = 0; i < BOOLEAN_COUNT; i++) {
                    write(w, "nextBoolean", seed, i, r.nextBoolean() ? "1" : "0");
                    total++;
                }
            }
            // Pattern WorldPainter (Terrain.getSurfaceObject) : un tirage par couple (x,y).
            for (int y = 0; y < WP_GRID; y++) {
                for (int x = 0; x < WP_GRID; x++) {
                    final long wpSeed = 42L + x * 65537L + y * 4099L;
                    final int value = new Random(wpSeed).nextInt(256);
                    write(w, "wpPattern", wpSeed, 10 * x + y, Integer.toHexString(value));
                    total++;
                }
            }
            w.write("# samples " + total + "\n");
        } finally {
            w.flush();
            w.close();
        }
        System.err.println("DumpGoldenRandom: wrote " + total + " samples"
                + (outPath != null ? " to " + outPath : " to stdout"));
    }

    private static void emitHeaders(Writer w) throws IOException {
        w.write("# kind seed index value\n");
        w.write("# generated-by: DumpGoldenRandom.java - java.util.Random golden dump\n");
        w.write("# java.version=" + System.getProperty("java.version")
                + " java.vm.name=" + System.getProperty("java.vm.name")
                + " os.arch=" + System.getProperty("os.arch") + "\n");
        w.write("# run-with: java DumpGoldenRandom <outfile> (no -Xint needed: nextGaussian uses StrictMath.log/sqrt = fdlibm, deterministic in all modes; self-checked at startup)\n");
        w.write("# value-formats: seed=signed-decimal; int=unsigned-hex Integer.toHexString; long=unsigned-hex Long.toHexString;"
                + " double=hex of Double.doubleToRawLongBits; float=hex of Float.floatToRawIntBits; boolean=0|1\n");
        w.write("# kinds: nextInt; nextInt-bound-<b> with b in {2,3,16,256,1000,2147483647,1073741824};"
                + " nextLong; nextDouble; nextGaussian; nextFloat; nextBoolean; wpPattern\n");
        w.write("# wpPattern: index=10*x+y with x,y in 0..9, seed=42+x*65537+y*4099 (Terrain.getSurfaceObject pattern), value=nextInt(256)\n");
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

    /**
     * Safeguard: Random.nextGaussian() must be derivable bit for bit from the nextDouble()
     * sequence of the same seed with StrictMath.log and StrictMath.sqrt (JDK 17+ semantics,
     * fdlibm, which the Rust port reproduces). Exits with status 2 otherwise.
     */
    private static void checkGaussianSemantics() {
        final int n = 100;
        for (int i = 0; i < n; i++) {
            final long seed = 0x5EED0000L + i * 7919L;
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
            final double expect1 = v1 * mult;
            final double expect2 = v2 * mult;
            if (Double.doubleToRawLongBits(g1) != Double.doubleToRawLongBits(expect1)
                    || Double.doubleToRawLongBits(g2) != Double.doubleToRawLongBits(expect2)) {
                System.err.println("FATAL: nextGaussian() differs from its derivation from nextDouble() and StrictMath for seed " + seed);
                System.err.println("FATAL: nextGaussian cannot be reproduced on this JVM");
                System.exit(2);
            }
        }
        System.err.println("DumpGoldenRandom: nextGaussian == nextDouble()+StrictMath(fdlibm) on " + n + " seeds (2 values per seed)");
    }
}
