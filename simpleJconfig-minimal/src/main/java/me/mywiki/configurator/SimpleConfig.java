package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a read-only configuration or immutable value interface for compile-time code generation.
 *
 * <p>When the interface follows the {@code I<Name>} or {@code I<Name>RO} naming convention
 * (for example, {@code ISolvingContext} or {@code ISolvingContextRO}), the processor generates
 * a read-only {@code final class <Name>} (e.g. {@code SolvingContext}) and {@code <Name>Builder}
 * (e.g. {@code SolvingContextBuilder}) so callers can construct instances cleanly via
 * {@code SolvingContext.builder()...done()}, mirroring {@link SimpleRecord} (where
 * {@code @SimpleConfig} produces an immutable read-only object and {@code @SimpleRecord}
 * produces a mutable variable object).
 *
 * <p>Interfaces not starting with {@code I<Upper>} retain legacy naming ({@code <FlatName>Impl}
 * and {@code <FlatName>Builder}) unless overridden via {@link #name()} / {@link #builderName()}.
 *
 * <p>Paired-interface mode ({@code @SimpleConfig(builder = MyBuilder.class)}) is also supported.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SimpleConfig {

    /**
     * Optional custom simple name for the generated immutable implementation class.
     * When blank, {@code I<Name>RO} and {@code I<Name>} interfaces derive {@code <Name>},
     * while other interfaces default to {@code <FlatInterfaceName>Impl}.
     */
    String name() default "";

    /**
     * Optional explicit builder interface for paired-interface mode.
     * Leave unset ({@code Void.class}) for single-interface mode where the processor generates the builder class.
     */
    Class<?> builder() default Void.class;

    /**
     * Optional custom simple name for the generated builder class in single-interface mode.
     * When blank, defaults to {@code <ImplName>Builder} in convention/custom-name mode, or
     * {@code <FlatInterfaceName>Builder} in legacy mode.
     */
    String builderName() default "";
}
