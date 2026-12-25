package me.mywiki.configurator.examples;

import static me.mywiki.configurator.examples.SjcGeneratedConfigTests.*;
import static me.mywiki.configurator.examples.SjcITopEndpointRO.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import me.mywiki.configurator.Configurator;
import me.mywiki.configurator.Derived;
import me.mywiki.configurator.ExcludeFromEquals;
import me.mywiki.configurator.ExcludeFromToString;
import me.mywiki.configurator.InstanceMethod;
import me.mywiki.configurator.Nullable;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToClass;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToInteger;
import me.mywiki.configurator.ReflectiveConfigurator.DefaultsToString;
import me.mywiki.configurator.ReflectiveConfigurator.MissingPropertyException;
import me.mywiki.configurator.ReflectiveConfigurator.TransformBy;
import me.mywiki.configurator.SimpleConfig;

class GeneratedConfigTests {

    // 1. Single-interface mode with default methods, @Derived, @TransformBy, and forward cloneBuilder()
    public static class TrimAndUpper implements Function<String, String> {
        @Override
        public String apply(String s) {
            return s == null ? null : s.trim().toUpperCase();
        }
    }

    public static class LegacyDouble implements Function<Object, Object> {
        @Override
        public Object apply(Object o) {
            return o + "." + o;
        }
    }

    @SimpleConfig
    public interface ServerConfig {
        String host();

        default int port() {
            return 8080;
        }

        default boolean tls() {
            return true;
        }

        @TransformBy(_fun = TrimAndUpper.class)
        String region();

        @TransformBy(_fun = LegacyDouble.class)
        String tag();

        default String endpoint() {
            return (tls() ? "https://" : "http://") + host() + ":" + port();
        }

        @Derived
        default String summary() {
            return region() + "@" + endpoint();
        }

        default String formatWithPrefix(String prefix) {
            return prefix + ":" + host();
        }

        ServerConfigImpl.Builder cloneBuilder();
    }

    // 2. Paired-interface mode with @DefaultsToString / @DefaultsToInteger / @DefaultsToClass
    @SimpleConfig(builder = DbConfig.Builder.class)
    public interface DbConfig {
        @DefaultsToString(val = "localhost")
        String host();

        @DefaultsToInteger(val = 5432)
        int port();

        @DefaultsToClass(val = Properties.class)
        Properties extra();

        String username();

        Builder cloneBuilder();

        interface Builder {
            Builder host(String v);

            Builder port(int v);

            Builder extra(Properties v);

            Builder username(String v);

            DbConfig done();
        }
    }

    // 3. Unannotated legacy interface (exercises Configurator fallback to ReflectiveConfigurator)
    public interface LegacyConfig {
        String name();

        interface Builder {
            Builder name(String v);

            LegacyConfig done();
        }
    }

    // 4. Generic @SimpleConfig interface with custom nested builderName
    @SimpleConfig(builderName = "PairBuilder")
    public interface ILabeledPair<A, B> {
        String label();

        A first();

        B second();

        LabeledPair.PairBuilder<A, B> cloneBuilder();
    }

    // 5. Interface inheritance
    public interface BaseConfig {
        String env();

        @DefaultsToInteger(val = 3)
        int retries();
    }

    @SimpleConfig
    public interface IServiceConfig extends BaseConfig {
        String serviceName();
    }

    // 6. Arrays, floating point, and tricky property names (source, builder, value, missing, o, other)
    @SimpleConfig
    public interface ITrickyConfig {
        String source();

        String builder();

        int value();

        String missing();

        double o();

        int[] other();

        String[][] matrix();
    }

    // 7. Reverse-order default method dependencies + generic @DefaultsToClass
    @SimpleConfig
    public interface IReverseDefaultConfig {
        default String endpoint() {
            return host() + ":" + port();
        }

        String host();

        default int port() {
            return 9090;
        }

        @DefaultsToClass(val = ArrayList.class)
        List<String> tags();
    }

    // 8. Cyclic default method detection
    @SimpleConfig
    public interface ICyclicDefaultConfig {
        default String a() {
            return b();
        }

        default String b() {
            return a();
        }
    }

    // 9. Self-referential property named `from` (must not collide with static from(Config))
    @SimpleConfig
    public interface ISelfFromConfig {
        String name();

        default ISelfFromConfig from() {
            return null;
        }

        SelfFromConfig.Builder cloneBuilder();
    }

    // 10. Unified I<Name>RO / I<Name> convention: generates SolvingContext with SolvingContext.builder()
    @SimpleConfig
    public interface ISolvingContextRO {
        @DefaultsToClass(val = ArrayList.class)
        List<String> steps();

        String target();

        @Nullable
        String hint();

        int limit();

        @Derived
        default String label() {
            return target() + ":" + limit();
        }

        @PostBuild
        static void init(SolvingContext.Builder b) {
            if (!b.isLimitSet()) {
                b.limit(50);
            }
        }

        @PostBuild
        default void validate() {
            if (limit() <= 0) {
                throw new IllegalArgumentException("limit must be positive");
            }
        }
    }

    @SimpleConfig
    public interface IEndpoint {
        String host();
        default int port() { return 443; }
    }

    @SimpleConfig
    public interface IExcludedFieldsConfig {
        String id();

        @ExcludeFromToString
        String secret();

        @ExcludeFromEquals
        long fetchedAtMillis();
    }

    @SimpleConfig
    public interface IAllExcludedConfig {
        @ExcludeFromToString
        @ExcludeFromEquals
        String hidden();
    }

    @Test
    void singleInterfaceDefaultsDerivedTransformsAndClone() {
        ServerConfig prod = ServerConfigImpl.builder()
                .host("api.example.com")
                .region("  us-west  ")
                .tag("v1")
                .done();

        assertFalse(Proxy.isProxyClass(prod.getClass()), "Expected concrete generated class, not Proxy");
        assertEquals("api.example.com", prod.host());
        assertEquals(8080, prod.port());
        assertTrue(prod.tls());
        assertEquals("US-WEST", prod.region());
        assertEquals("v1.v1", prod.tag());
        assertEquals("https://api.example.com:8080", prod.endpoint());
        assertEquals("US-WEST@https://api.example.com:8080", prod.summary());
        assertEquals("srv:api.example.com", prod.formatWithPrefix("srv"));

        // Clone without re-running @TransformBy on untouched fields and without mutating prod
        ServerConfig staging = prod.cloneBuilder()
                .port(9443)
                .endpoint("https://staging.internal")
                .done();

        assertEquals(8080, prod.port());
        assertEquals("https://api.example.com:8080", prod.endpoint());
        assertEquals(9443, staging.port());
        assertEquals("https://staging.internal", staging.endpoint());
        assertEquals("v1.v1", staging.tag(), "cloneBuilder must not double-transform untouched fields");
        assertEquals("US-WEST@https://staging.internal", staging.summary());

        // Structural equality & hashCode
        ServerConfig roundTrip = staging.cloneBuilder()
                .port(8080)
                .endpoint("https://api.example.com:8080")
                .done();
        assertEquals(prod, roundTrip);
        assertEquals(prod.hashCode(), roundTrip.hashCode());
        assertNotEquals(prod, staging);
        assertTrue(prod.toString().contains("host=api.example.com"));
    }

    @Test
    void pairedInterfaceViaConfiguratorIsZeroReflection() {
        DbConfig.Builder b = Configurator.configBuilderFor(DbConfig.class, DbConfig.Builder.class);
        assertFalse(Proxy.isProxyClass(b.getClass()), "Configurator should return generated builder, not Proxy");

        DbConfig c1 = b.username("alice").done();
        assertFalse(Proxy.isProxyClass(c1.getClass()));
        assertEquals("localhost", c1.host());
        assertEquals(5432, c1.port());
        assertEquals("alice", c1.username());
        assertTrue(c1.extra().isEmpty());

        // @DefaultsToClass creates a fresh instance per done()
        DbConfig c2 = DbConfigImpl.builder().username("alice").done();
        assertNotSame(c1.extra(), c2.extra());
        assertEquals(c1, c2);
        assertEquals(c1.hashCode(), c2.hashCode());

        DbConfig standby = c1.cloneBuilder().host("standby.db").done();
        assertEquals("standby.db", standby.host());
        assertEquals("localhost", c1.host());
    }

    @Test
    void unannotatedInterfaceFallsBackToReflectiveConfigurator() {
        LegacyConfig legacy = Configurator.configBuilderFor(LegacyConfig.class, LegacyConfig.Builder.class)
                .name("fallback")
                .done();
        assertTrue(Proxy.isProxyClass(legacy.getClass()));
        assertEquals("fallback", legacy.name());
    }

    @Test
    void missingRequiredPropertiesListsAllMissingNames() {
        MissingPropertyException ex = assertThrows(MissingPropertyException.class,
                () -> ServerConfigImpl.builder().done());
        assertTrue(ex.getMessage().contains("host"), ex.getMessage());
        assertTrue(ex.getMessage().contains("region"), ex.getMessage());
        assertTrue(ex.getMessage().contains("tag"), ex.getMessage());
        assertFalse(ex.getMessage().contains("port"), "Defaulted properties must not be reported missing");
    }

    @Test
    void genericInterfaceWithCustomNestedBuilderName() {
        LabeledPair<String, List<Integer>> p1 = LabeledPair.<String, List<Integer>>create()
                .label("scores")
                .first("alice")
                .second(new ArrayList<>(List.of(10, 20)))
                .done();

        assertEquals("scores", p1.label());
        assertEquals("alice", p1.first());
        assertEquals(List.of(10, 20), p1.second());

        LabeledPair<String, List<Integer>> p2 = p1.cloneBuilder()
                .first("bob")
                .done();
        assertEquals("bob", p2.first());
        assertEquals("alice", p1.first());
    }

    @Test
    void interfaceInheritanceIncludesSuperinterfaceProperties() {
        ServiceConfig svc = ServiceConfig.builder()
                .env("prod")
                .serviceName("billing")
                .done();
        assertEquals("prod", svc.env());
        assertEquals(3, svc.retries());
        assertEquals("billing", svc.serviceName());

        ServiceConfig custom = ServiceConfig.Builder.from(svc).retries(10).done();
        assertEquals(10, custom.retries());
        assertEquals("prod", custom.env());
    }

    @Test
    void arraysFloatsAndTrickyPropertyNamesWorkCleanly() {
        TrickyConfig a = TrickyConfig.create()
                .source("s")
                .builder("b")
                .value(7)
                .missing("m")
                .o(Double.NaN)
                .other(new int[] {1, 2, 3})
                .matrix(new String[][] {{"a", "b"}, {"c"}})
                .done();

        TrickyConfig b = TrickyConfig.create()
                .source("s")
                .builder("b")
                .value(7)
                .missing("m")
                .o(Double.NaN)
                .other(new int[] {1, 2, 3})
                .matrix(new String[][] {{"a", "b"}, {"c"}})
                .done();

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertArrayEquals(new int[] {1, 2, 3}, a.other());
        assertTrue(a.toString().contains("[1, 2, 3]"), a.toString());
        assertTrue(a.toString().contains("[[a, b], [c]]"), a.toString());
    }

    @Test
    void reverseOrderDefaultsAndGenericDefaultsToClassWorkWithoutThisEscape() {
        ReverseDefaultConfig cfg = ReverseDefaultConfig.builder()
                .host("db.local")
                .done();
        assertEquals("db.local:9090", cfg.endpoint());
        assertEquals(9090, cfg.port());
        assertTrue(cfg.tags().isEmpty());

        ReverseDefaultConfig customPort = ReverseDefaultConfig.builder()
                .host("db.local")
                .port(5432)
                .done();
        assertEquals("db.local:5432", customPort.endpoint());
    }

    @Test
    void cyclicDefaultMethodsThrowClearIllegalStateException() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> CyclicDefaultConfig.builder().done());
        assertTrue(ex.getMessage().contains("Cyclic default method dependency"), ex.getMessage());
    }

    @Test
    void selfReferentialFromPropertyDoesNotCollideWithClone() {
        SelfFromConfig root = SelfFromConfig.builder().name("root").done();
        SelfFromConfig child = SelfFromConfig.builder().name("child").from(root).done();
        assertEquals("root", child.from().name());

        SelfFromConfig cloned = child.cloneBuilder().name("child2").done();
        assertEquals("child2", cloned.name());
        assertEquals(root, cloned.from());
    }

    @Test
    void conventionConfigAndTopLevelInterfaceGenerateUnderOwnedSjcShadows() {
        SolvingContext ctx = SolvingContext.builder()
                .target("SHOVEL")
                .done();

        assertEquals("SHOVEL", ctx.target());
        assertEquals(50, ctx.limit());
        assertEquals(null, ctx.hint());
        assertEquals("SHOVEL:50", ctx.label());
        assertTrue(ctx.steps().isEmpty());
        assertTrue(ctx.toString().startsWith("SolvingContext{"));

        SolvingContext next = ctx.cloneBuilder().limit(99).hint("north").done();
        assertEquals(99, next.limit());
        assertEquals("north", next.hint());
        assertEquals(50, ctx.limit());

        Endpoint ep = Endpoint.builder().host("example.org").done();
        assertEquals("example.org", ep.host());
        assertEquals(443, ep.port());

        TopEndpoint topEp = TopEndpoint.builder().url("https://mywiki.me").done();
        assertEquals("https://mywiki.me", topEp.url());
        assertEquals(200, topEp.expectedStatus());

        assertThrows(MissingPropertyException.class, () -> SolvingContext.builder().target(null).done());
        assertThrows(IllegalArgumentException.class, () -> SolvingContext.builder().target("X").limit(-1).done());
    }

    @Test
    void excludeFromToStringAndExcludeFromEqualsWorkOnSimpleConfig() {
        ExcludedFieldsConfig c1 = ExcludedFieldsConfig.builder()
                .id("svc-1")
                .secret("s3cr3t")
                .fetchedAtMillis(100L)
                .done();
        ExcludedFieldsConfig c2 = ExcludedFieldsConfig.builder()
                .id("svc-1")
                .secret("s3cr3t")
                .fetchedAtMillis(999L)
                .done();

        assertEquals(c1, c2);
        assertEquals(c1.hashCode(), c2.hashCode());
        String s1 = c1.toString();
        assertTrue(s1.contains("id=svc-1"), s1);
        assertTrue(s1.contains("fetchedAtMillis=100"), s1);
        assertFalse(s1.contains("s3cr3t"), s1);
        assertFalse(s1.contains("secret="), s1);

        AllExcludedConfig a1 = AllExcludedConfig.builder().hidden("one").done();
        AllExcludedConfig a2 = AllExcludedConfig.builder().hidden("two").done();
        assertEquals(a1, a2);
        assertEquals(a1.hashCode(), a2.hashCode());
        assertEquals("AllExcludedConfig{}", a1.toString());
    }

    @SimpleConfig
    public interface IServiceUrlRO {
        String host();
        default int port() { return 443; }

        @InstanceMethod
        static String render(ServiceUrl self, String path) {
            return "https://" + self.host() + ":" + self.port() + path;
        }
    }

    @Test
    void instanceMethodForwardsOnSimpleConfig() {
        ServiceUrl url = ServiceUrl.builder().host("api.example.org").done();
        assertEquals("https://api.example.org:443/v1/health", url.render("/v1/health"));
    }
}
