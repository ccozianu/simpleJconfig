package me.mywiki.configurator.tests;

/**
 * Simulated processor-generated public *Impl class for {@link ConfiguratorAndReflectiveEdgeTests.PublicFastConfig}.
 */
public final class ConfiguratorAndReflectiveEdgeTests_PublicFastConfigImpl
        implements ConfiguratorAndReflectiveEdgeTests.PublicFastConfig {

    private final String name;

    private ConfiguratorAndReflectiveEdgeTests_PublicFastConfigImpl(String name) {
        this.name = name;
    }

    @Override
    public String name() {
        return name;
    }

    public static ConfiguratorAndReflectiveEdgeTests.PublicFastBuilder __newBuilder() {
        return new ConfiguratorAndReflectiveEdgeTests.PublicFastBuilder() {
            private String name;

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PublicFastBuilder name(String v) {
                this.name = v;
                return this;
            }

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PublicFastConfig done() {
                return new ConfiguratorAndReflectiveEdgeTests_PublicFastConfigImpl(name);
            }
        };
    }
}
