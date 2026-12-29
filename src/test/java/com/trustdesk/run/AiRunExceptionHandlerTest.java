package com.trustdesk.run;

import com.trustdesk.ai.AiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AiRunExceptionHandlerTest {

    private final AiRunExceptionHandler handler = new AiRunExceptionHandler();

    @Test
    void rateLimitIs503() {
        ProblemDetail p = handler.aiRunFailed(fail(AiException.Kind.RATE_LIMITED));

        assertThat(p.getStatus()).isEqualTo(503);
        assertThat(p.getTitle()).isEqualTo("AI draft failed");
        assertThat(p.getProperties()).containsEntry("error_code", "RATE_LIMITED").containsKey("run_id");
    }

    @Test
    void otherFailuresAre502() {
        for (AiException.Kind kind : new AiException.Kind[]{
                AiException.Kind.TIMEOUT, AiException.Kind.PROVIDER_ERROR, AiException.Kind.INVALID_RESPONSE}) {
            assertThat(handler.aiRunFailed(fail(kind)).getStatus()).as(kind.name()).isEqualTo(502);
        }
    }

    private static AiRunFailedException fail(AiException.Kind kind) {
        return new AiRunFailedException(kind, UUID.randomUUID(), "draft", "message");
    }
}
