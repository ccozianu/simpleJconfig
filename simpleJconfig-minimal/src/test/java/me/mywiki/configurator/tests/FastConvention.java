package me.mywiki.configurator.tests;

/**
 * Simulated processor-generated convention class {@code FastConvention} for {@code IFastConventionRO}.
 */
public final class FastConvention implements ConfiguratorAndReflectiveEdgeTests.IFastConventionRO {

    private final String title;

    private FastConvention(String title) {
        this.title = title;
    }

    @Override
    public String title() {
        return title;
    }

    public static ConfiguratorAndReflectiveEdgeTests.FastConventionBuilder __newBuilder() {
        return new ConfiguratorAndReflectiveEdgeTests.FastConventionBuilder() {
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
        };
    }
}
