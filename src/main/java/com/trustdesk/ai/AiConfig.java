package com.trustdesk.ai;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Locale;

/** Picks the AiClient from trustdesk.ai.provider, and stops startup if it can't be built. */
@Configuration
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {

    static final String API_KEY_ENV = "OPENROUTER_API_KEY";

    @Bean
    AiClient aiClient(AiProperties properties) {
        String provider = properties.provider() == null ? "" : properties.provider().strip().toLowerCase(Locale.ROOT);
        return switch (provider) {
            case "mock" -> new MockAiClient();
            case "openrouter" -> {
                // Read straight from the environment: never from a properties file, never logged.
                String key = System.getenv(API_KEY_ENV);
                if (key == null || key.isBlank()) {
                    throw new IllegalStateException(
                            "trustdesk.ai.provider is 'openrouter' but the environment variable " + API_KEY_ENV
                                    + " is not set. Set it in your environment, or set TRUSTDESK_AI_PROVIDER=mock.");
                }
                yield new OpenRouterAiClient(properties.baseUrl(), properties.model(), properties.timeout(), key.strip());
            }
            default -> throw new IllegalStateException(
                    "Unknown trustdesk.ai.provider '" + properties.provider() + "'. Use 'mock' or 'openrouter'.");
        };
    }
}
