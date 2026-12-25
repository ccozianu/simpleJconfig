package me.mywiki.configurator;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a post-initialization or validation hook on a {@link SimpleRecord} or {@link SimpleConfig} interface.
 *
 * <p>Two signatures are supported (both must return {@code void} and must not be {@code private}):
 * <ul>
 *   <li><b>1-arg {@code static} builder hook</b> (runs on the partially constructed builder <em>after</em>
 *       caller-supplied values and all defaults have been populated, and <em>before</em> final
 *       completeness/non-null validation and object construction):
 *       {@code @PostBuild static void init(MyRecord.Builder b) { ... }}</li>
 *   <li><b>0-arg {@code default} validation hook</b> (runs right after all fields are validated and
 *       populated, before the new instance is returned):
 *       {@code @PostBuild default void validate() { ... }}</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface PostBuild {
}
