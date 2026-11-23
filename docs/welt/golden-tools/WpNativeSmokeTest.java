package org.pepsoft.worldpainter.nativeapi;

/**
 * A standalone end to end test of the Java to Rust JNI bridge.
 *
 * <p><strong>Self contained</strong>: this file depends neither on the Maven build
 * nor on {@code WpNative.java}; it declares ITS OWN copy of the native methods.
 * The JVM derives the JNI symbol from the package, class and method name of the
 * declaring class, so the class below is called exactly
 * {@code org.pepsoft.worldpainter.nativeapi.WpNative}, which makes
 * {@code WpNative.nativeVersion()} resolve to
 * {@code Java_org_pepsoft_worldpainter_nativeapi_WpNative_nativeVersion}, the symbol
 * exported by {@code welt-native/welt-core/src/jni.rs}. {@code System.load} loads
 * {@code welt_core.dll} from an absolute path.</p>
 *
 * <p><strong>Compile</strong> (JDK 17 or later, targeting 17):</p>
 * <pre>  javac --release 17 -encoding UTF-8 -d <out> WpNativeSmokeTest.java</pre>
 * <p><strong>Run</strong> (with only the output directory on the classpath):</p>
 * <pre>  java -Dwelt.native.path=<path-to-welt_core.dll> -cp <out> org.pepsoft.worldpainter.nativeapi.WpNativeSmokeTest</pre>
 * <p>Expected output: {@code nativeVersion() = 1} followed by {@code SMOKE TEST OK}.
 * Exits with status 0 if everything checks out, 1 otherwise.</p>
 */
public class WpNativeSmokeTest {

    public static void main(String[] args) {
        int failures = 0;

        final int version = WpNative.nativeVersion();
        System.out.println("nativeVersion()                        = " + version + "   (expected: 1)");
        if (version != 1) {
            failures++;
        }

        final int tilePixels = 128 * 128;
        int result = WpNative.nativeTileViewCheck(tilePixels, tilePixels, tilePixels);
        System.out.println("nativeTileViewCheck(16384,16384,16384) = " + result + "   (expected: 0 = WELT_ERROR_OK)");
        if (result != 0) {
            failures++;
        }

        result = WpNative.nativeTileViewCheck(0, 0, 0);
        System.out.println("nativeTileViewCheck(0,0,0)             = " + result + "   (expected: 0, data absent)");
        if (result != 0) {
            failures++;
        }

        result = WpNative.nativeTileViewCheck(2 * tilePixels, tilePixels, 0);
        System.out.println("nativeTileViewCheck(32768,16384,0)     = " + result + "   (expected: 0, area buffer)");
        if (result != 0) {
            failures++;
        }

        result = WpNative.nativeTileViewCheck(tilePixels, tilePixels + 1, 0);
        System.out.println("nativeTileViewCheck(16384,16385,0)     = " + result + "   (expected: 2 = WELT_ERROR_ILLEGAL_ARGUMENT)");
        if (result != 2) {
            failures++;
        }

        result = WpNative.nativeTileViewCheck(-tilePixels, 0, 0);
        System.out.println("nativeTileViewCheck(-16384,0,0)        = " + result + "   (expected: 2, negative length)");
        if (result != 2) {
            failures++;
        }

        if (failures == 0) {
            System.out.println("SMOKE TEST OK: the Java to Rust bridge works (WpNativeSmokeTest)");
        } else {
            System.out.println("SMOKE TEST FAILED: " + failures + " check(s) failed");
            System.exit(1);
        }
    }
}

/**
 * A copy of the native declarations of the bridge, private to this file. The fully
 * qualified name of this class determines the JNI symbols that are resolved,
 * {@code Java_org_pepsoft_worldpainter_nativeapi_WpNative_nativeVersion} and
 * {@code ..._nativeTileViewCheck}, exactly the exports of
 * {@code welt-native/welt-core/src/jni.rs}.
 */
class WpNative {
    public static native int nativeVersion();

    public static native int nativeTileViewCheck(int heightsLen, int terrainLen, int waterLen);

    static {
        final String nativePath = System.getProperty("welt.native.path");
        if ((nativePath == null) || nativePath.isBlank()) {
            System.loadLibrary("welt_core");
        } else {
            System.load(java.nio.file.Path.of(nativePath).toAbsolutePath().toString());
        }
    }
}
