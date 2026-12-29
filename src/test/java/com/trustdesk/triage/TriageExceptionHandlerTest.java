package com.trustdesk.triage;

import com.trustdesk.ai.AiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TriageExceptionHandlerTest {

    private final TriageExceptionHandler handler = new TriageExceptionHandler();

    @Test
    void rateLimitIs503() {
        ProblemDetail p = handler.triageFailed(fail(AiException.Kind.RATE_LIMITED));

        assertThat(p.getStatus()).isEqualTo(503);
        assertThat(p.getProperties()).containsEntry("error_code", "RATE_LIMITED").containsKey("run_id");
    }

    @Test
    void otherFailuresAre502() {
        for (AiException.Kind kind : new AiException.Kind[]{
                AiException.Kind.TIMEOUT, AiException.Kind.PROVIDER_ERROR, AiException.Kind.INVALID_RESPONSE}) {
            assertThat(handler.triageFailed(fail(kind)).getStatus()).as(kind.name()).isEqualTo(502);
        }
    }

    private static TriageFailedException fail(AiException.Kind kind) {
        return new TriageFailedException(kind, UUID.randomUUID(), "message");
    }
}
