package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a read-only configuration or immutable value interface for compile-time code generation.
 *
 * <p>Two authoring modes are supported:
 * <ul>
 *   <li><b>Single-interface mode</b> ({@code @SimpleConfig}): the annotation processor generates both
 *       a zero-reflection {@code final} implementation ({@code <Name>Impl}) and a fluent builder class
 *       ({@code <Name>Builder}) with {@code create()}, {@code from(existing)}, named setters, and {@code done()}.</li>
 *   <li><b>Paired-interface mode</b> ({@code @SimpleConfig(builder = MyBuilder.class)}): validates the
 *       builder interface against the config interface at compile time and generates a concrete
 *       zero-reflection {@code <Name>Impl} implementing both the config and the user's builder interface.</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SimpleConfig {

    /**
     * Optional explicit builder interface for paired-interface mode.
     * Leave unset ({@code Void.class}) for single-interface mode where the processor generates the builder class.
     */
    Class<?> builder() default Void.class;

    /**
     * Optional custom simple name for the generated builder class in single-interface mode.
     * When blank, defaults to {@code <FlatInterfaceName>Builder}.
     */
    String builderName() default "";
}
