package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Excludes a property getter on a {@link SimpleConfig} or {@link SimpleRecord} interface
 * from value-based {@code equals()} and {@code hashCode()} generation (preserving Java's
 * {@code equals}/{@code hashCode} contract).
 *
 * <p>On {@link SimpleConfig} (read-only/immutable), this excludes the property from the generated
 * class's {@code equals()} and {@code hashCode()}. On {@link SimpleRecord}, mutable instances
 * always use {@link Object} identity semantics, so this annotation applies to the value-based
 * {@code equals()} and {@code hashCode()} of frozen snapshots returned by {@code freeze()} /
 * {@code doneFrozen()}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExcludeFromEquals {
}
