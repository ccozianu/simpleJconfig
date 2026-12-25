package me.mywiki.configurator.tests;

import me.mywiki.configurator.SimpleConfig;

/**
 * Top-level {@code @SimpleConfig} test interface verifying {@link me.mywiki.configurator.Configurator}
 * resolution of {@code SjcITopFastRO$TopFast}.
 */
@SimpleConfig(builder = ITopFastRO.Builder.class)
public interface ITopFastRO {
    String label();

    interface Builder {
        Builder label(String v);
        ITopFastRO done();
    }
}
