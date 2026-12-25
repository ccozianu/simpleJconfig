package me.mywiki.configurator;

import java.util.IdentityHashMap;

/**
 * Thread-local cycle guard used by generated {@code toString()} methods so cyclic object graphs
 * (for example, {@code Cell -> feedsInto -> PendingDependencies -> dependsOn[] -> Cell}) render
 * safely instead of throwing {@link StackOverflowError}.
 *
 * <p>JDK 8+ compatible with zero external dependencies.
 */
public final class ToStringSupport {

    private static final ThreadLocal<IdentityHashMap<Object, Boolean>> ACTIVE =
            new ThreadLocal<IdentityHashMap<Object, Boolean>>();

    private ToStringSupport() {
    }

    /**
     * Marks {@code self} as actively being formatted on the current thread.
     *
     * @return {@code true} if formatting may proceed (caller must invoke {@link #exit(Object)}
     *         in a {@code finally} block); {@code false} if a cycle was detected.
     */
    public static boolean enter(Object self) {
        IdentityHashMap<Object, Boolean> map = ACTIVE.get();
        if (map == null) {
            map = new IdentityHashMap<Object, Boolean>(4);
            ACTIVE.set(map);
        }
        if (map.containsKey(self)) {
            return false;
        }
        map.put(self, Boolean.TRUE);
        return true;
    }

    /**
     * Removes {@code self} from the current thread's active formatting set and cleans up the
     * {@link ThreadLocal} once empty so thread pools never retain references.
     */
    public static void exit(Object self) {
        IdentityHashMap<Object, Boolean> map = ACTIVE.get();
        if (map != null) {
            map.remove(self);
            if (map.isEmpty()) {
                ACTIVE.remove();
            }
        }
    }
}
