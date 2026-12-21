package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a post-construction initialization or validation hook on a {@link SimpleRecord} interface.
 *
 * <p>Annotated methods are executed automatically after default values and builder-supplied fields
 * have been populated (both in the default no-arg constructor {@code new MyRecord()} and in
 * {@code MyRecordBuilder.done()} / {@code doneFrozen()}).
 *
 * <p>Two signatures are supported (both must return {@code void} and must not be {@code private}):
 * <ul>
 *   <li><b>0-arg {@code default} method</b> (validation / invariant check):
 *       {@code @PostBuild default void validate() { ... }}</li>
 *   <li><b>1-arg {@code static} or {@code default} method</b> (custom mutable initialization):
 *       {@code @PostBuild static void init(MyRecord self) { self.count = self.items.size(); }}</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface PostBuild {
}
