package me.mywiki.configurator.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.junit.Test;

import me.mywiki.configurator.Configurator;
import me.mywiki.configurator.ReflectiveConfigurator;
import me.mywiki.configurator.ToStringSupport;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToBoolean;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
import me.mywiki.configurator.SimpleConfig;

/**
 * Additional unit tests for {@link Configurator} and {@link ReflectiveConfigurator}
 * covering fast-path binding, fallback, proxy Object methods, and validation errors.
 */
public class ConfiguratorAndReflectiveEdgeTests {

    // 1. Public @SimpleConfig paired with a hand-written simulated *Impl class to test Configurator public fast-path
    @SimpleConfig(builder = PublicFastBuilder.class)
    public interface PublicFastConfig {
        String name();
    }

    public interface PublicFastBuilder {
        PublicFastBuilder name(String v);
        PublicFastConfig done();
    }

    // 1b. I<Name>RO convention on @SimpleConfig resolved by Configurator to <Name> without Outer_ or Impl
    @SimpleConfig(builder = FastConventionBuilder.class)
    public interface IFastConventionRO {
        String title();
    }

    public interface FastConventionBuilder {
        FastConventionBuilder title(String v);
        IFastConventionRO done();
    }

    // 1c. Explicit @SimpleConfig(name = ...) resolved by Configurator
    @SimpleConfig(name = "ExplicitCustomFast", builder = ExplicitFastBuilder.class)
    public interface AnyConfigName {
        String code();
    }

    public interface ExplicitFastBuilder {
        ExplicitFastBuilder code(String v);
        AnyConfigName done();
    }

    // 1d. Doubly-nested @SimpleConfig resolved by Configurator to Sjc...$SjcNestedGroup$DeepFast
    public static final class NestedGroup {
        @SimpleConfig(builder = DeepFastBuilder.class)
        public interface IDeepFast {
            int depth();
        }

        public interface DeepFastBuilder {
            DeepFastBuilder depth(int v);
            IDeepFast done();
        }
    }

    // 2. Package-private @SimpleConfig paired with a simulated *Impl class to test Configurator non-public path
    @SimpleConfig(builder = PkgFastBuilder.class)
    interface PkgFastConfig {
        int count();
    }

    interface PkgFastBuilder {
        PkgFastBuilder count(int v);
        PkgFastConfig done();
    }

    // 2b. Public @SimpleConfig paired with a package-private builder interface (exercises return-type visibility check)
    @SimpleConfig(builder = PkgOnlyBuilderForPublicCfg.class)
    public interface IPublicCfgPkgBuilderRO {
        int port();
    }

    interface PkgOnlyBuilderForPublicCfg {
        PkgOnlyBuilderForPublicCfg port(int v);
        IPublicCfgPkgBuilderRO done();
    }

    // 3. @SimpleConfig whose *Impl class does not exist (falls back cleanly to ReflectiveConfigurator)
    @SimpleConfig(builder = MissingImplBuilder.class)
    public interface MissingImplConfig {
        String host();
    }

    public interface MissingImplBuilder {
        MissingImplBuilder host(String h);
        MissingImplConfig done();
    }

    // 4. @SimpleConfig whose *Impl class exists but lacks __newBuilder() (throws IllegalStateException)
    @SimpleConfig(builder = BrokenImplBuilder.class)
    public interface BrokenImplConfig {
        String host();
    }

    public interface BrokenImplBuilder {
        BrokenImplBuilder host(String h);
        BrokenImplConfig done();
    }

    public interface UnrelatedBuilder {
        UnrelatedBuilder x(String s);
        Object done();
    }

    // 5. Config exercising @DefaultsToClass, @DefaultsToString, @DefaultsToInteger, @TransformBy, and Object methods
    public static class TrimFn implements Function<String, String> {
        public TrimFn() {}

        @Override
        public String apply(String s) {
            return s == null ? null : s.trim();
        }
    }

    public interface RichReflectiveConfig {
        @DefaultsToString(val = "hi")
        String greeting();

        @DefaultsToInteger(val = 7)
        int num();

        @DefaultsToClass(val = ArrayList.class)
        List<String> items();

        @TransformBy(_fun = TrimFn.class)
        String tag();

        static String helperStatic() {
            return "static";
        }
    }

    public interface RichReflectiveBuilder {
        RichReflectiveBuilder greeting(String v);
        RichReflectiveBuilder num(int v);
        RichReflectiveBuilder items(List<String> v);
        RichReflectiveBuilder tag(String v);
        RichReflectiveConfig done();
    }

    public interface OtherIdenticalConfig {
        String greeting();
        int num();
        List<String> items();
        String tag();
    }

    public interface OtherIdenticalBuilder {
        OtherIdenticalBuilder greeting(String v);
        OtherIdenticalBuilder num(int v);
        OtherIdenticalBuilder items(List<String> v);
        OtherIdenticalBuilder tag(String v);
        OtherIdenticalConfig done();
    }

    public interface NoDoneBuilder {
        NoDoneBuilder greeting(String v);
    }

    public interface WrongDoneReturnBuilder {
        WrongDoneReturnBuilder greeting(String v);
        String done();
    }

    public interface BadGetterParamConfig {
        String prop(int bad);
    }

    public interface BadGetterParamBuilder {
        BadGetterParamBuilder prop(String v);
        BadGetterParamConfig done();
    }

    public interface BadBuilderSetterArity {
        BadBuilderSetterArity greeting(String a, String b);
        RichReflectiveConfig done();
    }

    public interface BadBuilderSetterReturn {
        String greeting(String a);
        RichReflectiveConfig done();
    }

    public interface BadDefaultClassConfig {
        @DefaultsToClass(val = Runnable.class)
        Runnable r();
    }

    public interface BadDefaultClassBuilder {
        BadDefaultClassBuilder r(Runnable r);
        BadDefaultClassConfig done();
    }

    @Test
    public void testConfiguratorPublicFastPathAndMismatchedBuilder() {
        PublicFastConfig cfg = Configurator.configBuilderFor(PublicFastConfig.class, PublicFastBuilder.class)
                .name("fast")
                .done();
        assertEquals("fast", cfg.name());

        IFastConventionRO conv = Configurator.configBuilderFor(IFastConventionRO.class, FastConventionBuilder.class)
                .title("conv")
                .done();
        assertEquals("conv", conv.title());

        AnyConfigName explicit = Configurator.configBuilderFor(AnyConfigName.class, ExplicitFastBuilder.class)
                .code("c1")
                .done();
        assertEquals("c1", explicit.code());

        ITopFastRO topFast = Configurator.configBuilderFor(ITopFastRO.class, ITopFastRO.Builder.class)
                .label("top")
                .done();
        assertEquals("top", topFast.label());

        NestedGroup.IDeepFast deepFast = Configurator.configBuilderFor(
                NestedGroup.IDeepFast.class, NestedGroup.DeepFastBuilder.class)
                .depth(3)
                .done();
        assertEquals(3, deepFast.depth());

        try {
            Configurator.configBuilderFor(PublicFastConfig.class, UnrelatedBuilder.class);
            fail("Expected IllegalArgumentException for mismatched builder interface");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("does not implement"));
        }
    }

    @Test
    public void testConfiguratorPackagePrivateFastPath() {
        PkgFastConfig cfg = Configurator.configBuilderFor(PkgFastConfig.class, PkgFastBuilder.class)
                .count(42)
                .done();
        assertEquals(42, cfg.count());

        IPublicCfgPkgBuilderRO mixedVis = Configurator.configBuilderFor(
                IPublicCfgPkgBuilderRO.class, PkgOnlyBuilderForPublicCfg.class)
                .port(8080)
                .done();
        assertEquals(8080, mixedVis.port());
    }

    @Test
    public void testConfiguratorFallbackWhenImplMissingAndErrorWhenBroken() {
        MissingImplConfig cfg = Configurator.configBuilderFor(MissingImplConfig.class, MissingImplBuilder.class)
                .host("localhost")
                .done();
        assertEquals("localhost", cfg.host());

        // Unannotated interface falls back directly
        RichReflectiveConfig legacy = Configurator.configBuilderFor(RichReflectiveConfig.class, RichReflectiveBuilder.class)
                .tag("  abc  ")
                .done();
        assertEquals("abc", legacy.tag());

        try {
            Configurator.configBuilderFor(BrokenImplConfig.class, BrokenImplBuilder.class);
            fail("Expected IllegalStateException for broken *Impl missing __newBuilder");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Failed to bind"));
        }
    }

    @Test
    public void testReflectiveObjectMethodsCrossTypeEqualsAndFreshDefaultClass() {
        RichReflectiveBuilder b1 = ReflectiveConfigurator.configBuilderFor(
                RichReflectiveConfig.class, RichReflectiveBuilder.class);
        // Exercise Object contract methods on the builder proxy
        assertTrue(b1.equals(b1));
        assertFalse(b1.equals("not-a-builder"));
        assertTrue(b1.toString().contains("RichReflectiveBuilder"));
        assertEquals(System.identityHashCode(b1), b1.hashCode());

        RichReflectiveConfig c1 = b1.tag("  ok  ").done();
        RichReflectiveConfig c2 = ReflectiveConfigurator.configBuilderFor(
                RichReflectiveConfig.class, RichReflectiveBuilder.class).tag("ok").done();

        assertEquals("hi", c1.greeting());
        assertEquals(7, c1.num());
        assertEquals("ok", c1.tag());
        assertNotSame(c1.items(), c2.items());
        c1.items().add("only-c1");
        assertTrue(c2.items().isEmpty());

        // Reader Object methods: self, null, non-proxy, different reader interface, toString
        assertTrue(c2.equals(c2));
        assertFalse(c2.equals(null));
        assertFalse(c2.equals("other"));
        assertTrue(c2.toString().contains("greeting"));

        OtherIdenticalConfig other = ReflectiveConfigurator.configBuilderFor(
                OtherIdenticalConfig.class, OtherIdenticalBuilder.class)
                .greeting("hi").num(7).items(new ArrayList<String>()).tag("ok").done();
        assertNotEquals(c2, other);
        assertNotEquals(other, c2);
    }

    @Test
    public void testReflectiveValidationErrors() {
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(String.class, RichReflectiveBuilder.class));
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(RichReflectiveConfig.class, String.class));
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(RichReflectiveConfig.class, NoDoneBuilder.class));
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(RichReflectiveConfig.class, WrongDoneReturnBuilder.class));
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(BadGetterParamConfig.class, BadGetterParamBuilder.class));
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(RichReflectiveConfig.class, BadBuilderSetterArity.class));
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(RichReflectiveConfig.class, BadBuilderSetterReturn.class));
        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(BadDefaultClassConfig.class, BadDefaultClassBuilder.class).done());
    }

    public interface BooleanDefaultConfig {
        @DefaultsToBoolean(val = true)
        boolean enabled();

        @DefaultsToBoolean(val = false)
        Boolean verbose();
    }

    public interface BooleanDefaultBuilder {
        BooleanDefaultBuilder enabled(boolean v);
        BooleanDefaultBuilder verbose(Boolean v);
        BooleanDefaultConfig done();
    }

    public interface BadDefaultBooleanConfig {
        @DefaultsToBoolean(val = true)
        String flag();
    }

    public interface BadDefaultBooleanBuilder {
        BadDefaultBooleanBuilder flag(String v);
        BadDefaultBooleanConfig done();
    }

    @Test
    public void testReflectiveDefaultsToBoolean() {
        BooleanDefaultConfig def = ReflectiveConfigurator.configBuilderFor(
                BooleanDefaultConfig.class, BooleanDefaultBuilder.class).done();
        assertTrue(def.enabled());
        assertEquals(Boolean.FALSE, def.verbose());

        BooleanDefaultConfig overridden = ReflectiveConfigurator.configBuilderFor(
                BooleanDefaultConfig.class, BooleanDefaultBuilder.class)
                .enabled(false)
                .verbose(Boolean.TRUE)
                .done();
        assertFalse(overridden.enabled());
        assertEquals(Boolean.TRUE, overridden.verbose());

        assertThrowsRuntime(() -> ReflectiveConfigurator.configBuilderFor(
                BadDefaultBooleanConfig.class, BadDefaultBooleanBuilder.class));
    }

    @Test
    public void testToStringSupportDetectsCyclesAndCleansUp() {
        Object a = new Object();
        Object b = new Object();
        assertTrue(ToStringSupport.enter(a));
        assertFalse(ToStringSupport.enter(a));
        assertTrue(ToStringSupport.enter(b));
        ToStringSupport.exit(b);
        ToStringSupport.exit(a);
        // After full exit, re-entering succeeds cleanly
        assertTrue(ToStringSupport.enter(a));
        ToStringSupport.exit(a);
        // Calling exit with empty thread-local is a safe no-op
        ToStringSupport.exit(b);
    }

    private static void assertThrowsRuntime(Runnable action) {
        try {
            action.run();
            fail("Expected RuntimeException");
        } catch (RuntimeException expected) {
            // ok
        }
    }
}
