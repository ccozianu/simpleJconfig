package me.mywiki.configurator.tests;

/**
 * Simulated processor-generated package-private *Impl class for {@link ConfiguratorAndReflectiveEdgeTests.PkgFastConfig}.
 */
final class ConfiguratorAndReflectiveEdgeTests_PkgFastConfigImpl
        implements ConfiguratorAndReflectiveEdgeTests.PkgFastConfig {

    private final int count;

    private ConfiguratorAndReflectiveEdgeTests_PkgFastConfigImpl(int count) {
        this.count = count;
    }

    @Override
    public int count() {
        return count;
    }

    public static ConfiguratorAndReflectiveEdgeTests.PkgFastBuilder __newBuilder() {
        return new ConfiguratorAndReflectiveEdgeTests.PkgFastBuilder() {
            private int count;

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PkgFastBuilder count(int v) {
                this.count = v;
                return this;
            }

            @Override
            public ConfiguratorAndReflectiveEdgeTests.PkgFastConfig done() {
                return new ConfiguratorAndReflectiveEdgeTests_PkgFastConfigImpl(count);
            }
        };
    }
}
