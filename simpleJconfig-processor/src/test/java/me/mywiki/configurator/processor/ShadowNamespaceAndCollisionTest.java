package me.mywiki.configurator.processor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import me.mywiki.configurator.processor.CompilerTestHarness.CompileResult;
import me.mywiki.configurator.processor.CompilerTestHarness.CompilerBackend;

/**
 * Dual-compiler ({@code javac} + Eclipse {@code ecj}) tests covering the {@code Sjc<TopLevel>}
 * shadow namespace hierarchy, multi-unit package isolation, cross-unit multi-round deferral,
 * incremental recompilation, collision diagnostics, and near-miss convention warnings.
 */
class ShadowNamespaceAndCollisionTest {

    abstract static class Suite {

        @TempDir
        Path tempDir;

        abstract CompilerBackend backend();

        private CompileResult compile(String className, String source) throws IOException {
            return CompilerTestHarness.compile(backend(), tempDir, className, source, List.of());
        }

        private CompileResult compileFiles(Map<String, String> files) throws IOException {
            return CompilerTestHarness.compileFiles(backend(), tempDir, files, List.of(), null);
        }

        @Test
        void twoUnitsInSamePackageWithIdenticalInnerInterfaceNamesDoNotCollide() throws IOException {
            Map<String, String> files = new LinkedHashMap<>();
            files.put("test.Part1Data", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;

                    public class Part1Data {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                        }

                        @SimpleConfig
                        public interface ISolvingContextRO {
                            ICellRO target();
                        }
                    }
                    """);
            files.put("test.Part2Data", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;

                    public class Part2Data {
                        @SimpleRecord
                        public interface ICellRO {
                            String label();
                        }

                        @SimpleConfig
                        public interface ISolvingContextRO {
                            ICellRO target();
                        }
                    }
                    """);
            files.put("test.Part1Solver", """
                    package test;
                    import static test.SjcPart1Data.*;

                    public class Part1Solver {
                        public static SolvingContext solve() {
                            Cell c = Cell.builder().x(42).done();
                            c.x++;
                            return SolvingContext.builder().target(c.freeze()).done();
                        }
                    }
                    """);
            files.put("test.Part2Solver", """
                    package test;
                    import static test.SjcPart2Data.*;

                    public class Part2Solver {
                        public static SolvingContext solve() {
                            Cell c = Cell.builder().label("SHOVEL").done();
                            return SolvingContext.builder().target(c).done();
                        }
                    }
                    """);

            CompileResult res = compileFiles(files);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
            assertTrue(Files.exists(res.generatedSourceDir().resolve("test/SjcPart1Data.java")));
            assertTrue(Files.exists(res.generatedSourceDir().resolve("test/SjcPart2Data.java")));
        }

        @Test
        void deepEnclosingShadowHierarchyAndCrossUnitMultiRoundDeferral() throws IOException {
            Map<String, String> files = new LinkedHashMap<>();
            files.put("test.UnitA", """
                    package test;
                    import me.mywiki.configurator.SimpleRecord;

                    public class UnitA {
                        public static class Level1 {
                            public static class Level2 {
                                @SimpleRecord
                                public interface ITokenRO {
                                    String name();
                                }
                            }
                        }
                    }
                    """);
            files.put("test.UnitB", """
                    package test;
                    import java.util.List;
                    import me.mywiki.configurator.SimpleConfig;

                    public class UnitB {
                        @SimpleConfig
                        public interface IConsumerRO {
                            SjcUnitA.SjcLevel1.SjcLevel2.Token primary();
                            List<SjcUnitA.SjcLevel1.SjcLevel2.Token> extras();
                        }

                        public static SjcUnitB.Consumer build() {
                            var tok = SjcUnitA.SjcLevel1.SjcLevel2.Token.builder().name("ok").done();
                            return SjcUnitB.Consumer.builder().primary(tok).extras(List.of(tok)).done();
                        }
                    }
                    """);

            CompileResult res = compileFiles(files);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
        }

        @Test
        void intraUnitParameterizedAndWildcardSiblingReferencesResolveInRound1() throws IOException {
            Map<String, String> files = new LinkedHashMap<>();
            files.put("test.SamePkgHelper", """
                    package test;
                    public class SamePkgHelper {}
                    """);
            files.put("test.IntraGenerics", """
                    package test;
                    import java.time.LocalDate;
                    import java.util.ArrayList;
                    import java.util.List;
                    import java.util.Map;
                    import me.mywiki.configurator.Nullable;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;
                    import static test.SjcIntraGenerics.*;

                    public class IntraGenerics {
                        @SimpleRecord
                        public interface IBoxRO<T> {
                            T item();
                        }

                        @SimpleRecord
                        public interface IPlainRO {
                            int code();
                        }

                        @SimpleRecord
                        public interface IHolderRO<T> {
                            Box<T> typeVarBox();
                            Box<int[]> primArrayBox();
                            Box<LocalDate> importedBox();
                            Box<SamePkgHelper> samePkgBox();
                            Box<String> strBox();
                            Box<?> anyBox();
                            Box<? extends Number> numBox();
                            Box<? super Integer> supBox();
                            @DefaultsToClass(val = ArrayList.class)
                            List<Plain> plainList();
                            List<? extends Plain> extPlainList();
                            List<? super Plain> supPlainList();
                            Map<String, List<Plain>> nestedPlainMap();
                            SjcIntraGenerics.Plain qualifiedPlain();
                        }

                        public interface PairedSiblingBuilder {
                            PairedSiblingBuilder plain(Plain p);
                            IPairedSiblingRO done();
                        }

                        @SimpleConfig(builder = PairedSiblingBuilder.class)
                        public interface IPairedSiblingRO {
                            Plain plain();
                        }
                    }
                    """);
            CompileResult res = compileFiles(files);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
        }

        @Test
        void generatedClassNamesMatchingJavaLangClassesDoNotShadowInternalTypes() throws IOException {
            CompileResult res = compile("test.AstTypes", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;

                    public class AstTypes {
                        @SimpleRecord
                        public interface IStringRO {
                            java.lang.String raw();
                            float score();
                            double ratio();
                            int count();
                            boolean active();
                        }

                        @SimpleConfig
                        public interface IObjectRO {
                            java.lang.String tag();
                            float weight();
                            default int level() { return 1; }
                        }

                        @SimpleRecord
                        public interface IFloatRO {
                            float val();
                        }

                        @SimpleConfig
                        public interface IIntegerRO {
                            int val();
                        }
                    }
                    """);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
        }

        @Test
        void unnamedPackageTopLevelAndNestedShadowUnitsCompileCleanly() throws IOException {
            CompileResult res = compile("UnnamedHolder", """
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;

                    public class UnnamedHolder {
                        @SimpleRecord
                        public interface INodeRO {
                            int id();
                        }

                        @SimpleConfig
                        public interface IGraphRO {
                            INodeRO root();
                        }

                        public static SjcUnnamedHolder.Graph demo() {
                            var n = SjcUnnamedHolder.Node.builder().id(7).done();
                            return SjcUnnamedHolder.Graph.builder().root(n.freeze()).done();
                        }
                    }
                    """);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
        }

        @Test
        void topLevelInterfaceWithNestedAnnotatedChildEmitsSingleShadowFile() throws IOException {
            CompileResult res = compile("test.IOuterConfigRO", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;
                    import static test.SjcIOuterConfigRO.*;

                    @SimpleConfig
                    public interface IOuterConfigRO {
                        String title();
                        IEntryRO entry();

                        @SimpleRecord
                        interface IEntryRO {
                            int count();
                        }

                        static OuterConfig demo() {
                            Entry e = Entry.builder().count(1).done();
                            return OuterConfig.builder().title("hi").entry(e).done();
                        }
                    }
                    """);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
        }

        @Test
        void incrementalRecompileAllowsExistingGeneratedShadowClassOnClasspath() throws IOException {
            // javac / maven-compiler-plugin keeps target/classes on -classpath during incremental compile,
            // whereas Eclipse JDT deletes target/classes/<Generated>.class before invoking APT.
            org.junit.jupiter.api.Assumptions.assumeTrue(backend() == CompilerBackend.JAVAC);
            String src = """
                    package test;
                    import me.mywiki.configurator.SimpleRecord;
                    public class IncUnit {
                        @SimpleRecord
                        public interface IItemRO {
                            int id();
                        }
                    }
                    """;
            CompileResult first = compile("test.IncUnit", src);
            assertTrue(first.success(), () -> "First compile failed: " + first.errorMessages());

            // Second compile puts first.classOutputDir() (containing test/SjcIncUnit.class) on -classpath!
            Map<String, String> secondFiles = new LinkedHashMap<>();
            secondFiles.put("test.IncUnit", src);
            CompileResult second = CompilerTestHarness.compileFiles(
                    backend(), tempDir, secondFiles, List.of(), first.classOutputDir());
            assertTrue(second.success(), () -> "Incremental compile failed: " + second.errorMessages());
        }

        @Test
        void rejectsUserDefinedClassCollidingWithShadowRoot() throws IOException {
            Map<String, String> files = new LinkedHashMap<>();
            files.put("test.SjcClash", """
                    package test;
                    public class SjcClash {}
                    """);
            files.put("test.Clash", """
                    package test;
                    import me.mywiki.configurator.SimpleRecord;
                    public class Clash {
                        @SimpleRecord
                        public interface IItemRO {
                            int id();
                        }
                    }
                    """);

            CompileResult res = compileFiles(files);
            assertFalse(res.success());
            assertTrue(res.hasErrorContaining("Cannot generate shadow namespace 'test.SjcClash'"),
                    () -> "Errors: " + res.errorMessages());
        }

        @Test
        void rejectsDualAnnotatedInterfaceAndSiblingNameCollisions() throws IOException {
            CompileResult dual = compile("test.DualAnnotated", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;
                    public class DualAnnotated {
                        @SimpleConfig
                        @SimpleRecord
                        public interface IBothRO {
                            int x();
                        }
                    }
                    """);
            assertFalse(dual.success());
            assertTrue(dual.hasErrorContaining("cannot be annotated with both @SimpleConfig and @SimpleRecord"),
                    () -> "Errors: " + dual.errorMessages());

            CompileResult dupLeaf = compile("test.DupLeaf", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;
                    public class DupLeaf {
                        @SimpleConfig
                        public interface IFoo {
                            String a();
                        }

                        @SimpleRecord
                        public interface IFooRO {
                            String b();
                        }
                    }
                    """);
            assertFalse(dupLeaf.success());
            assertTrue(dupLeaf.hasErrorContaining("Duplicate generated class name 'Foo' inside 'SjcDupLeaf'"),
                    () -> "Errors: " + dupLeaf.errorMessages());

            CompileResult containerClash1 = compile("test.ContainerClash1", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;
                    public class ContainerClash1 {
                        @SimpleConfig(name = "SjcSub")
                        public interface IFirst {
                            int a();
                        }

                        public static class Sub {
                            @SimpleRecord
                            public interface ISecondRO {
                                int b();
                            }
                        }
                    }
                    """);
            assertFalse(containerClash1.success());
            assertTrue(containerClash1.hasErrorContaining("collides with nested shadow container 'SjcSub'"),
                    () -> "Errors: " + containerClash1.errorMessages());

            CompileResult containerClash2 = compile("test.ContainerClash2", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;
                    public class ContainerClash2 {
                        public static class Sub {
                            @SimpleRecord
                            public interface IFirstRO {
                                int b();
                            }
                        }

                        @SimpleConfig(name = "SjcSub")
                        public interface ISecond {
                            int a();
                        }
                    }
                    """);
            assertFalse(containerClash2.success());
            assertTrue(containerClash2.hasErrorContaining("collides with nested shadow container 'SjcSub'"),
                    () -> "Errors: " + containerClash2.errorMessages());

            CompileResult enclosingClash = compile("test.EnclosingClash", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.SimpleRecord;
                    public class EnclosingClash {
                        @SimpleConfig(name = "SjcEnclosingClash")
                        public interface IBad1 { int a(); }

                        @SimpleRecord(name = "SjcEnclosingClash")
                        public interface IBad2RO { int a(); }

                        @SimpleConfig(builderName = "_DefaultResolver")
                        public interface IBad3 { int a(); }

                        @SimpleRecord(builderName = "_Frozen")
                        public interface IBad4RO { int a(); }
                    }
                    """);
            assertFalse(enclosingClash.success());
            assertTrue(enclosingClash.hasErrorContaining("collides with enclosing shadow namespace class"),
                    () -> "Errors: " + enclosingClash.errorMessages());
            assertTrue(enclosingClash.hasErrorContaining("collides with an enclosing shadow or internal helper class"),
                    () -> "Errors: " + enclosingClash.errorMessages());
        }

        @Test
        void emitsWarningOnNearMissSimpleConfigEndingInRoWithoutLeadingI() throws IOException {
            CompileResult res = compile("test.NearMiss", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class NearMiss {
                        @SimpleConfig
                        public interface PendingDefinitionRO {
                            String name();
                        }
                    }
                    """);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
            assertTrue(res.hasWarningContaining("did you mean 'IPendingDefinitionRO'?"),
                    () -> "Warnings: " + res.warningMessages());
        }

        @Test
        void rejectsInvalidGenericPostBuildHooksInBothJavacAndEcj() throws IOException {
            CompileResult zeroArgsGeneric = compile("test.IBadGenZeroRO", """
                    package test;
                    import me.mywiki.configurator.PostBuild;
                    import me.mywiki.configurator.SimpleRecord;
                    @SimpleRecord
                    public interface IBadGenZeroRO<T> {
                        T val();
                        @PostBuild
                        static <T> void init() {}
                    }
                    """);
            assertFalse(zeroArgsGeneric.success());
            assertTrue(zeroArgsGeneric.hasErrorContaining("Static @PostBuild method 'init' must take 1 parameter"),
                    () -> "Errors: " + zeroArgsGeneric.errorMessages());

            CompileResult wrongArgGeneric = compile("test.IBadGenWrongRO", """
                    package test;
                    import me.mywiki.configurator.PostBuild;
                    import me.mywiki.configurator.SimpleRecord;
                    import static test.SjcIBadGenWrongRO.*;
                    @SimpleRecord
                    public interface IBadGenWrongRO<T> {
                        T val();
                        @PostBuild
                        static <T> void init(BadGenWrong.Builder<String> b) {}
                    }
                    """);
            assertFalse(wrongArgGeneric.success());
            assertTrue(wrongArgGeneric.hasErrorContaining("parameter must be BadGenWrong.Builder<T>"),
                    () -> "Errors: " + wrongArgGeneric.errorMessages());
        }
    }

    @Nested
    class JavacSuite extends Suite {
        @Override
        CompilerBackend backend() {
            return CompilerBackend.JAVAC;
        }
    }

    @Nested
    class EcjSuite extends Suite {
        @Override
        CompilerBackend backend() {
            return CompilerBackend.ECJ;
        }
    }
}
