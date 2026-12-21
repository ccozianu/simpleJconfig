package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code default} method on a {@link SimpleConfig} interface as a derived (computed) method
 * rather than a settable configuration property with a default value.
 *
 * <p>A {@code @Derived} method has no backing field, no builder setter, and is excluded from
 * {@code equals}, {@code hashCode}, {@code toString}, and {@code MissingPropertyException} checks.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Derived {
}
