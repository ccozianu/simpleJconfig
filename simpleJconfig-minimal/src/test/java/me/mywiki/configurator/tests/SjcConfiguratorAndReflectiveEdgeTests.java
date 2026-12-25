package me.mywiki.configurator.tests;

/**
 * Simulated {@code SjcConfiguratorAndReflectiveEdgeTests} shadow container for {@link Configurator} unit tests.
 */
public final class SjcConfiguratorAndReflectiveEdgeTests {

    private SjcConfiguratorAndReflectiveEdgeTests() {}

    public static final class PublicFastConfigImpl implements ConfiguratorAndReflectiveEdgeTests.PublicFastConfig {
        private final String name;

        PublicFastConfigImpl(String name) {
            this.name = name;
        }

        public static ConfiguratorAndReflectiveEdgeTests.PublicFastBuilder __newBuilder() {
            return new BuilderImpl();
        }

        @Override
        public String name() {
            return name;
        }

        static final class BuilderImpl implements ConfiguratorAndReflectiveEdgeTests.PublicFastBuilder {
            private String name;

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PublicFastBuilder name(String v) {
                this.name = v;
                return this;
            }

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PublicFastConfig done() {
                return new PublicFastConfigImpl(name);
            }
        }
    }

    public static final class FastConvention implements ConfiguratorAndReflectiveEdgeTests.IFastConventionRO {
        private final String title;

        FastConvention(String title) {
            this.title = title;
        }

        public static ConfiguratorAndReflectiveEdgeTests.FastConventionBuilder __newBuilder() {
            return new BuilderImpl();
        }

        @Override
        public String title() {
            return title;
        }

        static final class BuilderImpl implements ConfiguratorAndReflectiveEdgeTests.FastConventionBuilder {
            private String title;

            @Override
            public ConfiguratorAndReflectiveEdgeTests.FastConventionBuilder title(String v) {
                this.title = v;
                return this;
            }

            @Override
            public ConfiguratorAndReflectiveEdgeTests.IFastConventionRO done() {
                return new FastConvention(title);
            }
        }
    }

    public static final class ExplicitCustomFast implements ConfiguratorAndReflectiveEdgeTests.AnyConfigName {
        private final String code;

        ExplicitCustomFast(String code) {
            this.code = code;
        }

        public static ConfiguratorAndReflectiveEdgeTests.ExplicitFastBuilder __newBuilder() {
            return new BuilderImpl();
        }

        @Override
        public String code() {
            return code;
        }

        static final class BuilderImpl implements ConfiguratorAndReflectiveEdgeTests.ExplicitFastBuilder {
            private String code;

            @Override
            public ConfiguratorAndReflectiveEdgeTests.ExplicitFastBuilder code(String v) {
                this.code = v;
                return this;
            }

            @Override
            public ConfiguratorAndReflectiveEdgeTests.AnyConfigName done() {
                return new ExplicitCustomFast(code);
            }
        }
    }

    static final class PkgFastConfigImpl implements ConfiguratorAndReflectiveEdgeTests.PkgFastConfig {
        private final int count;

        PkgFastConfigImpl(int count) {
            this.count = count;
        }

        static ConfiguratorAndReflectiveEdgeTests.PkgFastBuilder __newBuilder() {
            return new BuilderImpl();
        }

        @Override
        public int count() {
            return count;
        }

        static final class BuilderImpl implements ConfiguratorAndReflectiveEdgeTests.PkgFastBuilder {
            private int count;

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PkgFastBuilder count(int v) {
                this.count = v;
                return this;
            }

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PkgFastConfig done() {
                return new PkgFastConfigImpl(count);
            }
        }
    }

    public static final class BrokenImplConfigImpl implements ConfiguratorAndReflectiveEdgeTests.BrokenImplConfig {
        @Override
        public String host() {
            return "broken";
        }
    }

    public static final class PublicCfgPkgBuilder implements ConfiguratorAndReflectiveEdgeTests.IPublicCfgPkgBuilderRO {
        private final int port;

        PublicCfgPkgBuilder(int port) {
            this.port = port;
        }

        public static ConfiguratorAndReflectiveEdgeTests.PkgOnlyBuilderForPublicCfg __newBuilder() {
            return new BuilderImpl();
        }

        @Override
        public int port() {
            return port;
        }

        static final class BuilderImpl implements ConfiguratorAndReflectiveEdgeTests.PkgOnlyBuilderForPublicCfg {
            private int port;

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PkgOnlyBuilderForPublicCfg port(int v) {
                this.port = v;
                return this;
            }

            @Override
            public ConfiguratorAndReflectiveEdgeTests.IPublicCfgPkgBuilderRO done() {
                return new PublicCfgPkgBuilder(port);
            }
        }
    }

    public static final class SjcNestedGroup {
        private SjcNestedGroup() {}

        public static final class DeepFast implements ConfiguratorAndReflectiveEdgeTests.NestedGroup.IDeepFast {
            private final int depth;

            DeepFast(int depth) {
                this.depth = depth;
            }

            public static ConfiguratorAndReflectiveEdgeTests.NestedGroup.DeepFastBuilder __newBuilder() {
                return new BuilderImpl();
            }

            @Override
            public int depth() {
                return depth;
            }

            static final class BuilderImpl implements ConfiguratorAndReflectiveEdgeTests.NestedGroup.DeepFastBuilder {
                private int depth;

                @Override
                public ConfiguratorAndReflectiveEdgeTests.NestedGroup.DeepFastBuilder depth(int v) {
                    this.depth = v;
                    return this;
                }

                @Override
                public ConfiguratorAndReflectiveEdgeTests.NestedGroup.IDeepFast done() {
                    return new DeepFast(depth);
                }
            }
        }
    }
}
