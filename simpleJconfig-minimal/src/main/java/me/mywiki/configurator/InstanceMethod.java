package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code static} (non-{@code private}) method on a {@link SimpleRecord} or {@link SimpleConfig}
 * interface whose first parameter is the generated concrete class, causing the annotation processor to
 * emit a forwarding instance method directly on that generated class.
 *
 * <p>This enables Python/C#-style extension methods with direct, cast-free access to mutable fields
 * (on {@link SimpleRecord}) and generated members:
 * <pre>{@code
 * @SimpleRecord
 * public interface ICellRO {
 *     int value();
 *     default int solvedDepsCount() { return 0; }
 *
 *     @InstanceMethod
 *     static void solvedDependency(Cell self, int delta) {
 *         self.solvedDepsCount += delta;
 *     }
 * }
 * }</pre>
 *
 * <p>Generates on {@code Cell}:
 * <pre>{@code
 * public void solvedDependency(int delta) {
 *     ICellRO.solvedDependency(this, delta);
 * }
 * }</pre>
 *
 * <p>Generic interfaces must repeat their type parameters as the leading method type parameters
 * (optional trailing method type parameters are preserved on the forwarded instance method):
 * <pre>{@code
 * @InstanceMethod
 * static <T, R> R map(Box<T> self, Function<T, R> fn) { ... }
 * }</pre>
 *
 * <p>Overrides of {@code Object} contract methods ({@code toString(<GenClass> self)},
 * {@code equals(<GenClass> self, Object o)}, and {@code hashCode(<GenClass> self)}) are emitted
 * with {@code @Override} and suppress the default generated implementation on that class.
 * On {@link SimpleRecord}, frozen snapshot instances ({@code _Frozen}) are a separate immutable type
 * and retain their generated value-based {@code toString}, {@code equals}, and {@code hashCode}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface InstanceMethod {
}
