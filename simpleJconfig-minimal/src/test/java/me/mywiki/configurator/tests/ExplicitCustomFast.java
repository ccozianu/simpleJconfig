package me.mywiki.configurator.tests;

/**
 * Simulated processor-generated custom-named class {@code ExplicitCustomFast}.
 */
public final class ExplicitCustomFast implements ConfiguratorAndReflectiveEdgeTests.AnyConfigName {

    private final String code;

    private ExplicitCustomFast(String code) {
        this.code = code;
    }

    @Override
    public String code() {
        return code;
    }

    public static ConfiguratorAndReflectiveEdgeTests.ExplicitFastBuilder __newBuilder() {
        return new ConfiguratorAndReflectiveEdgeTests.ExplicitFastBuilder() {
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
        };
    }
}
