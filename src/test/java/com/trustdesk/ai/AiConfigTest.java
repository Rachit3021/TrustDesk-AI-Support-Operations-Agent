package com.trustdesk.ai;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AiConfigTest {

    private final AiConfig config = new AiConfig();

    private static AiProperties provider(String name) {
        return new AiProperties(name, "openrouter/free", Duration.ofSeconds(60), URI.create("https://openrouter.ai/api/v1"));
    }

    @Test
    void mockIsTheDefault() {
        assertThat(config.aiClient(provider("mock"))).isInstanceOf(MockAiClient.class);
    }

    @Test
    void openRouterWithoutKeyStopsWithClearMessage() {
        // Only meaningful where the key is not set (we can't unset an environment variable from Java)
        assumeTrue(System.getenv(AiConfig.API_KEY_ENV) == null, "OPENROUTER_API_KEY is set on this machine");

        assertThatThrownBy(() -> config.aiClient(provider("openrouter")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OPENROUTER_API_KEY is not set");
    }

    @Test
    void unknownProviderStops() {
        assertThatThrownBy(() -> config.aiClient(provider("gpt-magic")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Use 'mock' or 'openrouter'");
    }

    @Test
    void toStringNeverShowsTheKey() {
        OpenRouterAiClient client = new OpenRouterAiClient(URI.create("https://openrouter.ai/api/v1"),
                "openrouter/free", Duration.ofSeconds(5), "sk-or-secret-value");

        assertThat(client.toString()).doesNotContain("sk-or-secret-value");
    }
}
