package me.mywiki.configurator.processor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import me.mywiki.configurator.processor.CompilerTestHarness.CompileResult;
import me.mywiki.configurator.processor.CompilerTestHarness.CompilerBackend;

class SimpleConfigProcessorTest {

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
        void supportsAndValidatesDefaultsToBoolean() throws IOException {
            CompileResult bad = compile("test.BadDefaultBool", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToBoolean;
                    @SimpleConfig
                    public interface BadDefaultBool {
                        @DefaultsToBoolean(val = true)
                        String enabled();
                    }
                    """);
            assertFalse(bad.success());
            assertTrue(bad.hasErrorContaining("@DefaultsToBoolean requires boolean or Boolean getter"),
                    () -> "Errors: " + bad.errorMessages());

            CompileResult okPaired = compile("test.BoolPairedCfg", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToBoolean;
                    @SimpleConfig(builder = BoolPairedCfg.Builder.class)
                    public interface BoolPairedCfg {
                        @DefaultsToBoolean(val = true) boolean enabled();
                        @DefaultsToBoolean(val = false) Boolean verbose();
                        interface Builder {
                            Builder enabled(boolean v);
                            Builder verbose(Boolean v);
                            BoolPairedCfg done();
                        }
                    }
                    """);
            assertTrue(okPaired.success(), () -> "Errors: " + okPaired.errorMessages());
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
            CompileResult res = compile("test.IForwardClone", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import static test.SjcIForwardClone.*;
                    @SimpleConfig
                    public interface IForwardClone {
                        String host();
                        default int port() { return 5432; }
                        ForwardClone.Builder cloneBuilder();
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
            CompileResult res = compile("test.IWrongCloneArg", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import static test.SjcIWrongCloneArg.*;
                    @SimpleConfig
                    public interface IWrongCloneArg<T> {
                        T value();
                        WrongCloneArg.Builder<Integer> cloneBuilder();
                    }
                    """);
            assertFalse(res.success());
            if (backend() == CompilerBackend.JAVAC) {
                assertTrue(res.hasErrorContaining("cloneBuilder() in single-interface mode must return WrongCloneArg.Builder<T>"),
                        () -> "Errors: " + res.errorMessages());
            }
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
        void resolvesIntraUnitSiblingReferencesInSingleRound() throws IOException {
            CompileResult res = compile("test.MultiRoundBundle", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import static test.SjcMultiRoundBundle.*;
                    public class MultiRoundBundle {
                        @SimpleConfig
                        public interface IChildCfg {
                            String id();
                        }

                        @SimpleConfig
                        public interface IParentCfg {
                            ChildCfg child();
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
            CompileResult res = compile("test.IJava8TargetConfig", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                    import static test.SjcIJava8TargetConfig.*;
                    @SimpleConfig
                    public interface IJava8TargetConfig {
                        String host();
                        @DefaultsToInteger(val = 8080)
                        int port();
                        default String url() { return "http://" + host() + ":" + port(); }
                        Java8TargetConfig.Builder cloneBuilder();
                    }
                    """, List.of("--release", "8"));
            assertTrue(res.success(), () -> "Unexpected --release 8 errors: " + res.errorMessages());
        }

        @Test
        void coversAllPrimitivesArraysGenericsWildcardsDefaultsTransformsAndInheritance() throws IOException {
            CompileResult res = compile("test.KitchenSinkConfig", """
                    package test;
                    import java.util.ArrayList;
                    import java.util.List;
                    import java.util.function.Function;
                    import me.mywiki.configurator.Derived;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
                    import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
                    import me.mywiki.configurator.SimpleConfig;
                    import static test.SjcKitchenSinkConfig.*;

                    public class KitchenSinkConfig {
                        public static class BaseFn implements Function<Object, Object> {
                            public BaseFn() {}
                            @Override public Object apply(Object o) { return o; }
                        }
                        public static class WildcardFn implements Function<CharSequence, String> {
                            public WildcardFn() {}
                            @Override public String apply(CharSequence cs) { return cs == null ? null : cs.toString().trim(); }
                        }
                        public static class IntFn implements Function<Integer, Integer> {
                            public IntFn() {}
                            @Override public Integer apply(Integer i) { return i + 1; }
                        }

                        public interface BaseA {
                            boolean flag();
                            byte b();
                            short s();
                            char c();
                        }
                        public interface BaseB extends BaseA {
                            long l();
                            float f();
                            double d();
                        }

                        @SimpleConfig
                        public interface FullCfg<A, B extends Number & Comparable<B>> extends BaseA, BaseB {
                            A first();
                            B second();
                            int[] primArr();
                            String[][] objArr();
                            List<? extends Number> extWild();
                            List<? super Integer> supWild();
                            List<?> unboundedWild();

                            @DefaultsToString(val = "a\\\\b\\"c\\nd\\re\\tf\\bg\\f\\u0001")
                            String escaped();

                            @DefaultsToInteger(val = 42)
                            Integer boxedInt();

                            @DefaultsToClass(val = ArrayList.class)
                            List<String> items();

                            @TransformBy(_fun = BaseFn.class)
                            String rawTransformed();

                            @TransformBy(_fun = WildcardFn.class)
                            String typedTransformed();

                            @TransformBy(_fun = IntFn.class)
                            int boxedTransformed();

                            @TransformBy(_fun = BaseFn.class)
                            long primObjectCast();

                            @Derived
                            default String label() { return escaped() + ":" + boxedInt(); }

                            default String helper(int x, String y) { return y + x; }
                            default FullCfg<A, B> from(FullCfg<A, B> other) { return other; }
                            String builder();
                            String create();

                            @Override String toString();
                            @Override int hashCode();
                            @Override boolean equals(Object o);

                            FullCfgImpl.Builder<A, B> cloneBuilder();
                        }

                        @SimpleConfig
                        public interface EmptyCfg {
                        }
                    }
                    """, List.of("-Xlint:all,-options,-path,-processing", "-Werror"));
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
        }

        @Test
        void coversPairedModeValidationErrors() throws IOException {
            CompileResult combo = compile("test.ComboErr", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class ComboErr {
                        public interface B { C done(); }
                        @SimpleConfig(builder = B.class, builderName = "CustomB")
                        public interface C {}
                    }
                    """);
            assertFalse(combo.success());
            assertTrue(combo.hasErrorContaining("cannot be combined"), () -> "Errors: " + combo.errorMessages());

            CompileResult notIface = compile("test.NotIfaceB", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class NotIfaceB {
                        public static class B {}
                        @SimpleConfig(builder = B.class)
                        public interface C {}
                    }
                    """);
            assertFalse(notIface.success());
            assertTrue(notIface.hasErrorContaining("must be an interface"), () -> "Errors: " + notIface.errorMessages());

            CompileResult privBuilder = compile("test.PrivB", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class PrivB {
                        private interface B { C done(); }
                        @SimpleConfig(builder = B.class)
                        public interface C {}
                    }
                    """);
            assertFalse(privBuilder.success());
            assertTrue(privBuilder.hasErrorContaining("must not be private"), () -> "Errors: " + privBuilder.errorMessages());

            CompileResult tpMismatch = compile("test.TpMismatch", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class TpMismatch {
                        public interface B { C<?> done(); }
                        @SimpleConfig(builder = B.class)
                        public interface C<T> { T v(); }
                    }
                    """);
            assertFalse(tpMismatch.success());
            assertTrue(tpMismatch.hasErrorContaining("same number of type parameters"), () -> "Errors: " + tpMismatch.errorMessages());

            CompileResult badMethods = compile("test.BadBuilderMethods", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class BadBuilderMethods {
                        public interface B {
                            B a(String x, String y);
                            String b(String x);
                            B extra(String x);
                            String done(int bogus);
                            default void helper() {}
                            @Override String toString();
                        }
                        @SimpleConfig(builder = B.class)
                        public interface C {
                            String a();
                            String b();
                            String missing();
                        }
                    }
                    """);
            assertFalse(badMethods.success());
            assertTrue(badMethods.hasErrorContaining("must take exactly 1 parameter"), () -> "Errors: " + badMethods.errorMessages());
            assertTrue(badMethods.hasErrorContaining("Builder setter 'b' must return"), () -> "Errors: " + badMethods.errorMessages());
            assertTrue(badMethods.hasErrorContaining("has no matching property"), () -> "Errors: " + badMethods.errorMessages());
            assertTrue(badMethods.hasErrorContaining("Builder done() must take 0 parameters"), () -> "Errors: " + badMethods.errorMessages());
            assertTrue(badMethods.hasErrorContaining("Builder done() must return"), () -> "Errors: " + badMethods.errorMessages());
            assertTrue(badMethods.hasErrorContaining("missing setter for property 'missing'"), () -> "Errors: " + badMethods.errorMessages());

            CompileResult badPairedClone = compile("test.BadPairedClone", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class BadPairedClone {
                        public interface B { B a(String x); C done(); }
                        @SimpleConfig(builder = B.class)
                        public interface C {
                            String a();
                            String cloneBuilder();
                        }
                    }
                    """);
            assertFalse(badPairedClone.success());
            assertTrue(badPairedClone.hasErrorContaining("cloneBuilder() must return"), () -> "Errors: " + badPairedClone.errorMessages());

            CompileResult missingDone = compile("test.MissingDone", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class MissingDone {
                        public interface B { B a(String x); }
                        @SimpleConfig(builder = B.class)
                        public interface C { String a(); }
                    }
                    """);
            assertFalse(missingDone.success());
            assertTrue(missingDone.hasErrorContaining("must declare"), () -> "Errors: " + missingDone.errorMessages());
        }

        @Test
        void coversDefaultsAndTransformValidationErrors() throws IOException {
            CompileResult badDefaults = compile("test.BadDefaults", """
                    package test;
                    import java.util.List;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
                    import me.mywiki.configurator.SimpleConfig;

                    public class BadDefaults {
                        public abstract static class AbsList {}
                        public static class NoNoArg { public NoNoArg(int x) {} }
                        public class NonStaticInner { public NonStaticInner() {} }
                        public static class WrongGeneric<A, B> {}

                        @SimpleConfig
                        public interface C {
                            @DefaultsToClass(val = AbsList.class) AbsList a();
                            @DefaultsToClass(val = NoNoArg.class) NoNoArg b();
                            @DefaultsToClass(val = NonStaticInner.class) NonStaticInner c();
                            @DefaultsToClass(val = String.class) Integer d();
                            @DefaultsToClass(val = WrongGeneric.class) List<String> e();
                            @DefaultsToClass(val = WrongGeneric.class) String f();
                            @DefaultsToString(val = "x") @DefaultsToInteger(val = 1) String g();
                            @DefaultsToString(val = "x") default String h() { return "y"; }
                        }
                    }
                    """);
            assertFalse(badDefaults.success());
            assertTrue(badDefaults.hasErrorContaining("must be a concrete class"), () -> "Errors: " + badDefaults.errorMessages());
            assertTrue(badDefaults.hasErrorContaining("accessible no-arg constructor"), () -> "Errors: " + badDefaults.errorMessages());
            assertTrue(badDefaults.hasErrorContaining("not safely assignable"), () -> "Errors: " + badDefaults.errorMessages());
            assertTrue(badDefaults.hasErrorContaining("at most one @DefaultsTo*"), () -> "Errors: " + badDefaults.errorMessages());
            assertTrue(badDefaults.hasErrorContaining("cannot combine a default method"), () -> "Errors: " + badDefaults.errorMessages());

            CompileResult badTransforms = compile("test.BadTransforms", """
                    package test;
                    import java.util.function.Function;
                    import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
                    import me.mywiki.configurator.SimpleConfig;

                    public class BadTransforms {
                        public abstract static class AbsFn implements Function<String, String> {}
                        public static class GenericFn<T> implements Function<T, T> {
                            public GenericFn() {}
                            @Override public T apply(T t) { return t; }
                        }
                        public static class PrivateCtorFn implements Function<String, String> {
                            private PrivateCtorFn() {}
                            @Override public String apply(String s) { return s; }
                        }
                        public static class WrongInFn implements Function<Integer, String> {
                            public WrongInFn() {}
                            @Override public String apply(Integer i) { return String.valueOf(i); }
                        }
                        public static class WrongOutFn implements Function<String, Integer> {
                            public WrongOutFn() {}
                            @Override public Integer apply(String s) { return 0; }
                        }

                        @SimpleConfig
                        public interface C {
                            @TransformBy(_fun = AbsFn.class) String a();
                            @TransformBy(_fun = PrivateCtorFn.class) String c();
                            @TransformBy(_fun = WrongInFn.class) String d();
                            @TransformBy(_fun = WrongOutFn.class) String e();
                        }
                    }
                    """);
            assertFalse(badTransforms.success());
            assertTrue(badTransforms.hasErrorContaining("must be a concrete class"), () -> "Errors: " + badTransforms.errorMessages());
            assertTrue(badTransforms.hasErrorContaining("accessible no-arg constructor"), () -> "Errors: " + badTransforms.errorMessages());
            assertTrue(badTransforms.hasErrorContaining("does not accept property type"), () -> "Errors: " + badTransforms.errorMessages());
            assertTrue(badTransforms.hasErrorContaining("is not assignable to property type"), () -> "Errors: " + badTransforms.errorMessages());
        }

        @Test
        void coversUnresolvedTypesAndCloneParamErrors() throws IOException {
            CompileResult unresolved = compile("test.UnresolvedCfg", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    @SimpleConfig
                    public interface UnresolvedCfg extends MissingSuper {
                        MissingType prop();
                    }
                    """);
            assertFalse(unresolved.success());
            assertTrue(unresolved.hasErrorContaining("Unresolved superinterface"), () -> "Errors: " + unresolved.errorMessages());

            CompileResult badClone = compile("test.IBadCloneParam", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    import static test.SjcIBadCloneParam.*;
                    @SimpleConfig
                    public interface IBadCloneParam {
                        String a();
                        BadCloneParam.Builder cloneBuilder(int bad);
                    }
                    """);
            assertFalse(badClone.success());
            assertTrue(badClone.hasErrorContaining("cloneBuilder() must take 0 parameters"), () -> "Errors: " + badClone.errorMessages());
        }

        @Test
        void conventionInterfacesGenerateCleanReadonlyClassWithNestedBuilder() throws IOException {
            CompileResult res = compile("test.Day07DataStructures", """
                    package test;
                    import java.util.HashMap;
                    import java.util.Map;
                    import me.mywiki.configurator.Derived;
                    import me.mywiki.configurator.Nullable;
                    import me.mywiki.configurator.PostBuild;
                    import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
                    import me.mywiki.configurator.SimpleConfig;
                    import static test.SjcDay07DataStructures.*;

                    public class Day07DataStructures {
                        @SimpleConfig
                        public interface ISolvingContextRO {
                            @DefaultsToClass(val = HashMap.class)
                            Map<String, String> allCells();
                            @Nullable String target();
                            int maxSteps();

                            @Derived
                            default boolean isDone() { return target() != null; }

                            @PostBuild
                            static void init(SolvingContext.Builder b) {
                                if (!b.isMaxStepsSet()) {
                                    b.maxSteps(100);
                                }
                            }

                            @PostBuild
                            default void validate() {
                                if (maxSteps() <= 0) {
                                    throw new IllegalArgumentException("maxSteps <= 0");
                                }
                            }
                        }

                        @SimpleConfig
                        public interface IGridOptions {
                            int width();
                            int height();
                        }

                        public static SolvingContext sample() {
                            SolvingContext ctx = SolvingContext.builder().target("SHOVEL").done();
                            GridOptions opts = GridOptions.builder().width(10).height(20).done();
                            if (opts.width() < 0) throw new AssertionError();
                            return ctx.cloneBuilder().maxSteps(200).done();
                        }

                        public interface PairedCtxBuilder {
                            PairedCtxBuilder host(String h);
                            PairedCtxBuilder port(int p);
                            PairedCtxBuilder url(String u);
                            PairedCtxBuilder note(String n);
                            IPairedCtxRO done();
                        }

                        @SimpleConfig(builder = PairedCtxBuilder.class)
                        public interface IPairedCtxRO {
                            String host();
                            default int port() { return 8443; }
                            default String url() { return host() + ":" + port(); }
                            @Nullable String note();
                            PairedCtxBuilder cloneBuilder();

                            @PostBuild
                            static void init(PairedCtxBuilder b) {}
                        }
                    }
                    """, List.of("-Xlint:all,-options,-path,-processing", "-Werror"));
            assertTrue(res.success(), () -> "Errors: " + res.errorMessages());
        }

        @Test
        void rejectsInvalidConfigCustomNameNullableAndPostBuild() throws IOException {
            CompileResult badName = compile("test.BadCustomCfgName", """
                    package test;
                    import me.mywiki.configurator.SimpleConfig;
                    public class BadCustomCfgName {
                        @SimpleConfig(name = "class")
                        public interface A { int x(); }

                        @SimpleConfig(name = "Colliding")
                        public interface Colliding { int x(); }

                        @SimpleConfig(name = "Same", builderName = "Same")
                        public interface B { int x(); }
                    }
                    """);
            assertFalse(badName.success());
            assertTrue(badName.hasErrorContaining("not a valid Java identifier"), () -> "Errors: " + badName.errorMessages());
            assertTrue(badName.hasErrorContaining("collides with the interface name"), () -> "Errors: " + badName.errorMessages());
            assertTrue(badName.hasErrorContaining("must differ"), () -> "Errors: " + badName.errorMessages());

            CompileResult badNullAndHooks = compile("test.IBadCfgHooksRO", """
                    package test;
                    import me.mywiki.configurator.Nullable;
                    import me.mywiki.configurator.PostBuild;
                    import me.mywiki.configurator.SimpleConfig;
                    import static test.SjcIBadCfgHooksRO.*;

                    @SimpleConfig
                    public interface IBadCfgHooksRO {
                        @Nullable int prim();

                        @PostBuild
                        static void wrongTarget(BadCfgHooks self) {}

                        @PostBuild
                        static void zeroArgs() {}

                        @PostBuild
                        default int nonVoid() { return 0; }

                        @PostBuild
                        default void defaultWithArg(BadCfgHooks.Builder b) {}

                        @PostBuild
                        private static void priv(BadCfgHooks.Builder b) {}

                        @PostBuild
                        void abs();
                    }
                    """);
            assertFalse(badNullAndHooks.success());
            assertTrue(badNullAndHooks.hasErrorContaining("@Nullable cannot be applied to primitive"),
                    () -> "Errors: " + badNullAndHooks.errorMessages());
            assertTrue(badNullAndHooks.hasErrorContaining("parameter must be BadCfgHooks.Builder"),
                    () -> "Errors: " + badNullAndHooks.errorMessages());
            assertTrue(badNullAndHooks.hasErrorContaining("must take 1 parameter"),
                    () -> "Errors: " + badNullAndHooks.errorMessages());
            assertTrue(badNullAndHooks.hasErrorContaining("must return void"),
                    () -> "Errors: " + badNullAndHooks.errorMessages());
            assertTrue(badNullAndHooks.hasErrorContaining("must take 0 parameters"),
                    () -> "Errors: " + badNullAndHooks.errorMessages());
            assertTrue(badNullAndHooks.hasErrorContaining("must not be private"),
                    () -> "Errors: " + badNullAndHooks.errorMessages());
            assertTrue(badNullAndHooks.hasErrorContaining("must be either static"),
                    () -> "Errors: " + badNullAndHooks.errorMessages());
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
