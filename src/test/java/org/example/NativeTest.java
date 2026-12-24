package org.example;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class NativeTest {
    private static final String EXAMPLE_LIBRARY = System.getProperty("example.library");
    private static final String MISSING_SYMBOL = "native_lab4_missing_symbol";
    private static final String MACOS_SYSTEM_LIBRARY = "/usr/lib/libSystem.B.dylib";
    private static final double DELTA = 1e-12;

    @Test
    void mapsPrimitivesAndBindsOverloadedAliases() {
        ExampleLibrary example = Native.load(EXAMPLE_LIBRARY, ExampleLibrary.class);

        assertEquals(16.0, example.calculate(2, 3.5, 4.0f));
        assertEquals(-1.25f, example.half(-2.5f));
        assertEquals(5_000_000_000L, example.value(5_000_000_000L));
        assertEquals(-5_000_000_000L, example.value(-5_000_000_000L));
        example.value(-17);
        assertEquals(-17, example.value());
        example.value(42);
        assertEquals(42, example.value());
    }

    @Test
    void interleavesRepeatedCallsToSystemAndExampleLibraries() {
        String osName = System.getProperty("os.name");
        boolean macos = osName.startsWith("Mac");
        assumeTrue(macos || osName.startsWith("Linux"));

        StandardLibrary standard = Native.load(macos ? MACOS_SYSTEM_LIBRARY : "libc.so.6", StandardLibrary.class);
        MathLibrary math = Native.load(macos ? MACOS_SYSTEM_LIBRARY : "libm.so.6", MathLibrary.class);
        ExampleLibrary example = Native.load(EXAMPLE_LIBRARY, ExampleLibrary.class);
        int processId = Math.toIntExact(ProcessHandle.current().pid());

        for (int value : new int[]{3, 12, 42}) {
            long wideValue = 5_000_000_000L + value;
            assertEquals(value, standard.absolute(-value));
            assertEquals(value, math.sqrt(value * value), DELTA);
            assertEquals(wideValue, example.value(wideValue));
            assertEquals(processId, standard.processId());
        }
        assertEquals(1024.0, math.pow(2, 10), DELTA);
        assertEquals(5.0, math.hypot(3, 4), DELTA);
    }

    @Test
    void passesAsciiStringsAndRejectsUnsupportedStrings() {
        StringLibrary strings = Native.load(EXAMPLE_LIBRARY, StringLibrary.class);

        assertAll(
                () -> assertEquals(5L, strings.length("Hello")),
                () -> assertEquals(0L, strings.length("")),
                () -> assertThrows(IllegalArgumentException.class, () -> strings.length("ab\0cd")),
                () -> assertThrows(IllegalArgumentException.class, () -> strings.length("café")),
                () -> assertThrows(IllegalArgumentException.class, () -> strings.length(null)),
                () -> assertEquals(3L, strings.length("end"))
        );
    }

    @Test
    void reportsMissingLibraryAndSymbolWhenLoading(@TempDir Path temporaryDirectory) {
        Path nonexistentLibrary = temporaryDirectory.resolve(System.mapLibraryName("missing-example"));

        assertThrows(IllegalStateException.class,
                () -> Native.load(nonexistentLibrary.toString(), ExampleLibrary.class));
        IllegalStateException missingSymbol = assertThrows(IllegalStateException.class,
                () -> Native.load(EXAMPLE_LIBRARY, MissingSymbolLibrary.class));
        assertTrue(missingSymbol.getMessage().contains(MISSING_SYMBOL));
    }

    @Test
    void rejectsNonInterfacesInvalidAliasesAndUnsupportedSignatureTypes() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> Native.load(EXAMPLE_LIBRARY, Object.class)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> Native.load(EXAMPLE_LIBRARY, InvalidAliasLibrary.class)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> Native.load(EXAMPLE_LIBRARY, UnsupportedArgumentLibrary.class)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> Native.load(EXAMPLE_LIBRARY, UnsupportedReturnLibrary.class))
        );
    }

    @Test
    void handlesDefaultAndObjectMethodsThroughProxy() {
        ExampleLibrary example = Native.load(EXAMPLE_LIBRARY, ExampleLibrary.class);

        assertEquals(20, example.storeAndRead(20));
        assertTrue(example.equals(example));
        assertFalse(example.equals(null));
        assertEquals(System.identityHashCode(example), example.hashCode());
        assertFalse(example.toString().isBlank());
    }

    public interface HalfLibrary {
        float half(float value);
    }

    public interface ExampleLibrary extends HalfLibrary {
        double calculate(int count, double base, float factor);

        @NativeName("identity64")
        long value(long input);

        @NativeName("store_value")
        void value(int stored);

        @NativeName("read_value")
        int value();

        default int storeAndRead(int number) {
            value(number);
            return value();
        }
    }

    public interface StandardLibrary {
        @NativeName("abs")
        int absolute(int value);

        @NativeName("getpid")
        int processId();
    }

    public interface MathLibrary {
        double sqrt(double value);

        double pow(double base, double exponent);

        double hypot(double first, double second);
    }

    public interface StringLibrary {
        @NativeName("ascii_length")
        long length(String text);
    }

    public interface MissingSymbolLibrary {
        @NativeName(MISSING_SYMBOL)
        int missing();
    }

    public interface InvalidAliasLibrary {
        @NativeName(" ")
        float half(float value);
    }

    public interface UnsupportedArgumentLibrary {
        float half(Float value);
    }

    public interface UnsupportedReturnLibrary {
        @NativeName("ascii_length")
        String length(String text);
    }
}
