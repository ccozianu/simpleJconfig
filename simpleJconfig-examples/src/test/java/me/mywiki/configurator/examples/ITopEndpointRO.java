package me.mywiki.configurator.examples;

import me.mywiki.configurator.SimpleConfig;

/**
 * Top-level {@code @SimpleConfig} interface generating {@code SjcITopEndpointRO.TopEndpoint}.
 */
@SimpleConfig
public interface ITopEndpointRO {
    String url();
    default int expectedStatus() { return 200; }
}
