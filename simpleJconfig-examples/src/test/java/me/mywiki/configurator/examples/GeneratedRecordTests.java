package me.mywiki.configurator.examples;

import static me.mywiki.configurator.examples.SjcGeneratedRecordTests.*;
import static me.mywiki.configurator.examples.SjcGeneratedRecordTests.SjcCellState.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import me.mywiki.configurator.Derived;
import me.mywiki.configurator.ExcludeFromEquals;
import me.mywiki.configurator.ExcludeFromToString;
import me.mywiki.configurator.InstanceMethod;
import me.mywiki.configurator.Nullable;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToBoolean;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
import me.mywiki.configurator.ReflectiveConfigurator.MissingPropertyException;
import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
import me.mywiki.configurator.SimpleRecord;

/**
 * End-to-end Maven APT integration tests for {@link SimpleRecord}, {@link PostBuild}, and {@link Nullable}
 * inside {@code SjcGeneratedRecordTests}.
 */
class GeneratedRecordTests {

    public static class TrimUpper implements Function<String, String> {
        public TrimUpper() {}

        @Override
        public String apply(String input) {
            return input == null ? null : input.trim().toUpperCase();
        }
    }

    @SimpleRecord
    public interface ICellRO {
        int row();
        int col();
        @DefaultsToString(val = "cell") String label();
        @DefaultsToInteger(val = 1) int weight();
        @DefaultsToClass(val = ArrayList.class) List<String> deps();
        @DefaultsToClass(val = HashSet.class) Set<String> tags();
        @DefaultsToClass(val = HashMap.class) Map<String, Integer> scores();
        int[] coords();

        default int priority() { return weight() * 10 + solvedDepsCount(); }
        default int solvedDepsCount() { return 0; }

        @Nullable
        @TransformBy(_fun = TrimUpper.class)
        String code();

        @Derived
        default String key() { return row() + ":" + col(); }

        Cell.Builder cloneBuilder();
        ICellRO freeze();

        @PostBuild
        static void init(Cell.Builder b) {
            if ((!b.isCoordsSet() || b.coords() == null) && b.isRowSet() && b.isColSet()) {
                b.coords(new int[] { b.row(), b.col() });
            }
        }

        @PostBuild
        default void validate() {
            if (weight() < 0) {
                throw new IllegalArgumentException("weight must be >= 0");
            }
        }
    }

    @SimpleRecord
    public interface ICounterRO {
        @DefaultsToInteger(val = 0) int count();
        @DefaultsToClass(val = ArrayList.class) List<String> history();
        String tag();
        @Nullable String note();

        @PostBuild
        static void init(Counter.Builder b) {
            if (!b.isTagSet()) {
                b.tag("cnt-" + b.count());
            }
        }
    }

    @SimpleRecord
    public interface IBoxRO<T> {
        T value();
        default int version() { return 1; }
        IBoxRO<T> freeze();

        @PostBuild
        static <T> void init(Box.Builder<T> b) {
            if (b.isValueSet() && b.value() != null && b.version() < 1) {
                b.version(1);
            }
        }
    }

    @SimpleRecord
    public interface IGraphNodeRO {
        String name();
        @Nullable
        @ExcludeFromToString
        @ExcludeFromEquals
        IGraphNodeRO parent();

        @Nullable
        IGraphNodeRO peer();
    }

    public sealed interface CellState permits CellState.ISolvedRO, CellState.IPendingDepsRO {
        @SimpleRecord
        non-sealed interface ISolvedRO extends CellState {
            int value();
        }

        @SimpleRecord
        non-sealed interface IPendingDepsRO extends CellState {
            @DefaultsToClass(val = ArrayList.class) List<String> deps();
            default int solvedDepsCount() { return 0; }
        }
    }

    @Test
    void directFieldMutationGettersAndJavaBeanSetters() {
        Cell cell = Cell.builder()
                .row(3)
                .col(7)
                .code("  ab1  ")
                .done();

        assertEquals(3, cell.row);
        assertEquals(7, cell.col);
        assertEquals(3, cell.row());
        assertEquals(7, cell.col());
        assertEquals("cell", cell.label());
        assertEquals(1, cell.weight());
        assertEquals(0, cell.solvedDepsCount());
        assertEquals(10, cell.priority());
        assertEquals("AB1", cell.code());
        assertEquals("3:7", cell.key());
        assertArrayEquals(new int[] { 3, 7 }, cell.coords());

        cell.solvedDepsCount++;
        cell.solvedDepsCount++;
        assertEquals(2, cell.solvedDepsCount);
        assertEquals(2, cell.solvedDepsCount());

        cell.setLabel("updated");
        cell.setCode("  xy9 ");
        assertEquals("updated", cell.label);
        assertEquals("XY9", cell.code);

        assertThrows(NullPointerException.class, () -> cell.setLabel(null));
        cell.setCode(null);
        assertNull(cell.code);
    }

    @Test
    void missingRequiredOrNullFieldsFailBeforeConstructingRecord() {
        MissingPropertyException ex1 = assertThrows(MissingPropertyException.class, () ->
                Cell.builder().row(3).done());
        assertTrue(ex1.getMessage().contains("col"));
        assertTrue(ex1.getMessage().contains("coords"));

        MissingPropertyException ex2 = assertThrows(MissingPropertyException.class, Cell::new);
        assertTrue(ex2.getMessage().contains("row"));
        assertTrue(ex2.getMessage().contains("col"));

        MissingPropertyException ex3 = assertThrows(MissingPropertyException.class, () ->
                Cell.builder().row(1).col(2).label(null).done());
        assertTrue(ex3.getMessage().contains("label (null)"));

        Cell ok = Cell.builder().row(1).col(2).done();
        assertNull(ok.code());
    }

    @Test
    void defaultConstructorSucceedsWhenDefaultsAndPostBuildSatisfyAllFields() {
        Counter c1 = new Counter();
        Counter c2 = new Counter();

        assertEquals(0, c1.count);
        assertEquals("cnt-0", c1.tag);
        assertNull(c1.note);
        assertNotSame(c1.history, c2.history);

        c1.history.add("step1");
        assertTrue(c2.history.isEmpty());
    }

    @Test
    void reusingBuilderProducesIsolatedInstancesAndFreshDefaults() {
        Cell.Builder b = Cell.builder().row(1).col(2);
        Cell c1 = b.done();
        Cell c2 = b.col(9).done();

        assertArrayEquals(new int[] { 1, 2 }, c1.coords);
        assertArrayEquals(new int[] { 1, 9 }, c2.coords);
        assertNotSame(c1.deps, c2.deps);
        c1.deps.add("only-c1");
        assertTrue(c2.deps.isEmpty());
    }

    @Test
    void postBuildValidationRejectsInvalidState() {
        assertThrows(IllegalArgumentException.class, () ->
                Cell.builder().row(1).col(2).weight(-5).done());
    }

    @Test
    void cloneBuilderCreatesModifiedCopyLikeOcamlWith() {
        Cell orig = Cell.builder()
                .row(2)
                .col(4)
                .weight(5)
                .done();
        orig.solvedDepsCount = 3;

        Cell modified = orig.cloneBuilder()
                .col(9)
                .coords(null)
                .done();

        assertEquals(2, modified.row);
        assertEquals(9, modified.col);
        assertEquals(5, modified.weight);
        assertEquals(3, modified.solvedDepsCount);
        assertArrayEquals(new int[] { 2, 9 }, modified.coords);
        assertEquals(4, orig.col);
        assertArrayEquals(new int[] { 2, 4 }, orig.coords);
    }

    @Test
    void mutableRecordsUseIdentitySemanticsWhileFrozenAcquiresValueSemantics() {
        Cell cell1 = Cell.builder().row(1).col(2).done();
        Cell cell2 = Cell.builder().row(1).col(2).done();

        // Mutable records inherit Object identity equals() and hashCode()
        assertEquals(cell1, cell1);
        assertNotEquals(cell1, cell2);
        assertEquals(System.identityHashCode(cell1), cell1.hashCode());

        // Safe in HashSet/HashMap by object identity even across mutations
        Set<Object> set = new HashSet<>();
        set.add(cell1);
        cell1.row = 99;
        assertTrue(set.contains(cell1));
        cell1.row = 1;

        // Frozen snapshots acquire value semantics and are never equal to mutable instances
        ICellRO frozen1 = cell1.freeze();
        ICellRO frozen2 = Cell.builder().row(1).col(2).doneFrozen();

        assertEquals(frozen1, frozen2);
        assertEquals(frozen1.hashCode(), frozen2.hashCode());
        assertNotEquals(cell1, frozen1);
        assertNotEquals(frozen1, cell1);

        set.add(frozen1);
        assertTrue(set.contains(frozen2));

        assertSame(frozen1, frozen1.freeze());
        assertSame(frozen1, Cell.freezeOf(frozen1));
    }

    @Test
    void freezeCreatesDetachedImmutableSnapshot() {
        Cell cell = Cell.builder().row(5).col(6).done();
        cell.deps.add("D1");
        cell.tags.add("T1");
        cell.scores.put("S1", 42);

        ICellRO frozen = cell.freeze();

        cell.row = 99;
        cell.solvedDepsCount++;
        cell.deps.add("D2");
        cell.tags.add("T2");
        cell.scores.put("S2", 99);
        cell.coords[0] = 999;

        assertEquals(5, frozen.row());
        assertEquals(0, frozen.solvedDepsCount());
        assertEquals(List.of("D1"), frozen.deps());
        assertEquals(Set.of("T1"), frozen.tags());
        assertEquals(Map.of("S1", 42), frozen.scores());
        assertArrayEquals(new int[] { 5, 6 }, frozen.coords());
        assertNotEquals(cell, frozen);

        assertThrows(UnsupportedOperationException.class, () -> frozen.deps().add("boom"));
        assertThrows(UnsupportedOperationException.class, () -> frozen.tags().add("boom"));
        assertThrows(UnsupportedOperationException.class, () -> frozen.scores().put("boom", 1));

        Cell thawed = frozen.cloneBuilder().row(10).done();
        assertEquals(10, thawed.row);
        assertEquals(6, thawed.col);
        thawed.solvedDepsCount++;
        assertEquals(1, thawed.solvedDepsCount);
    }

    @Test
    void copyConstructorCreatesMutableCopyFromFrozen() {
        ICellRO frozen = Cell.builder().row(8).col(9).doneFrozen();
        Cell copy = Cell.copyOf(frozen);

        // Mutable copy has identity semantics; re-freezing matches original snapshot by value
        assertNotEquals(frozen, copy);
        assertEquals(frozen, copy.freeze());
        copy.row = 88;
        assertEquals(8, frozen.row());
        assertEquals(88, copy.row);
    }

    @Test
    void genericSimpleRecordWorks() {
        Box<String> box = Box.<String>builder().value("hello").version(0).done();
        assertEquals("hello", box.value);
        assertEquals(1, box.version);
        assertEquals(System.identityHashCode(box), box.hashCode());

        assertThrows(MissingPropertyException.class, () -> Box.<String>builder().done());

        IBoxRO<String> frozen = box.freeze();
        assertEquals("hello", frozen.value());
        assertEquals(1, frozen.version());
        assertEquals(frozen.hashCode(), Box.<String>builder().value("hello").version(1).doneFrozen().hashCode());
    }

    @Test
    void excludeAnnotationsAndCycleSafeToStringWorkOnGraphs() {
        GraphNode a = GraphNode.builder().name("A").done();
        GraphNode b = GraphNode.builder().name("B").parent(a).peer(a).done();
        a.setPeer(b);

        // Cyclic peer graph does not StackOverflowError in toString()
        String str = a.toString();
        assertTrue(str.contains("name=A"), str);
        assertTrue(str.contains("name=B"), str);
        assertTrue(str.contains("[cycle]"), str);
        assertTrue(!str.contains("parent="), "@ExcludeFromToString must omit parent: " + str);

        // @ExcludeFromEquals excludes parent from both frozen equals() and hashCode()
        IGraphNodeRO f1 = GraphNode.builder().name("X").parent(a).doneFrozen();
        IGraphNodeRO f2 = GraphNode.builder().name("X").parent(b).doneFrozen();
        assertEquals(f1, f2);
        assertEquals(f1.hashCode(), f2.hashCode());

        // Non-excluded peer still participates in frozen equality
        IGraphNodeRO f3 = GraphNode.builder().name("X").parent(a).peer(b).doneFrozen();
        assertNotEquals(f1, f3);
    }

    @Test
    void sealedSumTypeWithPatternMatching() {
        PendingDeps pending = PendingDeps.builder().done();
        pending.deps.add("A");
        pending.solvedDepsCount++;

        Solved solved = Solved.builder().value(42).done();

        List<CellState> states = List.of(pending, solved, pending.freeze(), solved.freeze());
        List<String> described = new ArrayList<>();
        for (CellState st : states) {
            final String desc;
            if (st instanceof CellState.ISolvedRO s) {
                desc = "solved=" + s.value();
            } else if (st instanceof CellState.IPendingDepsRO p) {
                desc = "pending=" + p.solvedDepsCount() + "/" + p.deps().size();
            } else {
                throw new AssertionError("Unreachable sealed subtype: " + st);
            }
            described.add(desc);
        }

        assertEquals(List.of("pending=1/1", "solved=42", "pending=1/1", "solved=42"), described);
    }

    @SimpleRecord
    public interface ITaskNodeRO {
        String id();
        default int remainingDeps() { return 0; }
        @DefaultsToBoolean(val = false) boolean doneFlag();
        @DefaultsToBoolean(val = true) Boolean active();

        @InstanceMethod
        static void resolveOne(TaskNode self, TaskNode dep) {
            self.remainingDeps = Math.max(0, self.remainingDeps - 1);
            if (dep != null && self.remainingDeps == 0) {
                self.id = self.id + "!";
            }
        }

        @InstanceMethod
        static String toString(TaskNode self) {
            return "TaskNode<" + self.id + ":" + self.remainingDeps + ">";
        }
    }

    @Test
    void instanceMethodsMutateAndOverrideToStringOnSimpleRecord() {
        TaskNode dep = TaskNode.builder().id("dep").done();
        assertTrue(!dep.doneFlag());
        assertEquals(Boolean.TRUE, dep.active());
        TaskNode node = TaskNode.builder().id("main").remainingDeps(2).doneFlag(true).active(Boolean.FALSE).done();
        assertTrue(node.doneFlag());
        assertEquals(Boolean.FALSE, node.active());
        node.resolveOne(dep);
        assertEquals("TaskNode<main:1>", node.toString());
        node.resolveOne(dep);
        assertEquals("TaskNode<main!:0>", node.toString());

        // Frozen snapshots retain their own generated value-based toString()
        ITaskNodeRO frozen = node.freeze();
        assertTrue(frozen.toString().startsWith("TaskNode[frozen]{"), frozen.toString());
    }
}
