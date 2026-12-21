package me.mywiki.configurator.processor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SimpleRecordProcessorTest {

    @TempDir
    Path tempDir;

    record CompileResult(boolean success, List<String> errorMessages) {
        boolean hasErrorContaining(String fragment) {
            return errorMessages.stream().anyMatch(m -> m.contains(fragment));
        }
    }

    private CompileResult compile(String className, String source) throws IOException {
        return compile(className, source, List.of());
    }

    private CompileResult compile(String className, String source, List<String> extraOptions) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Path outDir = Files.createTempDirectory(tempDir, "classes");
        Path genDir = Files.createTempDirectory(tempDir, "generated");

        try (StandardJavaFileManager fm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, List.of(outDir));
            fm.setLocationFromPaths(StandardLocation.SOURCE_OUTPUT, List.of(genDir));

            JavaFileObject src = new SimpleJavaFileObject(
                    URI.create("string:///" + className.replace('.', '/') + ".java"),
                    JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return source;
                }
            };

            List<String> options = new ArrayList<>();
            options.add("-classpath");
            options.add(System.getProperty("java.class.path"));
            options.addAll(extraOptions);
            JavaCompiler.CompilationTask task = compiler.getTask(null, fm, diagnostics, options, null, List.of(src));
            task.setProcessors(List.of(new SimpleRecordProcessor()));
            boolean ok = Boolean.TRUE.equals(task.call());

            List<String> errors = new ArrayList<>();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    errors.add(d.getMessage(Locale.ROOT));
                }
            }
            return new CompileResult(ok, errors);
        }
    }

    @Test
    void rejectsClassTarget() throws IOException {
        CompileResult res = compile("test.INotInterfaceRO", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public class INotInterfaceRO {}
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("only be applied to interfaces"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsInterfaceNotFollowingIRoConvention() throws IOException {
        CompileResult res1 = compile("test.Cell", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface Cell {
                    int row();
                }
                """);
        assertFalse(res1.success());
        assertTrue(res1.hasErrorContaining("I<Name>RO"), () -> "Errors: " + res1.errorMessages());

        CompileResult res2 = compile("test.IRO", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IRO {
                    int row();
                }
                """);
        assertFalse(res2.success());
        assertTrue(res2.hasErrorContaining("I<Name>RO"), () -> "Errors: " + res2.errorMessages());
    }

    @Test
    void rejectsPrivateInterface() throws IOException {
        CompileResult res = compile("test.OuterPrivate", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                public class OuterPrivate {
                    @SimpleRecord
                    private interface IHiddenRO {
                        int x();
                    }
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("must not be private"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsReservedBuilderTerminatorPropertyNames() throws IOException {
        CompileResult res = compile("test.IBadPropRO", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IBadPropRO {
                    String done();
                    String doneFrozen();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("'done' is reserved"), () -> "Errors: " + res.errorMessages());
        assertTrue(res.hasErrorContaining("'doneFrozen' is reserved"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsDuplicateJavaBeanSetterName() throws IOException {
        CompileResult res = compile("test.IDupSetterRO", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IDupSetterRO {
                    int foo();
                    int Foo();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("duplicate JavaBean setter name 'setFoo'"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsNullableOnPrimitiveProperty() throws IOException {
        CompileResult res = compile("test.IBadNullableRO", """
                package test;
                import me.mywiki.configurator.Nullable;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IBadNullableRO {
                    @Nullable int row();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("@Nullable cannot be applied to primitive"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsPostBuildTakingConstructedRecordInsteadOfBuilder() throws IOException {
        CompileResult res = compile("test.IBadHookTargetRO", """
                package test;
                import me.mywiki.configurator.PostBuild;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IBadHookTargetRO {
                    int x();

                    @PostBuild
                    static void init(BadHookTarget self) {}
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("parameter must be BadHookTargetBuilder"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsInvalidPostBuildMethods() throws IOException {
        CompileResult res = compile("test.IBadHookRO", """
                package test;
                import me.mywiki.configurator.PostBuild;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IBadHookRO {
                    int x();

                    @PostBuild
                    static void badStaticZeroArgs() {}

                    @PostBuild
                    default int badNonVoid() { return 1; }

                    @PostBuild
                    void badAbstract();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("Static @PostBuild method 'badStaticZeroArgs' must take 1 parameter"),
                () -> "Errors: " + res.errorMessages());
        assertTrue(res.hasErrorContaining("must return void"), () -> "Errors: " + res.errorMessages());
        assertTrue(res.hasErrorContaining("must be either static"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsWrongFreezeAndCloneBuilderReturnTypes() throws IOException {
        CompileResult res = compile("test.IBadSpecialRO", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IBadSpecialRO {
                    int x();
                    String freeze();
                    String cloneBuilder();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("freeze() must return"), () -> "Errors: " + res.errorMessages());
        assertTrue(res.hasErrorContaining("cloneBuilder() must return"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void compilesFullFeaturedRecordCleanlyWithStrictLint() throws IOException {
        CompileResult res = compile("test.ICellRO", """
                package test;
                import java.util.ArrayList;
                import java.util.HashMap;
                import java.util.HashSet;
                import java.util.List;
                import java.util.Map;
                import java.util.Set;
                import java.util.function.Function;
                import me.mywiki.configurator.Derived;
                import me.mywiki.configurator.Nullable;
                import me.mywiki.configurator.PostBuild;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
                import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
                import me.mywiki.configurator.SimpleRecord;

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
                    default int solvedDepsCount() { return deps().size(); }

                    @Nullable
                    @TransformBy(_fun = TrimFn.class)
                    String note();

                    @Derived
                    default String key() { return row() + ":" + col(); }

                    CellBuilder cloneBuilder();
                    ICellRO freeze();

                    @PostBuild
                    static void init(CellBuilder b) {
                        if (!b.isCoordsSet() || b.coords() == null) {
                            b.coords(new int[] { b.row(), b.col() });
                        }
                    }

                    @PostBuild
                    default void validate() {
                        if (weight() < 0) {
                            throw new IllegalArgumentException("weight < 0");
                        }
                    }

                    class TrimFn implements Function<String, String> {
                        public TrimFn() {}
                        @Override
                        public String apply(String s) { return s == null ? null : s.trim(); }
                    }
                }
                """, List.of("-Xlint:all,-options,-path,-processing", "-Werror"));
        assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void compilesGenericRecordWithBuilderPostBuildCleanly() throws IOException {
        CompileResult res = compile("test.IPairRO", """
                package test;
                import me.mywiki.configurator.Nullable;
                import me.mywiki.configurator.PostBuild;
                import me.mywiki.configurator.SimpleRecord;

                @SimpleRecord
                public interface IPairRO<A, B extends Number> {
                    @Nullable A first();
                    B second();
                    default int tag() { return 0; }
                    PairBuilder<A, B> cloneBuilder();
                    IPairRO<A, B> freeze();

                    @PostBuild
                    static <A, B extends Number> void init(PairBuilder<A, B> b) {
                        if (b.first() != null && b.tag() == 0) {
                            b.tag(1);
                        }
                    }
                }
                """, List.of("-Xlint:all,-options,-path,-processing", "-Werror"));
        assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void compilesSealedSumTypeWithExhaustiveSwitch() throws IOException {
        CompileResult res = compile("test.CellState", """
                package test;
                import java.util.ArrayList;
                import java.util.List;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
                import me.mywiki.configurator.SimpleRecord;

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

                    static String describe(CellState state) {
                        return switch (state) {
                            case ISolvedRO s -> "solved:" + s.value();
                            case IPendingDepsRO p -> "pending:" + p.solvedDepsCount();
                        };
                    }
                }
                """, List.of("-Xlint:all,-options,-path,-processing", "-Werror"));
        assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void generatedRecordCodeCompilesCleanlyUnderRelease8() throws IOException {
        CompileResult res = compile("test.ILegacyCellRO", """
                package test;
                import java.util.ArrayList;
                import java.util.List;
                import me.mywiki.configurator.Nullable;
                import me.mywiki.configurator.PostBuild;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                import me.mywiki.configurator.SimpleRecord;

                @SimpleRecord
                public interface ILegacyCellRO {
                    @DefaultsToInteger(val = 0) int row();
                    @DefaultsToInteger(val = 5) int col();
                    @DefaultsToClass(val = ArrayList.class) List<String> deps();
                    @Nullable String comment();
                    default int solvedDepsCount() { return 0; }
                    LegacyCellBuilder cloneBuilder();
                    ILegacyCellRO freeze();

                    @PostBuild
                    static void init(LegacyCellBuilder b) {
                        b.solvedDepsCount(b.deps().size());
                    }
                }
                """, List.of("--release", "8", "-Xlint:all,-options,-path,-processing", "-Werror"));
        assertTrue(res.success(), () -> "Release 8 compile errors: " + res.errorMessages());
    }

    @Test
    void coversRecordAllPrimitivesArraysCustomNamesCollisionsAndMultiRound() throws IOException {
        CompileResult res = compile("test.AllFeaturesRecordBundle", """
                package test;
                import java.util.function.Function;
                import me.mywiki.configurator.Nullable;
                import me.mywiki.configurator.PostBuild;
                import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
                import me.mywiki.configurator.SimpleRecord;

                public class AllFeaturesRecordBundle {
                    public static class ObjFn implements Function<Object, Object> {
                        public ObjFn() {}
                        @Override public Object apply(Object o) { return o; }
                    }

                    @SimpleRecord(name = "CustomChild", builderName = "CustomChildB")
                    public interface IChildRO {
                        String id();
                    }

                    // Multi-round: references generated CustomChild before it exists in round 1
                    @SimpleRecord
                    public interface IParentRO {
                        CustomChild child();
                        boolean flag();
                        byte b();
                        short s();
                        char c();
                        long l();
                        float f();
                        double d();
                        String[][] matrix();
                        @Nullable @TransformBy(_fun = ObjFn.class) String rawNote();
                        @TransformBy(_fun = ObjFn.class) long rawLong();
                        default String helper(int x) { return String.valueOf(x); }
                        @Override String toString();
                        @Override int hashCode();
                        @Override boolean equals(Object o);
                    }

                    @SimpleRecord
                    public interface IEmptyRO {
                    }
                }
                """, List.of("-Xlint:all,-options,-path,-processing", "-Werror"));
        assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void coversRecordValidationEdgeErrors() throws IOException {
        CompileResult badNames = compile("test.INameErrorsRO", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                public class INameErrorsRO {
                    @SimpleRecord(name = "class")
                    public interface IBadCustomNameRO { int x(); }

                    @SimpleRecord(builderName = "123bad")
                    public interface IBadBuilderNameRO { int x(); }

                    @SimpleRecord(name = "Same", builderName = "Same")
                    public interface ISameNameRO { int x(); }
                }
                """);
        assertFalse(badNames.success());
        assertTrue(badNames.hasErrorContaining("not a valid Java identifier"), () -> "Errors: " + badNames.errorMessages());
        assertTrue(badNames.hasErrorContaining("must differ"), () -> "Errors: " + badNames.errorMessages());

        CompileResult badMembers = compile("test.IBadMembersRO", """
                package test;
                import me.mywiki.configurator.Derived;
                import me.mywiki.configurator.PostBuild;
                import me.mywiki.configurator.SimpleRecord;

                @SimpleRecord
                public interface IBadMembersRO {
                    int x();
                    default void setX(int v) {}
                    void badVoid();
                    String badParam(int a);
                    @Derived String badDerived();
                    IBadMembersRO freeze(int a);
                    BadMembersBuilder cloneBuilder(int a);

                    @PostBuild
                    default void badDefaultWithArg(BadMembersBuilder b) {}

                    @PostBuild
                    private static void badPrivateHook(BadMembersBuilder b) {}
                }
                """);
        assertFalse(badMembers.success());
        assertTrue(badMembers.hasErrorContaining("collides with an existing method"), () -> "Errors: " + badMembers.errorMessages());
        assertTrue(badMembers.hasErrorContaining("must not return void"), () -> "Errors: " + badMembers.errorMessages());
        assertTrue(badMembers.hasErrorContaining("must take 0 parameters"), () -> "Errors: " + badMembers.errorMessages());
        assertTrue(badMembers.hasErrorContaining("@Derived can only be applied to default methods"), () -> "Errors: " + badMembers.errorMessages());
        assertTrue(badMembers.hasErrorContaining("freeze() must take 0 parameters"), () -> "Errors: " + badMembers.errorMessages());
        assertTrue(badMembers.hasErrorContaining("cloneBuilder() must take 0 parameters"), () -> "Errors: " + badMembers.errorMessages());
        assertTrue(badMembers.hasErrorContaining("Default @PostBuild method 'badDefaultWithArg' must take 0 parameters"),
                () -> "Errors: " + badMembers.errorMessages());
        assertTrue(badMembers.hasErrorContaining("must not be private"), () -> "Errors: " + badMembers.errorMessages());

        CompileResult unresolved = compile("test.IUnresolvedRecRO", """
                package test;
                import me.mywiki.configurator.SimpleRecord;
                @SimpleRecord
                public interface IUnresolvedRecRO extends MissingBase {
                    MissingProp p();
                }
                """);
        assertFalse(unresolved.success());
        assertTrue(unresolved.hasErrorContaining("Unresolved superinterface"), () -> "Errors: " + unresolved.errorMessages());
    }
}
