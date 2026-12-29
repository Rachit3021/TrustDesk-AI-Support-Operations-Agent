package com.trustdesk.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    /**
     * Step 8 review: Java refuses such a header with an error that quotes its whole value, key included.
     * That error would reach the log, the eval report and the page.
     */
    @ParameterizedTest
    @ValueSource(strings = {"sk-or-secret\u200Bvalue", "sk-or-secret\nvalue", "sk-or-secret value"})
    void aMistypedKeyStopsWithoutShowingIt(String key) {
        assertThatThrownBy(() -> new OpenRouterAiClient(URI.create("http://localhost:1"), "m", Duration.ofSeconds(2), key)
                .complete(new AiRequest(AiRequest.TRIAGE, "s", "u")))
                .hasMessageContaining("OPENROUTER_API_KEY")
                .hasMessageNotContaining("sk-or-secret");
    }

    @Test
    void toStringNeverShowsTheKey() {
        OpenRouterAiClient client = new OpenRouterAiClient(URI.create("https://openrouter.ai/api/v1"),
                "openrouter/free", Duration.ofSeconds(5), "sk-or-secret-value");

        assertThat(client.toString()).doesNotContain("sk-or-secret-value");
    }
}
