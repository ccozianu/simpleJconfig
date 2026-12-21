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

class SimpleConfigProcessorTest {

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
            task.setProcessors(List.of(new SimpleConfigProcessor()));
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
        CompileResult res = compile("test.NotAnInterface", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public class NotAnInterface {}
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("only be applied to interfaces"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsPrivateInterface() throws IOException {
        CompileResult res = compile("test.OuterPrivate", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                public class OuterPrivate {
                    @SimpleConfig
                    private interface SecretConfig {
                        String host();
                    }
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("must not be private"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsGetterWithParameters() throws IOException {
        CompileResult res = compile("test.BadGetter", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public interface BadGetter {
                    String host(int index);
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("must take 0 parameters"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsVoidGetter() throws IOException {
        CompileResult res = compile("test.VoidGetter", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public interface VoidGetter {
                    void nothing();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("must not return void"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsDefaultsToStringOnIntGetter() throws IOException {
        CompileResult res = compile("test.BadDefaultStr", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
                @SimpleConfig
                public interface BadDefaultStr {
                    @DefaultsToString(val = "oops")
                    int port();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("@DefaultsToString requires String getter"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsDefaultsToIntegerOnStringGetter() throws IOException {
        CompileResult res = compile("test.BadDefaultInt", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                @SimpleConfig
                public interface BadDefaultInt {
                    @DefaultsToInteger(val = 42)
                    String host();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("@DefaultsToInteger requires int or Integer getter"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsMultipleDefaultAnnotations() throws IOException {
        CompileResult res = compile("test.MultipleDefaults", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                @SimpleConfig
                public interface MultipleDefaults {
                    @DefaultsToString(val = "a")
                    @DefaultsToInteger(val = 1)
                    String host();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("at most one @DefaultsTo*"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsDefaultMethodCombinedWithAnnotation() throws IOException {
        CompileResult res = compile("test.DefaultConflict", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                @SimpleConfig
                public interface DefaultConflict {
                    @DefaultsToInteger(val = 80)
                    default int port() { return 443; }
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("cannot combine a default method body"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsDerivedOnAbstractMethod() throws IOException {
        CompileResult res = compile("test.BadDerived", """
                package test;
                import me.mywiki.configurator.Derived;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public interface BadDerived {
                    @Derived
                    String computed();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("@Derived can only be applied to default methods"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsIncompatibleTransformBy() throws IOException {
        CompileResult res = compile("test.BadTransform", """
                package test;
                import java.util.function.Function;
                import me.mywiki.configurator.SimpleConfig;
                import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
                @SimpleConfig
                public interface BadTransform {
                    class IntDouble implements Function<Integer, Integer> {
                        public Integer apply(Integer x) { return x * 2; }
                    }
                    @TransformBy(_fun = IntDouble.class)
                    String name();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("does not accept property type"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsPairedMissingSetter() throws IOException {
        CompileResult res = compile("test.PairedMissing", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig(builder = PairedMissing.Builder.class)
                public interface PairedMissing {
                    String host();
                    int port();
                    interface Builder {
                        Builder host(String v);
                        PairedMissing done();
                    }
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("missing setter for property 'port'"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsPairedMismatchedSetterType() throws IOException {
        CompileResult res = compile("test.PairedMismatch", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig(builder = PairedMismatch.Builder.class)
                public interface PairedMismatch {
                    String host();
                    interface Builder {
                        Builder host(int v);
                        PairedMismatch done();
                    }
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("builder setter type (int) must match config getter type (java.lang.String)"),
                () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsPairedMissingDone() throws IOException {
        CompileResult res = compile("test.PairedNoDone", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig(builder = PairedNoDone.Builder.class)
                public interface PairedNoDone {
                    String host();
                    interface Builder {
                        Builder host(String v);
                    }
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("must declare test.PairedNoDone done()"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsInvalidCustomBuilderName() throws IOException {
        CompileResult res = compile("test.BadBuilderName", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig(builderName = "class")
                public interface BadBuilderName {
                    String host();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("not a valid Java identifier"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void compilesSingleInterfaceWithForwardCloneBuilder() throws IOException {
        CompileResult res = compile("test.ForwardClone", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public interface ForwardClone {
                    String host();
                    default int port() { return 5432; }
                    ForwardCloneBuilder cloneBuilder();
                }
                """);
        assertTrue(res.success(), () -> "Unexpected errors: " + res.errorMessages());
    }

    @Test
    void allowsOverloadedDefaultHelperOnPairedBuilder() throws IOException {
        CompileResult res = compile("test.OverloadedBuilderHelper", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig(builder = OverloadedBuilderHelper.Builder.class)
                public interface OverloadedBuilderHelper {
                    int port();
                    interface Builder {
                        Builder port(int v);
                        default Builder port(String s) { return port(Integer.parseInt(s)); }
                        OverloadedBuilderHelper done();
                    }
                }
                """);
        assertTrue(res.success(), () -> "Unexpected errors: " + res.errorMessages());
    }

    @Test
    void rejectsMismatchedGenericBoundsInPairedModeWithoutCrashing() throws IOException {
        CompileResult res = compile("test.MismatchedBounds", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig(builder = MismatchedBounds.Builder.class)
                public interface MismatchedBounds<T> {
                    T value();
                    interface Builder<T extends Number> {
                        Builder<T> value(T v);
                        MismatchedBounds<T> done();
                    }
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("type parameter bounds are incompatible"), () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsWrongGenericArgOnSingleModeCloneBuilder() throws IOException {
        CompileResult res = compile("test.WrongCloneArg", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public interface WrongCloneArg<T> {
                    T value();
                    WrongCloneArgBuilder<Integer> cloneBuilder();
                }
                """);
        assertFalse(res.success());
        assertTrue(res.hasErrorContaining("cloneBuilder() in single-interface mode must return WrongCloneArgBuilder<T>"),
                () -> "Errors: " + res.errorMessages());
    }

    @Test
    void rejectsReservedPropertyNames() throws IOException {
        CompileResult r1 = compile("test.ReservedDone", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public interface ReservedDone {
                    String done();
                }
                """);
        assertFalse(r1.success());
        assertTrue(r1.hasErrorContaining("reserved"), () -> "Errors: " + r1.errorMessages());

        CompileResult r2 = compile("test.ReservedFactory", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                @SimpleConfig
                public interface ReservedFactory {
                    String __newBuilder();
                }
                """);
        assertFalse(r2.success());
        assertTrue(r2.hasErrorContaining("reserved"), () -> "Errors: " + r2.errorMessages());
    }

    @Test
    void defersMultiRoundResolutionToNextRound() throws IOException {
        CompileResult res = compile("test.MultiRoundBundle", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                public class MultiRoundBundle {
                    @SimpleConfig(builderName = "ChildCfgBuilder")
                    public interface ChildCfg {
                        String id();
                    }

                    @SimpleConfig(builderName = "ParentCfgBuilder")
                    public interface ParentCfg {
                        ChildCfgBuilder childTemplate();
                    }
                }
                """);
        assertTrue(res.success(), () -> "Unexpected errors: " + res.errorMessages());
    }

    @Test
    void formatsEnclosingGenericInnerTypeCorrectly() throws IOException {
        CompileResult res = compile("test.OuterGenericHolder", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                public class OuterGenericHolder<T> {
                    public class Inner {
                        public T item;
                    }

                    @SimpleConfig
                    public interface UsesInner {
                        OuterGenericHolder<String>.Inner inner();
                    }
                }
                """);
        assertTrue(res.success(), () -> "Unexpected errors: " + res.errorMessages());
    }

    @Test
    void generatedCodeCompilesCleanlyUnderRelease8() throws IOException {
        CompileResult res = compile("test.Java8TargetConfig", """
                package test;
                import me.mywiki.configurator.SimpleConfig;
                import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                @SimpleConfig
                public interface Java8TargetConfig {
                    String host();
                    @DefaultsToInteger(val = 8080)
                    int port();
                    default String url() { return "http://" + host() + ":" + port(); }
                    Java8TargetConfigBuilder cloneBuilder();
                }
                """, List.of("--release", "8"));
        assertTrue(res.success(), () -> "Unexpected --release 8 errors: " + res.errorMessages());
    }
}
