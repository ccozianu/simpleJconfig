package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a reference-typed property on a {@link SimpleRecord} interface as explicitly nullable.
 *
 * <p>By default, every property on a {@link SimpleRecord} must be assigned (by the caller, a default
 * value, or a {@link PostBuild} hook) and non-null before the record is constructed; otherwise the
 * builder throws {@link ReflectiveConfigurator.MissingPropertyException}.
 *
 * <p>Properties annotated with {@code @Nullable} (this annotation, or any other annotation named
 * {@code Nullable} such as JSpecify, JSR-305, Jakarta, or JetBrains) may be left unassigned
 * (defaulting to {@code null}) or explicitly set to {@code null}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE_USE})
public @interface Nullable {
}
