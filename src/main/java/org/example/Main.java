package org.example;

public final class Main {
    public interface ExampleLibrary {
        double calculate(int a, double b, float c);

        @NativeName("identity64")
        long identity(long value);

        float half(float value);

        @NativeName("store_value")
        void storeValue(int value);

        @NativeName("read_value")
        int readValue();

        @NativeName("ascii_length")
        long asciiLength(String text);
    }

    public static void main(String[] args) {
        String libraryPath = System.getProperty("example.library");
        if (libraryPath == null) {
            throw new IllegalStateException("Укажите путь к тестовой библиотеке через -Dexample.library или запустите ./gradlew run");
        }

        ExampleLibrary library = Native.load(libraryPath, ExampleLibrary.class);
        System.out.println("calculate(2, 3.5, 4.0f) = " + library.calculate(2, 3.5, 4.0f));
        System.out.println("identity(5000000000L) = " + library.identity(5_000_000_000L));
        System.out.println("half(-2.5f) = " + library.half(-2.5f));
        library.storeValue(42);
        System.out.println("readValue() = " + library.readValue());
        System.out.println("asciiLength(\"Hello\") = " + library.asciiLength("Hello"));
    }
}
