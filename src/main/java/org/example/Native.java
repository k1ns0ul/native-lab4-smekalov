package org.example;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class Native {
    private static final Map<Class<?>, ValueLayout> PRIMITIVE_LAYOUTS = Map.of(
            int.class, ValueLayout.JAVA_INT,
            long.class, ValueLayout.JAVA_LONG,
            float.class, ValueLayout.JAVA_FLOAT,
            double.class, ValueLayout.JAVA_DOUBLE
    );
    private static final Object[] NO_ARGUMENTS = new Object[0];

    private Native() {
    }

    public static <T> T load(String library, Class<T> libraryInterface) {
        if (library == null || library.isBlank()) {
            throw new IllegalArgumentException("Native library name or path must not be blank");
        }
        if (libraryInterface == null || !libraryInterface.isInterface() || libraryInterface.isSealed()
                || libraryInterface.isHidden() || libraryInterface.isAnnotation()) {
            throw new IllegalArgumentException("Expected a proxyable Java interface, got " + libraryInterface);
        }

        List<NativeMethod> nativeMethods = describeMethods(libraryInterface);
        Map<Method, BoundMethod> bindings = bindMethods(library, nativeMethods);
        Object proxy = Proxy.newProxyInstance(libraryInterface.getClassLoader(), new Class<?>[]{libraryInterface},
                (receiver, method, arguments) -> invoke(receiver, method, arguments, library, libraryInterface, bindings));
        return libraryInterface.cast(proxy);
    }

    private static List<NativeMethod> describeMethods(Class<?> libraryInterface) {
        List<NativeMethod> nativeMethods = new ArrayList<>();
        for (Method method : libraryInterface.getMethods()) {
            if (!Modifier.isAbstract(method.getModifiers()) || isObjectMethod(method)) {
                continue;
            }

            NativeName alias = method.getAnnotation(NativeName.class);
            String symbol = alias == null ? method.getName() : alias.value();
            if (symbol.isBlank() || symbol.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("Native symbol name must be non-blank and contain no NUL for " + method);
            }

            Class<?>[] parameterTypes = method.getParameterTypes();
            MemoryLayout[] layouts = new MemoryLayout[parameterTypes.length];
            List<Integer> stringParameters = new ArrayList<>();
            for (int index = 0; index < parameterTypes.length; index++) {
                Class<?> parameterType = parameterTypes[index];
                if (parameterType == String.class) {
                    layouts[index] = ValueLayout.ADDRESS;
                    stringParameters.add(index);
                } else {
                    layouts[index] = primitiveLayout(parameterType, method);
                }
            }

            Class<?> returnType = method.getReturnType();
            FunctionDescriptor descriptor = returnType == void.class
                    ? FunctionDescriptor.ofVoid(layouts)
                    : FunctionDescriptor.of(primitiveLayout(returnType, method), layouts);
            nativeMethods.add(new NativeMethod(method, symbol, descriptor, List.copyOf(stringParameters)));
        }
        return nativeMethods;
    }

    private static ValueLayout primitiveLayout(Class<?> type, Method method) {
        ValueLayout layout = PRIMITIVE_LAYOUTS.get(type);
        if (layout == null) {
            throw new IllegalArgumentException("Unsupported native type " + type.getTypeName() + " in " + method);
        }
        return layout;
    }

    private static boolean isObjectMethod(Method method) {
        return switch (method.getName()) {
            case "equals" -> method.getParameterCount() == 1 && method.getParameterTypes()[0] == Object.class;
            case "hashCode", "toString" -> method.getParameterCount() == 0;
            default -> false;
        };
    }

    private static Map<Method, BoundMethod> bindMethods(String library, List<NativeMethod> nativeMethods) {
        SymbolLookup lookup;
        try {
            lookup = SymbolLookup.libraryLookup(library, Arena.ofAuto());
        } catch (IllegalArgumentException | IllegalCallerException | UnsatisfiedLinkError error) {
            throw new IllegalStateException("Cannot load native library '" + library + "'", error);
        }

        Linker linker = Linker.nativeLinker();
        Map<Method, BoundMethod> bindings = new HashMap<>();
        for (NativeMethod method : nativeMethods) {
            MemorySegment address = lookup.find(method.symbol()).orElseThrow(() -> new IllegalStateException(
                    "Native symbol '" + method.symbol() + "' not found in library '" + library + "' for " + method.method()));
            MethodHandle handle = linker.downcallHandle(address, method.descriptor());
            bindings.put(method.method(), new BoundMethod(handle, method.stringParameters()));
        }
        return Map.copyOf(bindings);
    }

    private static Object invoke(Object proxy, Method method, Object[] arguments, String library,
                                 Class<?> libraryInterface, Map<Method, BoundMethod> bindings) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "equals" -> proxy == arguments[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> libraryInterface.getName() + "[" + library + "]@"
                        + Integer.toHexString(System.identityHashCode(proxy));
                default -> throw new IllegalStateException("Unexpected Object method " + method);
            };
        }
        if (method.isDefault()) {
            return InvocationHandler.invokeDefault(proxy, method, arguments);
        }
        BoundMethod binding = bindings.get(method);
        if (binding == null) {
            throw new IllegalStateException("No native binding for " + method + " in library '" + library + "'");
        }
        return binding.invoke(method, arguments);
    }

    private record NativeMethod(Method method, String symbol, FunctionDescriptor descriptor,
                                List<Integer> stringParameters) {
    }

    private record BoundMethod(MethodHandle handle, List<Integer> stringParameters) {
        Object invoke(Method method, Object[] arguments) throws Throwable {
            if (stringParameters.isEmpty()) {
                return handle.invokeWithArguments(arguments == null ? NO_ARGUMENTS : arguments);
            }

            Object[] nativeArguments = arguments.clone();
            try (Arena strings = Arena.ofConfined()) {
                for (int index : stringParameters) {
                    String value = (String) arguments[index];
                    if (value == null || value.chars().anyMatch(character -> character == 0 || character > 127)) {
                        throw new IllegalArgumentException("Argument " + (index + 1) + " of " + method
                                + " must be a non-null ASCII string without NUL characters");
                    }
                    nativeArguments[index] = strings.allocateFrom(value, StandardCharsets.US_ASCII);
                }
                return handle.invokeWithArguments(nativeArguments);
            }
        }
    }
}
