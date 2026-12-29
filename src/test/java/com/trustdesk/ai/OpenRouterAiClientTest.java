package com.trustdesk.ai;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class OpenRouterAiClientTest {

    private static final AiRequest REQUEST = new AiRequest(AiRequest.TRIAGE, "system", "<ticket>\nhi\n</ticket>");

    @Test
    void timeoutCoversTheWholeReplyNotJustTheHeaders() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            // Headers and the first bytes arrive at once; the rest of the body would come 5 seconds later
            fake.replyWithContent("{}").stallAfterHeaders(Duration.ofSeconds(5));
            OpenRouterAiClient client = new OpenRouterAiClient(fake.baseUrl(), "m", Duration.ofSeconds(1), "test-key");

            long start = System.nanoTime();
            AiException e = catchThrowableOfType(AiException.class, () -> client.complete(REQUEST));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;

            assertThat(e).isNotNull();
            assertThat(e.kind()).isEqualTo(AiException.Kind.TIMEOUT);
            assertThat(elapsedMs).as("gave up after about 1s, not 5s").isLessThan(3000);
        }
    }

    @Test
    void slowStartIsAlsoATimeout() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWithContent("{}").delayBy(Duration.ofSeconds(3));
            OpenRouterAiClient client = new OpenRouterAiClient(fake.baseUrl(), "m", Duration.ofSeconds(1), "test-key");

            AiException e = catchThrowableOfType(AiException.class, () -> client.complete(REQUEST));

            assertThat(e.kind()).isEqualTo(AiException.Kind.TIMEOUT);
        }
    }

    @Test
    void normalReplyReturnsContentAndModel() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWithContent("hello");
            OpenRouterAiClient client = new OpenRouterAiClient(fake.baseUrl(), "m", Duration.ofSeconds(5), "test-key");

            AiResponse response = client.complete(REQUEST);

            assertThat(response.content()).isEqualTo("hello");
            assertThat(response.model()).isEqualTo(FakeOpenRouter.MODEL);
        }
    }
}
