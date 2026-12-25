package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Excludes a property getter on a {@link SimpleConfig} or {@link SimpleRecord} interface
 * from the generated {@code toString()} output (useful for noisy fields, secrets, or graph
 * back-edges such as {@code feedsInto()}).
 *
 * <p>The property still keeps its backing field, getter, setter, builder method, and
 * {@code equals}/{@code hashCode} participation (unless also annotated with
 * {@link ExcludeFromEquals}).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExcludeFromToString {
}
