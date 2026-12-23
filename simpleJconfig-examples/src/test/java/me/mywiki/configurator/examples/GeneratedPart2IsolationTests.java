package me.mywiki.configurator.examples;

import static me.mywiki.configurator.examples.SjcGeneratedPart2IsolationTests.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import me.mywiki.configurator.SimpleConfig;
import me.mywiki.configurator.SimpleRecord;

/**
 * Verifies in the live Maven APT module that a sibling class in the exact same package
 * can declare its own {@code ICellRO} and {@code ISolvingContextRO} without colliding with
 * {@link GeneratedConfigTests} or {@link GeneratedRecordTests}.
 */
class GeneratedPart2IsolationTests {

    @SimpleRecord
    public interface ICellRO {
        String symbol();
        default long accumulator() { return 0L; }
    }

    @SimpleConfig
    public interface ISolvingContextRO {
        ICellRO root();
    }

    @Test
    void siblingClassSamePackageUsesOwnShadowTypesWithoutCollision() {
        Cell cell = Cell.builder().symbol("PART2").done();
        cell.accumulator += 100L;

        SolvingContext ctx = SolvingContext.builder().root(cell.freeze()).done();
        assertEquals("PART2", ctx.root().symbol());
        assertEquals(100L, ctx.root().accumulator());
    }
}
