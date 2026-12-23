package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a read-only record interface ({@code I<Name>RO}) for compile-time generation of a mutable
 * record class ({@code <Name>}), a nested fluent keyword builder ({@code <Name>.Builder}), and an
 * immutable frozen snapshot returned by {@code freeze()}.
 *
 * <p>All generated classes for a compilation unit {@code Foo.java} live inside an owned shadow
 * namespace class {@code SjcFoo} in the same package (mirroring any deeper enclosing types as
 * {@code Sjc<Enclosing>} static member classes), typically imported via
 * {@code import static <pkg>.SjcFoo.*;}.
 *
 * <p>The annotated interface must follow the mandatory {@code I<Name>RO} naming convention
 * (for example, {@code ICellRO} generates {@code Cell} and {@code Cell.Builder}).
 *
 * <p>The generated {@code <Name>} class provides:
 * <ul>
 *   <li>Direct mutable fields (e.g. {@code cell.solvedDepsCount++})</li>
 *   <li>Record-style getters implementing {@code I<Name>RO} (e.g. {@code cell.solvedDepsCount()})</li>
 *   <li>JavaBean void setters (e.g. {@code cell.setSolvedDepsCount(int)})</li>
 *   <li>A default no-arg constructor populating all declared defaults and running {@link PostBuild} hooks</li>
 *   <li>A copy constructor {@code new <Name>(I<Name>RO)}</li>
 *   <li>Fluent keyword construction via {@code <Name>.builder()} ({@code <Name>.Builder})</li>
 *   <li>Copy-with-modification via {@code cloneBuilder()}</li>
 *   <li>An immutable snapshot via {@code freeze()} (and {@code doneFrozen()} on {@code <Name>.Builder})</li>
 *   <li>Fail-fast {@code hashCode()} that throws {@link IllegalStateException} unless frozen via {@code freeze()}</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SimpleRecord {

    /**
     * Optional custom simple name for the generated mutable record class.
     * When blank, derived from the mandatory {@code I<Name>RO} interface name as {@code <Name>}.
     */
    String name() default "";

    /**
     * Optional custom simple name for the nested builder class.
     * When blank, defaults to {@code Builder} ({@code <RecordName>.Builder}).
     */
    String builderName() default "";
}
