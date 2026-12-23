package me.mywiki.configurator;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Unified entry point for obtaining configuration builders (JDK 8+ compatible).
 *
 * <p>For interfaces processed by {@code simpleJconfig-processor} ({@link SimpleConfig}), this resolves
 * and caches the generated zero-reflection {@code __newBuilder()} factory handle via {@link ClassValue}.
 * For unannotated legacy interfaces, it transparently falls back to {@link ReflectiveConfigurator}.
 */
public final class Configurator {

    private static final MethodHandle FALLBACK_MARKER = MethodHandles.constant(Object.class, null);

    private static final ClassValue<MethodHandle> GENERATED_BUILDERS = new ClassValue<MethodHandle>() {
        @Override
        protected MethodHandle computeValue(Class<?> readerClass) {
            SimpleConfig ann = readerClass.getAnnotation(SimpleConfig.class);
            if (ann == null) {
                return FALLBACK_MARKER;
            }
            List<String> candidates = candidateImplBinaryNames(readerClass, ann);
            Class<?> implClass = null;
            String implClassName = null;
            for (String candidate : candidates) {
                try {
                    implClass = Class.forName(candidate, true, readerClass.getClassLoader());
                    implClassName = candidate;
                    break;
                } catch (ClassNotFoundException ignored) {
                    // Try next candidate
                }
            }
            if (implClass == null) {
                return FALLBACK_MARKER;
            }
            try {
                Method factoryMethod = implClass.getDeclaredMethod("__newBuilder");
                if (Modifier.isPublic(implClass.getModifiers()) && Modifier.isPublic(factoryMethod.getModifiers())) {
                    return MethodHandles.publicLookup().findStatic(
                            implClass,
                            "__newBuilder",
                            MethodType.methodType(factoryMethod.getReturnType()));
                }
                factoryMethod.setAccessible(true);
                return MethodHandles.lookup().unreflect(factoryMethod);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(
                        "Failed to bind generated builder factory for " + readerClass.getName(), e);
            } catch (RuntimeException e) {
                if (e instanceof SecurityException || "InaccessibleObjectException".equals(e.getClass().getSimpleName())) {
                    throw new IllegalStateException(
                            "Cannot access package-private generated implementation " + implClassName
                                    + "; make " + readerClass.getName()
                                    + " public or open its package to me.mywiki.configurator", e);
                }
                throw e;
            }
        }
    };

    private Configurator() {
    }

    /**
     * Returns a new builder for a paired {@code (Reader, Builder)} interface contract.
     * Uses the compile-time generated builder when present, otherwise falls back to {@link ReflectiveConfigurator}.
     */
    @SuppressWarnings("unchecked")
    public static <Reader, Builder> Builder configBuilderFor(Class<Reader> readerClass, Class<Builder> builderClass) {
        Objects.requireNonNull(readerClass, "readerClass must not be null");
        Objects.requireNonNull(builderClass, "builderClass must not be null");

        MethodHandle factory = GENERATED_BUILDERS.get(readerClass);
        if (factory != FALLBACK_MARKER) {
            try {
                Object builder = factory.invoke();
                if (!builderClass.isInstance(builder)) {
                    throw new IllegalArgumentException(
                            "Generated builder " + builder.getClass().getName()
                                    + " does not implement " + builderClass.getName());
                }
                return (Builder) builder;
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return ReflectiveConfigurator.configBuilderFor(readerClass, builderClass);
    }

    static List<String> candidateImplBinaryNames(Class<?> readerClass, SimpleConfig ann) {
        Package pkg = readerClass.getPackage();
        String pkgName = pkg == null ? "" : pkg.getName();
        List<String> names = new ArrayList<String>(2);
        String customName = ann != null ? ann.name() : "";
        if (customName != null && !customName.isEmpty()) {
            names.add(qualify(pkgName, customName));
            return names;
        }
        String derived = deriveConventionName(readerClass.getSimpleName());
        if (derived != null) {
            names.add(qualify(pkgName, derived));
        }
        names.add(generatedImplBinaryName(readerClass));
        return names;
    }

    static String deriveConventionName(String simpleName) {
        if (simpleName == null || simpleName.length() < 2 || "IRO".equals(simpleName)) {
            return null;
        }
        if (simpleName.charAt(0) != 'I' || !Character.isUpperCase(simpleName.charAt(1))) {
            return null;
        }
        if (simpleName.length() > 3 && simpleName.endsWith("RO")) {
            return simpleName.substring(1, simpleName.length() - 2);
        }
        return simpleName.substring(1);
    }

    /**
     * Computes the legacy flat binary name of the processor-generated implementation class.
     * For top-level {@code pkg.Foo}, returns {@code pkg.FooImpl}.
     * For nested {@code pkg.Outer$Inner}, returns {@code pkg.Outer_InnerImpl}.
     */
    static String generatedImplBinaryName(Class<?> readerClass) {
        Package pkg = readerClass.getPackage();
        String pkgName = pkg == null ? "" : pkg.getName();
        StringBuilder flatName = new StringBuilder();
        appendEnclosingNames(readerClass, flatName);
        flatName.append("Impl");
        return qualify(pkgName, flatName.toString());
    }

    private static String qualify(String pkgName, String simpleName) {
        return pkgName.isEmpty() ? simpleName : pkgName + "." + simpleName;
    }

    private static void appendEnclosingNames(Class<?> cls, StringBuilder sb) {
        Class<?> enclosing = cls.getEnclosingClass();
        if (enclosing != null) {
            appendEnclosingNames(enclosing, sb);
            sb.append('_');
        }
        sb.append(cls.getSimpleName());
    }
}
