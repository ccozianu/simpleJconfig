package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a read-only configuration or immutable value interface for compile-time code generation.
 *
 * <p>All generated classes for a compilation unit {@code Foo.java} live inside an owned shadow
 * namespace class {@code SjcFoo} in the same package (mirroring any deeper enclosing types as
 * {@code Sjc<Enclosing>} static member classes) so generated types never pollute or collide in
 * the package namespace. Consumers typically bring them into scope via
 * {@code import static <pkg>.SjcFoo.*;}.
 *
 * <p>When the interface follows the {@code I<Name>} or {@code I<Name>RO} naming convention
 * (for example, {@code ISolvingContext} or {@code ISolvingContextRO}), the processor generates
 * a read-only {@code static final class <Name>} (e.g. {@code SolvingContext}) with a nested
 * {@code public static final class Builder} ({@code SolvingContext.Builder}) so callers construct
 * instances via {@code SolvingContext.builder()...done()}.
 *
 * <p>Interfaces not starting with {@code I<Upper>} generate {@code <InterfaceSimpleName>Impl}
 * (with nested {@code Builder}) unless overridden via {@link #name()} / {@link #builderName()}.
 *
 * <p>Because {@code @SimpleConfig} instances are read-only, the generated class implements
 * value-based {@code equals()} and {@code hashCode()} (excluding any property annotated with
 * {@link ExcludeFromEquals}) and a cycle-safe {@code toString()} (backed by {@link ToStringSupport}
 * and excluding any property annotated with {@link ExcludeFromToString}).
 *
 * <p>Paired-interface mode ({@code @SimpleConfig(builder = MyBuilder.class)}) is also supported.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SimpleConfig {

    /**
     * Optional custom simple name for the generated immutable implementation class.
     * When blank, {@code I<Name>RO} and {@code I<Name>} interfaces derive {@code <Name>},
     * while other interfaces default to {@code <InterfaceSimpleName>Impl}.
     */
    String name() default "";

    /**
     * Optional explicit builder interface for paired-interface mode.
     * Leave unset ({@code Void.class}) for single-interface mode where the processor generates
     * a nested {@code Builder} class.
     */
    Class<?> builder() default Void.class;

    /**
     * Optional custom simple name for the nested builder class in single-interface mode.
     * When blank, defaults to {@code Builder} ({@code <ImplName>.Builder}).
     */
    String builderName() default "";
}
