package me.mywiki.configurator;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Unified entry point for obtaining configuration builders (JDK 8+ compatible).
 *
 * <p>For interfaces processed by {@code simpleJconfig-processor} ({@link SimpleConfig}), this resolves
 * and caches the generated zero-reflection {@code __newBuilder()} factory handle inside the owning
 * {@code Sjc<TopLevel>} shadow namespace via {@link ClassValue}. For unannotated legacy interfaces
 * (or when compiled without the annotation processor), it transparently falls back to
 * {@link ReflectiveConfigurator}.
 */
public final class Configurator {

    private static final String SHADOW_PREFIX = "Sjc";
    private static final MethodHandle FALLBACK_MARKER = MethodHandles.constant(Object.class, null);

    private static final ClassValue<MethodHandle> GENERATED_BUILDERS = new ClassValue<MethodHandle>() {
        @Override
        protected MethodHandle computeValue(Class<?> readerClass) {
            SimpleConfig ann = readerClass.getAnnotation(SimpleConfig.class);
            if (ann == null) {
                return FALLBACK_MARKER;
            }
            String implClassName = generatedImplBinaryName(readerClass, ann);
            final Class<?> implClass;
            try {
                implClass = Class.forName(implClassName, true, readerClass.getClassLoader());
            } catch (ClassNotFoundException ignored) {
                return FALLBACK_MARKER;
            }
            try {
                Method factoryMethod = implClass.getDeclaredMethod("__newBuilder");
                if (isClassChainPublic(implClass)
                        && isClassChainPublic(factoryMethod.getReturnType())
                        && Modifier.isPublic(factoryMethod.getModifiers())) {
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

    /**
     * Computes the deterministic JVM binary name of the processor-generated implementation class
     * inside its {@code Sjc<TopLevel>} shadow namespace:
     * <ul>
     *   <li>Top-level {@code pkg.ISolvingContextRO} -&gt; {@code pkg.SjcISolvingContextRO$SolvingContext}</li>
     *   <li>Top-level {@code pkg.ServerConfig} -&gt; {@code pkg.SjcServerConfig$ServerConfigImpl}</li>
     *   <li>Nested {@code pkg.Outer$ISolvingContextRO} -&gt; {@code pkg.SjcOuter$SolvingContext}</li>
     *   <li>Deeply nested {@code pkg.Outer$Inner$ISolvedRO} -&gt; {@code pkg.SjcOuter$SjcInner$Solved}</li>
     * </ul>
     */
    static String generatedImplBinaryName(Class<?> readerClass, SimpleConfig ann) {
        List<Class<?>> enclosingChain = new ArrayList<Class<?>>(2);
        Class<?> cur = readerClass.getEnclosingClass();
        while (cur != null) {
            enclosingChain.add(cur);
            cur = cur.getEnclosingClass();
        }
        Collections.reverse(enclosingChain);

        Class<?> topClass = enclosingChain.isEmpty() ? readerClass : enclosingChain.get(0);
        String topName = topClass.getName();
        int lastDot = topName.lastIndexOf('.');
        String pkgName = lastDot < 0 ? "" : topName.substring(0, lastDot);

        StringBuilder container = new StringBuilder();
        if (enclosingChain.isEmpty()) {
            container.append(SHADOW_PREFIX).append(readerClass.getSimpleName());
        } else {
            for (int i = 0; i < enclosingChain.size(); i++) {
                if (i > 0) {
                    container.append('$');
                }
                container.append(SHADOW_PREFIX).append(enclosingChain.get(i).getSimpleName());
            }
        }

        String customName = ann != null ? ann.name() : "";
        final String implSimpleName;
        if (customName != null && !customName.isEmpty()) {
            implSimpleName = customName;
        } else {
            String derived = deriveConventionName(readerClass.getSimpleName());
            implSimpleName = derived != null ? derived : readerClass.getSimpleName() + "Impl";
        }

        return qualify(pkgName, container.append('$').append(implSimpleName).toString());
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

    private static boolean isClassChainPublic(Class<?> cls) {
        Class<?> cur = cls;
        while (cur != null) {
            if (!Modifier.isPublic(cur.getModifiers())) {
                return false;
            }
            cur = cur.getEnclosingClass();
        }
        return true;
    }

    private static String qualify(String pkgName, String simpleName) {
        return pkgName.isEmpty() ? simpleName : pkgName + "." + simpleName;
    }
}
