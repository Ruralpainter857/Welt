import org.pepsoft.util.FastPerlin;
import org.pepsoft.util.PerlinNoise;
import org.pepsoft.util.RandomField;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * A standalone verifier of the Welt golden files. See the protocol in
 * {@code welt-native/golden/README.md}.
 *
 * <p>Reads one or more golden files, repeats the same sequence of calls on the real Java
 * classes, and compares the <b>raw bits</b>, with NO tolerance. Reference classes:</p>
 * <ul>
 *   <li>{@code org.pepsoft.util.PerlinNoise}, {@code FastPerlin} and {@code RandomField},
 *       loaded from {@code docs/welt/reference/Utils-2.2.0.jar} (which contains
 *       {@code noiselevels.txt}, needed by the static initialiser of PerlinNoise);</li>
 *   <li>the JDK's {@code java.util.Random} (48-bit generator).</li>
 * </ul>
 *
 * <p>Note: {@code UnsafeRandom} is package private in Utils 2.2.0, so this verifier cannot
 * call it. It is covered indirectly by the {@code fastperlin*} kinds, since UnsafeRandom
 * initialises the permutation of FastPerlin. A dedicated golden file would need a tool
 * declared in {@code package org.pepsoft.util;}</p>
 *
 * <p>The format is lenient: empty lines and lines starting with '{@code #}' are ignored;
 * columns are separated by any white space; hexadecimal may be in any case, with or
 * without a {@code 0x} prefix and with any padding; UTF-8 with LF or CRLF line endings.
 * One sample per line: {@code kind seed coords... value}, where {@code value} is the raw
 * bits in hexadecimal ({@code Float.floatToRawIntBits}: 8 digits,
 * {@code Double.doubleToRawDoubleBits}: 16 digits, int: 8 digits, long: 16 digits,
 * boolean: 0/1), or {@code EX:<SimpleName>} if the call must throw.</p>
 *
 * <p>Usage:</p>
 * <pre>
 *   java VerifyGolden <golden.txt> [<golden2.txt> ...]   exit 0 = everything matches
 *                                                        exit 1 = differences (listed)
 *                                                        exit 2 = usage or I/O error
 *   java VerifyGolden --emit-example [<out.txt>]          writes the reference example
 * </pre>
 *
 * <p>Compile and run on its own, without Maven:</p>
 * <pre>
 *   javac --release 17 -cp docs/welt/reference/Utils-2.2.0.jar -d <build> docs/welt/golden-tools/VerifyGolden.java
 *   java -cp "<build>;docs/welt/reference/Utils-2.2.0.jar" VerifyGolden <golden.txt>
 * </pre>
 * <p>({@code ;} is the Windows classpath separator. Output from javac or java on stderr
 * under PowerShell is not an error in itself; check {@code $LASTEXITCODE}. Compile to a
 * directory outside the repository.)</p>
 */
public final class VerifyGolden {

    /** The number of samples that matched. */
    private int checked;
    /** The number of differences (different bits, unexpected exception, missing exception, invalid format). */
    private int divergences;
    /** The number of matching samples per kind. */
    private final Map<String, Integer> perKind = new TreeMap<>();
    /** The number of differences per kind. */
    private final Map<String, Integer> kindFailures = new TreeMap<>();

    /** Noise instances per seed (the calls are independent). */
    private final Map<Long, PerlinNoise> perlinBySeed = new HashMap<>();
    private final Map<Long, FastPerlin> fastPerlinBySeed = new HashMap<>();
    private final Map<String, RandomField> randomFields = new HashMap<>();

    /** The current random run (contiguous samples of the same kind and seed, index 0, 1, 2, ...). */
    private Random randomRun;
    private String runKind = "";
    private long runSeed;
    private long runLastIndex = -1L;

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            usage();
            System.exit(2);
        }
        if ("--emit-example".equals(args[0])) {
            Path out = (args.length > 1)
                    ? Path.of(args[1])
                    : Path.of("docs", "welt", "golden-tools", "example-golden.txt");
            emitExample(out);
            System.out.println("Reference example written to " + out.toAbsolutePath());
            return;
        }
        int exit = 0;
        final java.util.List<Path> files = new java.util.ArrayList<>();
        for (String arg : args) {
            files.add(Path.of(arg));
        }
        if (files.isEmpty()) {
            usage();
            System.exit(2);
        }
        for (Path file : files) {
            exit = Math.max(exit, new VerifyGolden().verifyFile(file));
        }
        System.exit(exit);
    }

    private static void usage() {
        System.err.println("Usage: java VerifyGolden <golden.txt> [<golden2.txt> ...]");
        System.err.println("       java VerifyGolden --emit-example [<out.txt>]");
        System.err.println("java.util.Random sequences, nextGaussian() included, can be verified with or without the JIT.");
        System.err.println("Protocol: welt-native/golden/README.md (bit exact, no tolerance).");
    }

    // ================================================================================
    // Verifying a file
    // ================================================================================

    private int verifyFile(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            System.err.println("ERROR: file not found: " + path.toAbsolutePath());
            return 2;
        }
        final java.util.List<String> lines;
        try {
            lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("ERROR: could not read " + path + ": " + e);
            return 2;
        }
        System.out.println("Verifying " + path.getFileName() + " with Java");
        for (int i = 0; i < lines.size(); i++) {
            final long lineNo = i + 1L;
            final String raw = lines.get(i).trim();
            if (raw.isEmpty() || raw.startsWith("#")) {
                continue; // Headers and comments
            }
            final String[] tok = raw.split("\\s+");
            try {
                checkLine(lineNo, tok);
            } catch (RuntimeException e) {
                diverge(lineNo, String.join(" ", tok), e.getMessage());
            }
        }
        System.out.println();
        System.out.printf(Locale.ROOT, "== %s: %d samples verified, %d difference(s) ==%n",
                path.getFileName(), checked, divergences);
        for (Map.Entry<String, Integer> e : perKind.entrySet()) {
            System.out.printf(Locale.ROOT, "  %-24s %6d OK   %3d KO%n",
                    e.getKey(), e.getValue(), kindFailures.getOrDefault(e.getKey(), 0));
        }
        System.out.println(divergences == 0
                ? "RESULT: OK (bit exact)"
                : "RESULT: FAILED, " + divergences + " difference(s)");
        return divergences == 0 ? 0 : 1;
    }

    // ================================================================================
    // Replaying a line (the kinds are listed in the protocol)
    // ================================================================================

    private void checkLine(long lineNo, String[] tok) {
        final String kind = tok[0].toLowerCase(Locale.ROOT);
        final long seed = Long.parseLong(tok[1]); // A NumberFormatException counts as a difference
        // Legacy names written by the first random number tools, still accepted so that
        // the golden files in the repository remain valid
        if (kind.startsWith("nextint-bound-")) {
            need(tok, 4, kind);
            final long idx = Long.parseLong(tok[2]);
            final int bound = Integer.parseInt(kind.substring("nextint-bound-".length()));
            checkInt(lineNo, kind, ctx(tok, "i=" + idx + " bound=" + bound), tok[3],
                    () -> rngFor(kind, seed, idx).nextInt(bound));
            return;
        }
        if (kind.equals("wppattern")) {
            need(tok, 4, kind);
            checkInt(lineNo, kind, ctx(tok, "index=" + tok[2]), tok[3],
                    () -> new Random(seed).nextInt(256));
            return;
        }
        switch (kind) {
            case "perlin1d" -> {
                need(tok, 4, kind);
                final double x = Double.parseDouble(tok[2]);
                checkFloat(lineNo, kind, ctx(tok, "x=" + x), tok[3], () -> perlin(seed).getPerlinNoise(x));
            }
            case "perlin2d" -> {
                need(tok, 5, kind);
                final double x = Double.parseDouble(tok[2]);
                final double y = Double.parseDouble(tok[3]);
                checkFloat(lineNo, kind, ctx(tok, "x=" + x + " y=" + y), tok[4],
                        () -> perlin(seed).getPerlinNoise(x, y));
            }
            case "perlin3d" -> {
                need(tok, 6, kind);
                final double x = Double.parseDouble(tok[2]);
                final double y = Double.parseDouble(tok[3]);
                final double z = Double.parseDouble(tok[4]);
                checkFloat(lineNo, kind, ctx(tok, "x=" + x + " y=" + y + " z=" + z), tok[5],
                        () -> perlin(seed).getPerlinNoise(x, y, z));
            }
            case "promillage" -> {
                need(tok, 4, kind);
                if (seed != 0L) {
                    throw new IllegalArgumentException(
                            "promillage: the seed column must be 0 (static method)");
                }
                final float p = Float.parseFloat(tok[2]);
                checkFloat(lineNo, kind, ctx(tok, "p=" + p), tok[3],
                        () -> PerlinNoise.getLevelForPromillage(p));
            }
            case "fastperlin1d" -> {
                need(tok, 4, kind);
                final double x = Double.parseDouble(tok[2]);
                checkFloat(lineNo, kind, ctx(tok, "x=" + x), tok[3],
                        () -> fastPerlin(seed).sampleResult(x));
            }
            case "fastperlin2d" -> {
                need(tok, 5, kind);
                final double x = Double.parseDouble(tok[2]);
                final double y = Double.parseDouble(tok[3]);
                checkFloat(lineNo, kind, ctx(tok, "x=" + x + " y=" + y), tok[4],
                        () -> fastPerlin(seed).sampleResult(x, y));
            }
            case "fastperlin3d" -> {
                need(tok, 6, kind);
                final double x = Double.parseDouble(tok[2]);
                final double y = Double.parseDouble(tok[3]);
                final double z = Double.parseDouble(tok[4]);
                checkFloat(lineNo, kind, ctx(tok, "x=" + x + " y=" + y + " z=" + z), tok[5],
                        () -> fastPerlin(seed).sampleResult(x, y, z));
            }
            case "randomfield2d", "randomfield3d" -> {
                final boolean is3d = kind.endsWith("3d");
                need(tok, is3d ? 8 : 7, kind); // kind, seed, bits, scale, x, y[, z], value
                final int bits = Integer.parseInt(tok[2]);
                final double scale = Double.parseDouble(tok[3]);
                final int x = Integer.parseInt(tok[4]);
                final int y = Integer.parseInt(tok[5]);
                final int z = is3d ? Integer.parseInt(tok[6]) : 0;
                final String valueTok = tok[tok.length - 1];
                final String desc = ctx(tok, "bits=" + bits + " scale=" + scale + " x=" + x + " y=" + y
                        + (is3d ? " z=" + z : ""));
                checkInt(lineNo, kind, desc, valueTok,
                        () -> is3d ? randomField(bits, scale, seed).getValue(x, y, z)
                                   : randomField(bits, scale, seed).getValue(x, y));
            }
            case "rand_next_int", "nextint" -> {
                need(tok, 4, kind);
                final long idx = Long.parseLong(tok[2]);
                checkInt(lineNo, kind, ctx(tok, "i=" + idx), tok[3],
                        () -> rngFor(kind, seed, idx).nextInt());
            }
            case "rand_next_int_bound" -> {
                need(tok, 5, kind);
                final long idx = Long.parseLong(tok[2]);
                final int bound = Integer.parseInt(tok[3]);
                checkInt(lineNo, kind, ctx(tok, "i=" + idx + " bound=" + bound), tok[4],
                        () -> rngFor(kind, seed, idx).nextInt(bound));
            }
            case "rand_next_double", "nextdouble" -> {
                need(tok, 4, kind);
                final long idx = Long.parseLong(tok[2]);
                checkDouble(lineNo, kind, ctx(tok, "i=" + idx), tok[3],
                        () -> rngFor(kind, seed, idx).nextDouble());
            }
            case "rand_next_gaussian", "nextgaussian" -> {
                need(tok, 4, kind);
                final long idx = Long.parseLong(tok[2]);
                checkDouble(lineNo, kind, ctx(tok, "i=" + idx), tok[3],
                        () -> rngFor(kind, seed, idx).nextGaussian());
            }
            case "rand_next_long", "nextlong" -> {
                need(tok, 4, kind);
                final long idx = Long.parseLong(tok[2]);
                checkLong(lineNo, kind, ctx(tok, "i=" + idx), tok[3],
                        () -> rngFor(kind, seed, idx).nextLong());
            }
            case "rand_next_boolean", "nextboolean" -> {
                need(tok, 4, kind);
                final long idx = Long.parseLong(tok[2]);
                final String valueTok = tok[3];
                final String desc = ctx(tok, "i=" + idx);
                if (valueTok.startsWith("EX:")) {
                    checkException(lineNo, kind, desc, valueTok.substring(3),
                            () -> rngFor(kind, seed, idx).nextBoolean() ? 1 : 0);
                } else {
                    boolToken(valueTok); // Strictly 0 or 1
                    checkInt(lineNo, kind, desc, valueTok,
                            () -> rngFor(kind, seed, idx).nextBoolean() ? 1 : 0);
                }
            }
            case "rand_next_float", "nextfloat" -> {
                need(tok, 4, kind);
                final long idx = Long.parseLong(tok[2]);
                checkFloat(lineNo, kind, ctx(tok, "i=" + idx), tok[3],
                        () -> rngFor(kind, seed, idx).nextFloat());
            }
            default -> throw new IllegalArgumentException(
                    "unknown kind (known kinds: " + KNOWN_KINDS + "): " + kind);
        }
    }

    private static final String KNOWN_KINDS =
            "perlin1d/2d/3d, promillage, fastperlin1d/2d/3d, randomfield2d/3d, "
            + "rand_next_int, rand_next_int_bound, rand_next_double, rand_next_gaussian, "
            + "rand_next_long, rand_next_boolean, rand_next_float, legacy names nextInt/nextInt-bound-*/wpPattern";

    /** Whether the file contains at least one line of kind {@code rand_next_gaussian}. */
    private static boolean containsNextGaussian(java.util.List<String> lines) {
        for (String raw : lines) {
            final String t = raw.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            if (t.toLowerCase(Locale.ROOT).startsWith("rand_next_gaussian")) {
                return true;
            }
        }
        return false;
    }

    /** Require the exact number of columns of this kind (a format difference otherwise). */
    private static void need(String[] tok, int n, String kind) {
        if (tok.length != n) {
            throw new IllegalArgumentException(String.format(Locale.ROOT,
                    "%s: %d columns expected, %d found: [%s]", kind, n, tok.length,
                    String.join(" ", tok)));
        }
    }

    /** A readable context for difference reports. */
    private static String ctx(String[] tok, String coords) {
        return tok[0] + " seed=" + tok[1] + " " + coords;
    }

    // ================================================================================
    // Bit exact comparisons
    // ================================================================================

    private void checkFloat(long lineNo, String kind, String desc, String valueTok,
            Supplier<Float> call) {
        if (valueTok.startsWith("EX:")) {
            checkException(lineNo, kind, desc, valueTok.substring(3), call);
            return;
        }
        final int expected = hex32(valueTok);
        try {
            final float actual = call.get();
            final int actualBits = Float.floatToRawIntBits(actual);
            if (actualBits == expected) {
                ok(kind);
            } else {
                fail(lineNo, kind, desc, String.format(Locale.ROOT,
                        "expected %08x (%s), got %08x (%s), |delta|=%s",
                        expected, Float.intBitsToFloat(expected),
                        actualBits, actual,
                        Math.abs(actual - Float.intBitsToFloat(expected))));
            }
        } catch (RuntimeException e) {
            fail(lineNo, kind, desc, "unexpected exception: " + e);
        }
    }

    private void checkDouble(long lineNo, String kind, String desc, String valueTok,
            Supplier<Double> call) {
        if (valueTok.startsWith("EX:")) {
            checkException(lineNo, kind, desc, valueTok.substring(3), call);
            return;
        }
        final long expected = hex64(valueTok);
        try {
            final double actual = call.get();
            final long actualBits = Double.doubleToRawLongBits(actual);
            if (actualBits == expected) {
                ok(kind);
            } else {
                fail(lineNo, kind, desc, String.format(Locale.ROOT,
                        "expected %016x (%s), got %016x (%s), |delta|=%s",
                        expected, Double.longBitsToDouble(expected),
                        actualBits, actual,
                        Math.abs(actual - Double.longBitsToDouble(expected))));
            }
        } catch (RuntimeException e) {
            fail(lineNo, kind, desc, "unexpected exception: " + e);
        }
    }

    private void checkInt(long lineNo, String kind, String desc, String valueTok,
            Supplier<Integer> call) {
        if (valueTok.startsWith("EX:")) {
            checkException(lineNo, kind, desc, valueTok.substring(3), call);
            return;
        }
        final int expected = hex32(valueTok);
        try {
            final int actual = call.get();
            if (actual == expected) {
                ok(kind);
            } else {
                fail(lineNo, kind, desc, String.format(Locale.ROOT,
                        "expected %08x (%d), got %08x (%d)", expected, expected, actual, actual));
            }
        } catch (RuntimeException e) {
            fail(lineNo, kind, desc, "unexpected exception: " + e);
        }
    }

    private void checkLong(long lineNo, String kind, String desc, String valueTok,
            Supplier<Long> call) {
        if (valueTok.startsWith("EX:")) {
            checkException(lineNo, kind, desc, valueTok.substring(3), call);
            return;
        }
        final long expected = hex64(valueTok);
        try {
            final long actual = call.get();
            if (actual == expected) {
                ok(kind);
            } else {
                fail(lineNo, kind, desc, String.format(Locale.ROOT,
                        "expected %016x (%d), got %016x (%d)", expected, expected, actual, actual));
            }
        } catch (RuntimeException e) {
            fail(lineNo, kind, desc, "unexpected exception: " + e);
        }
    }

    /** {@code EX:<SimpleName>}: the call MUST throw an exception with that simple name. */
    private void checkException(long lineNo, String kind, String desc, String expectedSimpleName,
            Supplier<?> call) {
        try {
            final Object got = call.get();
            fail(lineNo, kind, desc, "exception " + expectedSimpleName
                    + " expected, got the value " + got);
        } catch (RuntimeException e) {
            if (e.getClass().getSimpleName().equals(expectedSimpleName)) {
                ok(kind);
            } else {
                fail(lineNo, kind, desc, "exception " + expectedSimpleName
                        + " expected, got " + e.getClass().getSimpleName());
            }
        }
    }

    // ================================================================================
    // Reference instances (cached)
    // ================================================================================

    private PerlinNoise perlin(long seed) {
        return perlinBySeed.computeIfAbsent(seed, PerlinNoise::new);
    }

    private FastPerlin fastPerlin(long seed) {
        return fastPerlinBySeed.computeIfAbsent(seed, FastPerlin::new);
    }

    private RandomField randomField(int bits, double scale, long seed) {
        return randomFields.computeIfAbsent(bits + "/" + scale + "/" + seed,
                k -> new RandomField(bits, scale, seed));
    }

    /**
     * How random sequences are replayed: a run is a contiguous series of lines of the
     * same kind and seed with index 0, 1, 2, ... Any change of kind or seed, or a gap in
     * the index, starts a new run, whose index must then start at 0. Runs must therefore
     * be contiguous in the file.
     */
    private Random rngFor(String kind, long seed, long index) {
        final boolean contiguous = kind.equals(runKind) && seed == runSeed && index == runLastIndex + 1L;
        if (randomRun == null || !contiguous) {
            if (index != 0L) {
                throw new IllegalArgumentException(String.format(Locale.ROOT,
                        "random run not contiguous: index=%d (expected 0 for a new run, or %d to continue [%s seed=%d])",
                        index, runLastIndex + 1L, runKind, runSeed));
            }
            randomRun = new Random(seed);
            runKind = kind;
            runSeed = seed;
        }
        runLastIndex = index;
        return randomRun;
    }

    // ================================================================================
    // Parsing tokens
    // ================================================================================

    /** 32-bit hexadecimal to raw bits (accepts 0x, any case, 1 to 8 digits). */
    private static int hex32(String tok) {
        final String h = strip0x(tok);
        if (h.length() < 1 || h.length() > 8) {
            throw new NumberFormatException("invalid 32-bit hexadecimal (1 to 8 digits): " + tok);
        }
        return (int) Long.parseLong(h, 16);
    }

    /** 64-bit hexadecimal to raw bits (accepts 0x, any case, 1 to 16 digits). */
    private static long hex64(String tok) {
        final String h = strip0x(tok);
        if (h.length() < 1 || h.length() > 16) {
            throw new NumberFormatException("invalid 64-bit hexadecimal (1 to 16 digits): " + tok);
        }
        return Long.parseUnsignedLong(h, 16);
    }

    /** A boolean encoded as 0 or 1 (other tokens are invalid). */
    private static int boolToken(String tok) {
        if ("0".equals(tok) || "1".equals(tok)) {
            return Integer.parseInt(tok);
        }
        throw new NumberFormatException("boolean expected, 0 or 1, got " + tok);
    }

    private static String strip0x(String tok) {
        final String t = tok.toLowerCase(Locale.ROOT);
        return t.startsWith("0x") ? t.substring(2) : t;
    }

    // ================================================================================
    // Counting and reporting
    // ================================================================================

    private void ok(String kind) {
        checked++;
        perKind.merge(kind, 1, Integer::sum);
    }

    private void fail(long lineNo, String kind, String desc, String detail) {
        divergences++;
        kindFailures.merge(kind, 1, Integer::sum);
        System.out.printf(Locale.ROOT, "DIFFERENCE on line %d [%s]: %s%n", lineNo, desc, detail);
    }

    private void diverge(long lineNo, String rawLine, String message) {
        divergences++;
        System.out.printf(Locale.ROOT, "DIFFERENCE on line %d [%s]: %s%n", lineNo, rawLine, message);
    }

    // ================================================================================
    // Writing the reference example
    // ================================================================================

    /**
     * Write the reference example: 2D PerlinNoise with seed 0 on a 5×5 grid
     * (x, y ∈ {0, 0.5, 1, 1.5, 2}; half steps, because the noise is zero at integer
     * points, so an integer grid would prove nothing) and java.util.Random with seed 0,
     * 20 × nextInt(). The file MUST pass verification by this same tool.
     */
    private static void emitExample(Path out) throws IOException {
        final StringBuilder sb = new StringBuilder();
        sb.append("# Welt golden file v1: reference example (docs/welt/golden-tools/example-golden.txt)\n");
        sb.append("# Format: kind seed coords... value, where value is the raw bits in hexadecimal\n");
        sb.append("# (Float.floatToRawIntBits / Double.doubleToRawDoubleBits / Integer.toHexString)\n");
        sb.append("# Protocol: welt-native/golden/README.md; NO tolerance\n");
        sb.append("# Contents: PerlinNoise 2D seed 0, 5x5 grid (x,y in {0.0, 0.5, 1.0, 1.5, 2.0})\n");
        sb.append("#           + java.util.Random seed 0, 20 x nextInt()\n");
        sb.append("# Reference classes: org.pepsoft.util.PerlinNoise (Utils-2.2.0.jar), java.util.Random (JDK)\n");
        sb.append("# Check again: java -cp \"<build>;docs/welt/reference/Utils-2.2.0.jar\" VerifyGolden <this-file>\n");
        final PerlinNoise noise = new PerlinNoise(0L);
        for (int j = 0; j < 5; j++) {
            for (int i = 0; i < 5; i++) {
                final double x = i * 0.5;
                final double y = j * 0.5;
                final float v = noise.getPerlinNoise(x, y);
                sb.append(String.format(Locale.ROOT, "perlin2d 0 %s %s %08x%n",
                        Double.toString(x), Double.toString(y),
                        Float.floatToRawIntBits(v)));
            }
        }
        final Random r = new Random(0L);
        for (int i = 0; i < 20; i++) {
            sb.append(String.format(Locale.ROOT, "rand_next_int 0 %d %08x%n", i, r.nextInt()));
        }
        Files.writeString(out, sb.toString(), StandardCharsets.UTF_8);
    }
}
