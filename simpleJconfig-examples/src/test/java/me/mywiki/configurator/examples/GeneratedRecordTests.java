package me.mywiki.configurator.examples;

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
import me.mywiki.configurator.Nullable;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
import me.mywiki.configurator.ReflectiveConfigurator.MissingPropertyException;
import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
import me.mywiki.configurator.SimpleRecord;

/**
 * End-to-end Maven APT integration tests for {@link SimpleRecord}, {@link PostBuild}, and {@link Nullable}.
 */
class GeneratedRecordTests {

    public static class TrimUpper implements Function<String, String> {
        public TrimUpper() {}

        @Override
        public String apply(String input) {
            return input == null ? null : input.trim().toUpperCase();
        }
    }

    /**
     * Record with required (non-defaulted) fields {@code row}, {@code col}, {@code coords}
     * (populated by {@code @PostBuild} on the builder), plus an explicit {@code @Nullable} field.
     */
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

        // Order-independent default method referencing another default property
        default int priority() { return weight() * 10 + solvedDepsCount(); }
        default int solvedDepsCount() { return 0; }

        @Nullable
        @TransformBy(_fun = TrimUpper.class)
        String code();

        @Derived
        default String key() { return row() + ":" + col(); }

        CellBuilder cloneBuilder();
        ICellRO freeze();

        @PostBuild
        static void init(CellBuilder b) {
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

    /**
     * Record where every non-@Nullable field has a default or is populated by @PostBuild,
     * so the no-arg default constructor {@code new Counter()} produces a completely valid record.
     */
    @SimpleRecord
    public interface ICounterRO {
        @DefaultsToInteger(val = 0) int count();
        @DefaultsToClass(val = ArrayList.class) List<String> history();
        String tag();
        @Nullable String note();

        @PostBuild
        static void init(CounterBuilder b) {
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
        static <T> void init(BoxBuilder<T> b) {
            if (b.isValueSet() && b.value() != null && b.version() < 1) {
                b.version(1);
            }
        }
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

        // Direct field mutation: cell.solvedDepsCount++
        cell.solvedDepsCount++;
        cell.solvedDepsCount++;
        assertEquals(2, cell.solvedDepsCount);
        assertEquals(2, cell.solvedDepsCount());

        // Void JavaBean setters (including @TransformBy and non-null guard)
        cell.setLabel("updated");
        cell.setCode("  xy9 ");
        assertEquals("updated", cell.label);
        assertEquals("XY9", cell.code);

        // Non-@Nullable setter rejects null; @Nullable setter accepts null
        assertThrows(NullPointerException.class, () -> cell.setLabel(null));
        cell.setCode(null);
        assertNull(cell.code);
    }

    @Test
    void missingRequiredOrNullFieldsFailBeforeConstructingRecord() {
        // Unassigned required fields (row, col, coords) throw MissingPropertyException
        MissingPropertyException ex1 = assertThrows(MissingPropertyException.class, () ->
                Cell.builder().row(3).done());
        assertTrue(ex1.getMessage().contains("col"));
        assertTrue(ex1.getMessage().contains("coords"));

        // Default no-arg constructor also refuses to construct an incomplete Cell
        MissingPropertyException ex2 = assertThrows(MissingPropertyException.class, Cell::new);
        assertTrue(ex2.getMessage().contains("row"));
        assertTrue(ex2.getMessage().contains("col"));

        // Explicitly setting null on a non-@Nullable reference field throws MissingPropertyException
        MissingPropertyException ex3 = assertThrows(MissingPropertyException.class, () ->
                Cell.builder().row(1).col(2).label(null).done());
        assertTrue(ex3.getMessage().contains("label (null)"));

        // Omitting @Nullable field succeeds with null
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
        CellBuilder b = Cell.builder().row(1).col(2);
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
                .coords(null) // let @PostBuild recompute coords from new row/col on the builder
                .done();

        assertEquals(2, modified.row);
        assertEquals(9, modified.col);
        assertEquals(5, modified.weight);
        assertEquals(3, modified.solvedDepsCount);
        assertArrayEquals(new int[] { 2, 9 }, modified.coords);
        // Original untouched
        assertEquals(4, orig.col);
        assertArrayEquals(new int[] { 2, 4 }, orig.coords);
    }

    @Test
    void hashCodeThrowsOnMutableAndWorksOnFrozen() {
        Cell cell = Cell.builder().row(1).col(2).done();

        IllegalStateException ex = assertThrows(IllegalStateException.class, cell::hashCode);
        assertTrue(ex.getMessage().contains("freeze()"));

        Set<ICellRO> set = new HashSet<>();
        assertThrows(IllegalStateException.class, () -> set.add(cell));

        ICellRO frozen1 = cell.freeze();
        ICellRO frozen2 = Cell.builder().row(1).col(2).doneFrozen();

        assertEquals(frozen1, frozen2);
        assertEquals(frozen1.hashCode(), frozen2.hashCode());
        assertEquals(cell, frozen1);
        assertEquals(frozen1, cell);

        set.add(frozen1);
        assertTrue(set.contains(frozen2));

        // Freezing an already frozen instance is idempotent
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

        // Mutate original record in place
        cell.row = 99;
        cell.solvedDepsCount++;
        cell.deps.add("D2");
        cell.tags.add("T2");
        cell.scores.put("S2", 99);
        cell.coords[0] = 999;

        // Frozen snapshot is completely unaffected
        assertEquals(5, frozen.row());
        assertEquals(0, frozen.solvedDepsCount());
        assertEquals(List.of("D1"), frozen.deps());
        assertEquals(Set.of("T1"), frozen.tags());
        assertEquals(Map.of("S1", 42), frozen.scores());
        assertArrayEquals(new int[] { 5, 6 }, frozen.coords());
        assertNotEquals(cell, frozen);

        // Frozen collections reject mutation
        assertThrows(UnsupportedOperationException.class, () -> frozen.deps().add("boom"));
        assertThrows(UnsupportedOperationException.class, () -> frozen.tags().add("boom"));
        assertThrows(UnsupportedOperationException.class, () -> frozen.scores().put("boom", 1));

        // Can clone a frozen snapshot back into a mutable record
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

        assertEquals(frozen, copy);
        copy.row = 88;
        assertEquals(8, frozen.row());
        assertEquals(88, copy.row);
    }

    @Test
    void genericSimpleRecordWorks() {
        Box<String> box = Box.<String>builder().value("hello").version(0).done();
        assertEquals("hello", box.value);
        assertEquals(1, box.version); // adjusted by @PostBuild on BoxBuilder
        assertThrows(IllegalStateException.class, box::hashCode);

        // Missing non-@Nullable generic value throws MissingPropertyException
        assertThrows(MissingPropertyException.class, () -> Box.<String>builder().done());

        IBoxRO<String> frozen = box.freeze();
        assertEquals("hello", frozen.value());
        assertEquals(1, frozen.version());
        assertEquals(frozen.hashCode(), Box.<String>builder().value("hello").version(1).doneFrozen().hashCode());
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
}
