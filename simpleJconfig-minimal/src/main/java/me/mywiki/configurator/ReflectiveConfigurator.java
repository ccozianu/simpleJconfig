package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * <p>
 * A configuration is a map from name to values,
 * as such the contract for configuration is to map
 * what names are associated with each values
 * and provide a convenient mechanism for instantiating full maps.
 * </p>
 *
 * <p>For zero-reflection compile-time generation and validation, annotate your interface
 * with {@link SimpleConfig} and use {@code simpleJconfig-processor}.
 */
public class ReflectiveConfigurator {

    /**
     * DefaultsToString can be attached to any string read-property
     * specifying that in case the property is not explicitly set by the builder
     * it will be defaulted to the annotation value.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD})
    public static @interface DefaultsToString {
        String val();
    }

    /**
     * Declare default value for int property that it annotates.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD})
    public static @interface DefaultsToInteger {
        int val();
    }

    /**
     * Declare default value for boolean property that it annotates.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD})
    public static @interface DefaultsToBoolean {
        boolean val();
    }

    /**
     * When the configuration value is an object whose default can be constructed via a no-arg constructor,
     * provides the default value in case the property is not set in the builder.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD})
    public static @interface DefaultsToClass {
        Class<?> val();
    }

    /**
     * Apply a function to the supplied value.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD})
    public static @interface TransformBy {
        Class<? extends Function<?, ?>> _fun() default IdFun.class;
    }

    public static <Reader, Builder> Builder configBuilderFor(
            Class<Reader> readerClass,
            Class<Builder> builderClass) {
        try {
            return new ReflectiveBuilderImpl<Reader, Builder>(readerClass, builderClass).makeBuilder();
        } catch (Exception ex) {
            if (ex instanceof RuntimeException) {
                throw (RuntimeException) ex;
            } else {
                throw new RuntimeException(ex);
            }
        }
    }

    public static class MissingPropertyException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public MissingPropertyException(String message) {
            super(message);
        }

        public MissingPropertyException(Throwable cause) {
            super(cause);
        }
    }

    private static void check(boolean condition, String message, Object... args) {
        if (!condition) {
            throw new IllegalArgumentException(args.length == 0 ? message : String.format(message, args));
        }
    }

    private static boolean isObjectContractMethod(Method m) {
        String name = m.getName();
        int params = m.getParameterCount();
        if (name.equals("toString") && params == 0) {
            return true;
        }
        if (name.equals("hashCode") && params == 0) {
            return true;
        }
        if (name.equals("equals") && params == 1) {
            return m.getParameterTypes()[0].equals(Object.class);
        }
        return false;
    }

    private static class ReflectiveBuilderImpl<Reader, Builder> {

        final Class<Builder> builderClass;
        final Class<Reader> readerClass;

        final Set<String> propNames;
        final Map<String, Function<Object, Object>> transformers;
        final Map<String, Supplier<Object>> defaults;

        ReflectiveBuilderImpl(Class<Reader> readerClass_, Class<Builder> builderClass_) throws Exception {
            this.builderClass = builderClass_;
            this.readerClass = readerClass_;
            Metadata metadataCheck = checkAgainstSpec(readerClass, builderClass);

            this.propNames = metadataCheck.propNames;
            this.transformers = metadataCheck.transformers;
            this.defaults = metadataCheck.defaults;
        }

        private static class Metadata {
            final Set<String> propNames;
            final Map<String, Function<Object, Object>> transformers;
            final Map<String, Supplier<Object>> defaults;

            Metadata(Set<String> propNames_,
                     Map<String, Function<Object, Object>> transformers_,
                     Map<String, Supplier<Object>> defaults_) {
                this.propNames = propNames_;
                this.transformers = transformers_;
                this.defaults = defaults_;
            }
        }

        @SuppressWarnings("unchecked")
        private static Metadata checkAgainstSpec(Class<?> readerClass_, Class<?> builderClass_) throws Exception {
            check(readerClass_.isInterface(), "reader should be an interface");
            check(builderClass_.isInterface(), "builder should be an interface");

            Set<String> builderPropNames = new HashSet<>();
            Map<String, Class<?>> builderPropTypes = new HashMap<>();

            for (Method m : builderClass_.getMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.isBridge() || m.isSynthetic() || isObjectContractMethod(m)) {
                    continue;
                }
                String mName = m.getName();
                if (mName.equals("done")) {
                    check(0 == m.getParameterCount(), "done is a method with 0 parameters");
                    check(m.getReturnType().equals(readerClass_), "done returns the reader object");
                    continue;
                }
                check(1 == m.getParameterCount(), "setter method: " + mName);
                check(builderClass_.equals(m.getReturnType()), "returning a builder for " + mName);
                builderPropNames.add(mName);
                builderPropTypes.put(mName, m.getParameterTypes()[0]);
            }

            Set<String> readerPropNames = new HashSet<>();
            Map<String, Function<Object, Object>> transformers = new HashMap<>();
            Map<String, Supplier<Object>> defaults = new HashMap<>();

            for (Method m : readerClass_.getMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.isBridge() || m.isSynthetic() || isObjectContractMethod(m)) {
                    continue;
                }
                if (m.isAnnotationPresent(Derived.class)) {
                    continue;
                }
                String mName = m.getName();
                if (mName.equals("cloneBuilder")) {
                    check(0 == m.getParameterCount(), "cloneBuilder is a method with 0 parameters");
                    check(m.getReturnType().equals(builderClass_), "cloneBuilder returns the builder");
                    continue;
                }
                check(0 == m.getParameterCount(), "getter method has 0 params " + mName);
                readerPropNames.add(mName);
                TransformBy transform = m.getDeclaredAnnotation(TransformBy.class);
                if (transform != null) {
                    Constructor<?> ctor = transform._fun().getDeclaredConstructor();
                    ctor.setAccessible(true);
                    transformers.put(mName, (Function<Object, Object>) ctor.newInstance());
                }
                Class<?> getterType = m.getReturnType();
                Class<?> setterType = builderPropTypes.get(mName);
                if (setterType != null) {
                    check(getterType.equals(setterType),
                            "Property '%s': builder setter type (%s) must match reader getter type (%s)",
                            mName, setterType.getName(), getterType.getName());
                }
                DefaultsToString defStr = m.getDeclaredAnnotation(DefaultsToString.class);
                DefaultsToInteger defInt = m.getDeclaredAnnotation(DefaultsToInteger.class);
                DefaultsToBoolean defBool = m.getDeclaredAnnotation(DefaultsToBoolean.class);
                DefaultsToClass defCls = m.getDeclaredAnnotation(DefaultsToClass.class);
                int defCount = (defStr != null ? 1 : 0)
                        + (defInt != null ? 1 : 0)
                        + (defBool != null ? 1 : 0)
                        + (defCls != null ? 1 : 0);
                check(defCount <= 1, "Property '%s': at most one @DefaultsTo* annotation allowed", mName);
                if (defStr != null) {
                    check(getterType.equals(String.class),
                            "Property '%s': @DefaultsToString requires String getter, got %s",
                            mName, getterType.getName());
                    String val = defStr.val();
                    defaults.put(mName, () -> val);
                } else if (defInt != null) {
                    check(getterType.equals(int.class) || getterType.equals(Integer.class),
                            "Property '%s': @DefaultsToInteger requires int/Integer getter, got %s",
                            mName, getterType.getName());
                    int val = defInt.val();
                    defaults.put(mName, () -> val);
                } else if (defBool != null) {
                    check(getterType.equals(boolean.class) || getterType.equals(Boolean.class),
                            "Property '%s': @DefaultsToBoolean requires boolean/Boolean getter, got %s",
                            mName, getterType.getName());
                    boolean val = defBool.val();
                    defaults.put(mName, () -> val);
                } else if (defCls != null) {
                    Class<?> defValueClass = defCls.val();
                    check(getterType.isAssignableFrom(defValueClass),
                            "Property '%s': @DefaultsToClass value (%s) not assignable to getter type (%s)",
                            mName, defValueClass.getName(), getterType.getName());
                    Constructor<?> ctor = defValueClass.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    // Validate eagerly and supply a fresh instance on each done().
                    ctor.newInstance();
                    defaults.put(mName, () -> {
                        try {
                            return ctor.newInstance();
                        } catch (ReflectiveOperationException e) {
                            throw new RuntimeException("Failed to instantiate default " + defValueClass.getName(), e);
                        }
                    });
                }
            }

            check(readerPropNames.equals(builderPropNames), "Reader properties match builder properties");
            return new Metadata(readerPropNames, transformers, defaults);
        }

        private ClassLoader classLoaderFor(Class<?> iface) {
            ClassLoader cl = iface.getClassLoader();
            return cl != null ? cl : ReflectiveConfigurator.class.getClassLoader();
        }

        @SuppressWarnings("unchecked")
        public Builder makeBuilder() {
            return (Builder) Proxy.newProxyInstance(
                    classLoaderFor(builderClass),
                    new Class<?>[] {builderClass},
                    new ConfigBuilderHandler());
        }

        @SuppressWarnings("unchecked")
        public Builder makeBuilder(Map<String, Object> initialValues) {
            return (Builder) Proxy.newProxyInstance(
                    classLoaderFor(builderClass),
                    new Class<?>[] {builderClass},
                    new ConfigBuilderHandler(initialValues));
        }

        @SuppressWarnings("unchecked")
        public Reader buildTheReader(Map<String, Object> valueMap) {
            Map<String, Object> resolved = new HashMap<>(valueMap);
            for (Map.Entry<String, Supplier<Object>> e : defaults.entrySet()) {
                if (!resolved.containsKey(e.getKey())) {
                    resolved.put(e.getKey(), e.getValue().get());
                }
            }
            Set<String> suppliedKeys = resolved.keySet();
            Set<String> toBeResolved = new HashSet<>(propNames);
            toBeResolved.removeAll(suppliedKeys);

            if (toBeResolved.isEmpty()) {
                return (Reader) Proxy.newProxyInstance(
                        classLoaderFor(readerClass),
                        new Class<?>[] {readerClass},
                        new ConfigReaderHandler(readerClass, resolved));
            } else {
                throw new MissingPropertyException("Configuration missing the following properties: " + toBeResolved);
            }
        }

        private class ConfigBuilderHandler implements InvocationHandler {
            final Map<String, Object> valueMap;

            public ConfigBuilderHandler() {
                this.valueMap = new HashMap<>();
            }

            public ConfigBuilderHandler(Map<String, Object> initialValues) {
                this.valueMap = new HashMap<>(initialValues);
            }

            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String mName = method.getName();
                int paramCount = method.getParameterCount();
                if (mName.equals("toString") && paramCount == 0) {
                    return builderClass.getSimpleName() + valueMap;
                }
                if (mName.equals("hashCode") && paramCount == 0) {
                    return System.identityHashCode(proxy);
                }
                if (mName.equals("equals") && paramCount == 1 && method.getParameterTypes()[0].equals(Object.class)) {
                    return proxy == args[0];
                }
                if (mName.equals("done") && paramCount == 0) {
                    return buildTheReader(this.valueMap);
                }
                if (args == null || args.length != 1) {
                    throw new IllegalStateException("Expecting property setter, of type XXXBuilder propertyName(PropertyType val_)");
                }
                Object val = args[0];
                if (transformers.containsKey(mName)) {
                    val = transformers.get(mName).apply(val);
                }
                valueMap.put(mName, val);
                return proxy;
            }
        }

        private class ConfigReaderHandler implements InvocationHandler {
            final Class<?> targetReaderClass;
            final Map<String, Object> myValueMap;

            public ConfigReaderHandler(Class<?> targetReaderClass, Map<String, Object> valueMap) {
                this.targetReaderClass = targetReaderClass;
                this.myValueMap = new HashMap<>(valueMap);
            }

            @Override
            public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
                String mName = m.getName();
                int paramCount = m.getParameterCount();

                if (mName.equals("cloneBuilder") && paramCount == 0) {
                    return makeBuilder(this.myValueMap);
                }
                if (mName.equals("toString") && paramCount == 0) {
                    return myValueMap.toString();
                }
                if (mName.equals("equals") && paramCount == 1 && m.getParameterTypes()[0].equals(Object.class)) {
                    Object other = args[0];
                    if (other == null) {
                        return false;
                    }
                    if (other == proxy) {
                        return true;
                    }
                    if (!Proxy.isProxyClass(other.getClass())) {
                        return false;
                    }
                    InvocationHandler handler = Proxy.getInvocationHandler(other);
                    if (!(handler instanceof ReflectiveBuilderImpl.ConfigReaderHandler)) {
                        return false;
                    }
                    ReflectiveBuilderImpl<?, ?>.ConfigReaderHandler otherReader =
                            (ReflectiveBuilderImpl<?, ?>.ConfigReaderHandler) handler;
                    return this.targetReaderClass.equals(otherReader.targetReaderClass)
                            && this.myValueMap.equals(otherReader.myValueMap);
                }
                if (mName.equals("hashCode") && paramCount == 0) {
                    return myValueMap.hashCode();
                }

                if (myValueMap.containsKey(mName)) {
                    return myValueMap.get(mName);
                } else {
                    throw new IllegalStateException("Value not supplied for property: " + mName);
                }
            }
        }
    }

    private static class IdFun implements Function<Object, Object> {
        @Override
        public Object apply(Object x) {
            return x;
        }
    }
}
