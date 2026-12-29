package com.trustdesk.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;

/**
 * trustdesk.ai.* settings. There is deliberately no apiKey field:
 * the key comes only from the OPENROUTER_API_KEY environment variable (see AiConfig).
 */
@ConfigurationProperties("trustdesk.ai")
public record AiProperties(String provider, String model, Duration timeout, URI baseUrl) {
}
