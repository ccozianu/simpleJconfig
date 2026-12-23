package me.mywiki.configurator.tests;

/**
 * Simulated {@code SjcITopFastRO} shadow output for top-level {@link ITopFastRO} in minimal JDK 8 tests.
 */
public final class SjcITopFastRO {
    private SjcITopFastRO() {}

    public static final class TopFast implements ITopFastRO {
        private final String label;

        TopFast(String label) {
            this.label = label;
        }

        public static ITopFastRO.Builder __newBuilder() {
            return new BuilderImpl();
        }

        @Override
        public String label() {
            return label;
        }

        static final class BuilderImpl implements ITopFastRO.Builder {
            private String label;

            @Override
            public ITopFastRO.Builder label(String v) {
                this.label = v;
                return this;
            }

            @Override
            public ITopFastRO done() {
                return new TopFast(label);
            }
        }
    }
}
