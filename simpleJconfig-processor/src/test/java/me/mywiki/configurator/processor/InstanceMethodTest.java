package me.mywiki.configurator.processor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import me.mywiki.configurator.processor.CompilerTestHarness.CompileResult;
import me.mywiki.configurator.processor.CompilerTestHarness.CompilerBackend;

/**
 * Dual-compiler ({@code javac} + Eclipse {@code ecj}) tests for {@code @InstanceMethod}
 * forwarding on both {@code @SimpleRecord} and {@code @SimpleConfig}.
 */
class InstanceMethodTest {

    abstract static class Suite {

        @TempDir
        Path tempDir;

        abstract CompilerBackend backend();

        private CompileResult compile(String className, String source) throws IOException {
            return CompilerTestHarness.compile(backend(), tempDir, className, source, List.of());
        }

        private CompileResult compile(String className, String source, List<String> extraOptions) throws IOException {
            return CompilerTestHarness.compile(backend(), tempDir, className, source, extraOptions);
        }

        @Test
        void simpleRecordMutatingAndSiblingInstanceMethodsAndOverrides() throws Exception {
            String src = """
                    package test;
                    import static test.SjcDay7.*;
                    import java.io.IOException;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.Nullable;
                    import me.mywiki.configurator.SimpleRecord;

                    public class Day7 {
                        @SimpleRecord
                        public interface ICellRO {
                            String name();
                            default int solvedDepsCount() { return 0; }
                            @Nullable Cell lastDep();

                            @InstanceMethod
                            static void solvedDependency(Cell self, Cell dep) {
                                self.solvedDepsCount++;
                                self.setLastDep(dep);
                            }

                            @InstanceMethod
                            static String tagAll(Cell self, String prefix, String... tags) {
                                StringBuilder sb = new StringBuilder(prefix).append(":").append(self.name);
                                for (String t : tags) {
                                    sb.append(",").append(t);
                                }
                                return sb.toString();
                            }

                            @InstanceMethod
                            static void checkValid(Cell self) throws IOException {
                                if (self.solvedDepsCount < 0) {
                                    throw new IOException("negative");
                                }
                            }

                            @InstanceMethod
                            static String toString(Cell self) {
                                return "CustomCell(" + self.name + ":" + self.solvedDepsCount + ")";
                            }

                            @InstanceMethod
                            static boolean equals(Cell self, Object o) {
                                return o instanceof Cell && self.name.equals(((Cell) o).name);
                            }

                            @InstanceMethod
                            static int hashCode(Cell self) {
                                return self.name.hashCode();
                            }
                        }

                        public static String runDemo() throws IOException {
                            Cell a = Cell.builder().name("A").done();
                            Cell b = Cell.builder().name("B").done();
                            Cell a2 = Cell.builder().name("A").done();
                            a.solvedDependency(b);
                            a.checkValid();
                            String tagged = a.tagAll("p", "x", "y");
                            return a.toString() + "|" + tagged + "|" + a.equals(a2) + "|" + (a.hashCode() == a2.hashCode())
                                    + "|" + a.lastDep().name();
                        }
                    }
                    """;
            CompileResult res = compile("test.Day7", src);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());

            try (URLClassLoader loader = new URLClassLoader(new URL[] {res.classOutputDir().toUri().toURL()},
                    getClass().getClassLoader())) {
                Class<?> day7 = loader.loadClass("test.Day7");
                Method runDemo = day7.getMethod("runDemo");
                assertEquals("CustomCell(A:1)|p:A,x,y|true|true|B", runDemo.invoke(null));
            }
        }

        @Test
        void simpleRecordGenericInstanceMethodsAndExtraTypeParams() throws Exception {
            String src = """
                    package test;
                    import static test.SjcBoxes.*;
                    import java.util.function.Function;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;

                    public class Boxes {
                        @SimpleRecord
                        public interface IBoxRO<T> {
                            T value();

                            @InstanceMethod
                            static <T> T swap(Box<T> self, T next) {
                                T prev = self.value;
                                self.value = next;
                                return prev;
                            }

                            @InstanceMethod
                            static <T, R extends CharSequence> int mapLength(Box<T> self, Function<T, R> fn) {
                                return fn.apply(self.value).length();
                            }
                        }

                        @SimpleRecord
                        public interface IQualifiedBoxRO<T> {
                            T item();

                            @InstanceMethod
                            static <T> T replaceQualified(SjcBoxes.QualifiedBox<T> self, T next) {
                                T prev = self.item;
                                self.item = next;
                                return prev;
                            }
                        }

                        public static String runDemo() {
                            Box<String> b = Box.<String>builder().value("hi").done();
                            String prev = b.swap("hello");
                            int len = b.mapLength(s -> s + "!");
                            QualifiedBox<Integer> qb = QualifiedBox.<Integer>builder().item(10).done();
                            Integer old = qb.replaceQualified(20);
                            return prev + ":" + b.value() + ":" + len + ":" + old + ":" + qb.item();
                        }
                    }
                    """;
            CompileResult res = compile("test.Boxes", src);
            if (backend() == CompilerBackend.ECJ) {
                assertFalse(res.success());
                assertTrue(res.hasErrorContaining("Eclipse ECJ drops parameter lists"), res.errorMessages().toString());
                return;
            }
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());

            try (URLClassLoader loader = new URLClassLoader(new URL[] {res.classOutputDir().toUri().toURL()},
                    getClass().getClassLoader())) {
                Class<?> boxes = loader.loadClass("test.Boxes");
                assertEquals("hi:hello:6:10:20", boxes.getMethod("runDemo").invoke(null));
            }
        }

        @Test
        void simpleRecordUnqualifiedGenericAndQualifiedNonGenericWorkOnBothCompilers() throws Exception {
            String src = """
                    package test;
                    import static test.SjcBoxes2.*;
                    import java.util.function.Function;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;

                    public class Boxes2 {
                        @SimpleRecord
                        public interface IBoxRO<T> {
                            T value();

                            @InstanceMethod
                            static <T> T swap(Box<T> self, T next) {
                                T prev = self.value;
                                self.value = next;
                                return prev;
                            }

                            @InstanceMethod
                            static <T, R extends CharSequence> int mapLength(Box<T> self, Function<T, R> fn) {
                                return fn.apply(self.value).length();
                            }
                        }

                        @SimpleRecord
                        public interface INamedBoxRO {
                            String item();

                            @InstanceMethod
                            static String replaceQualified(SjcBoxes2.NamedBox self, String next) {
                                String prev = self.item;
                                self.item = next;
                                return prev;
                            }
                        }

                        public static String runDemo() {
                            Box<String> b = Box.<String>builder().value("hi").done();
                            String prev = b.swap("hello");
                            int len = b.mapLength(s -> s + "!");
                            NamedBox nb = NamedBox.builder().item("a").done();
                            String old = nb.replaceQualified("b");
                            return prev + ":" + b.value() + ":" + len + ":" + old + ":" + nb.item();
                        }
                    }
                    """;
            CompileResult res = compile("test.Boxes2", src);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());

            try (URLClassLoader loader = new URLClassLoader(new URL[] {res.classOutputDir().toUri().toURL()},
                    getClass().getClassLoader())) {
                Class<?> boxes = loader.loadClass("test.Boxes2");
                assertEquals("hi:hello:6:a:b", boxes.getMethod("runDemo").invoke(null));
            }
        }

        @Test
        void simpleConfigInstanceMethodsAndObjectOverrides() throws Exception {
            String src = """
                    package test;
                    import static test.SjcCfgHolder.*;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleConfig;

                    public class CfgHolder {
                        @SimpleConfig
                        public interface IEndpointRO {
                            String host();
                            default int port() { return 80; }

                            @InstanceMethod
                            static String format(Endpoint self, String scheme) {
                                return scheme + "://" + self.host() + ":" + self.port();
                            }

                            @InstanceMethod
                            static String toString(Endpoint self) {
                                return "EP[" + self.host() + "]";
                            }

                            @InstanceMethod
                            static boolean equals(Endpoint self, Object o) {
                                return o instanceof Endpoint && self.host().equals(((Endpoint) o).host());
                            }

                            @InstanceMethod
                            static int hashCode(Endpoint self) {
                                return self.host().hashCode();
                            }
                        }

                        public static String runDemo() {
                            Endpoint e1 = Endpoint.builder().host("a.local").port(8080).done();
                            Endpoint e2 = Endpoint.builder().host("a.local").port(9090).done();
                            return e1.format("https") + "|" + e1.toString() + "|" + e1.equals(e2)
                                    + "|" + (e1.hashCode() == e2.hashCode());
                        }
                    }
                    """;
            CompileResult res = compile("test.CfgHolder", src);
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());

            try (URLClassLoader loader = new URLClassLoader(new URL[] {res.classOutputDir().toUri().toURL()},
                    getClass().getClassLoader())) {
                Class<?> holder = loader.loadClass("test.CfgHolder");
                assertEquals("https://a.local:8080|EP[a.local]|true|true", holder.getMethod("runDemo").invoke(null));
            }
        }

        @Test
        void generatedCodeCompilesCleanlyUnderRelease8StrictLint() throws IOException {
            String src = """
                    package test;
                    import static test.SjcStrict8.*;
                    import java.util.function.Function;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;

                    public class Strict8 {
                        @SimpleRecord
                        public interface IBoxRO<T> {
                            T value();

                            @InstanceMethod
                            static <T, R> R map(Box<T> self, Function<T, R> fn) {
                                return fn.apply(self.value);
                            }

                            @InstanceMethod
                            static <T> String joinTags(Box<T> self, String... tags) {
                                return self.value + ":" + tags.length;
                            }
                        }
                    }
                    """;
            CompileResult res = compile("test.Strict8", src,
                    List.of("--release", "8", "-Xlint:all,-options,-path,-processing", "-Werror"));
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages() + " Warnings: " + res.warningMessages());
        }

        @Test
        void rejectsNonStaticAndPrivateAndZeroParamAndWrongSelf() throws IOException {
            String nonStatic = """
                    package test;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;
                    public class Bad1 {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                            @InstanceMethod
                            default void nope(ICellRO self) {}
                        }
                    }
                    """;
            CompileResult r1 = compile("test.Bad1", nonStatic);
            assertFalse(r1.success());
            assertTrue(r1.hasErrorContaining("must be static"), r1.errorMessages().toString());

            String privateMethod = """
                    package test;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;
                    public class Bad2 {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                            @InstanceMethod
                            static private void nope(Object self) {}
                        }
                    }
                    """;
            CompileResult r2 = compile("test.Bad2", privateMethod);
            assertFalse(r2.success());
            assertTrue(r2.hasErrorContaining("must not be private"), r2.errorMessages().toString());

            String zeroParams = """
                    package test;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;
                    public class Bad3 {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                            @InstanceMethod
                            static void nope() {}
                        }
                    }
                    """;
            CompileResult r3 = compile("test.Bad3", zeroParams);
            assertFalse(r3.success());
            assertTrue(r3.hasErrorContaining("at least 1 parameter"), r3.errorMessages().toString());

            String wrongSelf = """
                    package test;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;
                    public class Bad4 {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                            @InstanceMethod
                            static void nope(ICellRO self) {}
                        }
                    }
                    """;
            CompileResult r4 = compile("test.Bad4", wrongSelf);
            assertFalse(r4.success());
            assertTrue(r4.hasErrorContaining("first parameter must be Cell"), r4.errorMessages().toString());
        }

        @Test
        void rejectsConflictingAnnotationsDuplicateAndMemberCollisions() throws IOException {
            String conflictAnn = """
                    package test;
                    import static test.SjcBadConf.*;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.PostBuild;
                    import me.mywiki.configurator.SimpleRecord;
                    public class BadConf {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                            @InstanceMethod
                            @PostBuild
                            static void both(Cell self) {}
                        }
                    }
                    """;
            CompileResult r1 = compile("test.BadConf", conflictAnn);
            assertFalse(r1.success());
            assertTrue(r1.hasErrorContaining("cannot be combined with @PostBuild"), r1.errorMessages().toString());

            String getterCollision = """
                    package test;
                    import static test.SjcBadCol.*;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;
                    public class BadCol {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                            @InstanceMethod
                            static int x(Cell self) { return 0; }
                            @InstanceMethod
                            static void setX(Cell self, int v) {}
                        }
                    }
                    """;
            CompileResult r2 = compile("test.BadCol", getterCollision);
            assertFalse(r2.success());
            assertTrue(r2.hasErrorContaining("collides with property getter 'x()'"), r2.errorMessages().toString());
            assertTrue(r2.hasErrorContaining("collides with generated setter 'setX(int)'"), r2.errorMessages().toString());

            String duplicate = """
                    package test;
                    import static test.SjcBadDup.*;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;
                    public class BadDup {
                        interface IBase {
                            @InstanceMethod
                            static void ping(Cell self) {}
                        }
                        @SimpleRecord
                        public interface ICellRO extends IBase {
                            int x();
                            @InstanceMethod
                            static void ping(Cell self) {}
                        }
                    }
                    """;
            CompileResult r3 = compile("test.BadDup", duplicate);
            assertFalse(r3.success());
            assertTrue(r3.hasErrorContaining("Duplicate @InstanceMethod signature 'ping()'"), r3.errorMessages().toString());

            String badToStringRet = """
                    package test;
                    import static test.SjcBadObj.*;
                    import me.mywiki.configurator.InstanceMethod;
                    import me.mywiki.configurator.SimpleRecord;
                    public class BadObj {
                        @SimpleRecord
                        public interface ICellRO {
                            int x();
                            @InstanceMethod
                            static int toString(Cell self) { return 1; }
                            @InstanceMethod
                            static boolean hashCode(Cell self) { return true; }
                            @InstanceMethod
                            static int equals(Cell self, Object o) { return 0; }
                        }
                    }
                    """;
            CompileResult r4 = compile("test.BadObj", badToStringRet);
            assertFalse(r4.success());
            assertTrue(r4.hasErrorContaining("must return java.lang.String"), r4.errorMessages().toString());
            assertTrue(r4.hasErrorContaining("must return int"), r4.errorMessages().toString());
            assertTrue(r4.hasErrorContaining("must return boolean"), r4.errorMessages().toString());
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
