package com.trustdesk.triage;

import com.trustdesk.ai.AiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * AI failures become problem+json errors:
 * 503 Service Unavailable for a rate limit (try again later), 502 Bad Gateway for everything else
 * (the upstream AI failed or answered with something we can't use).
 */
@RestControllerAdvice
public class TriageExceptionHandler {

    @ExceptionHandler(TriageFailedException.class)
    public ProblemDetail triageFailed(TriageFailedException e) {
        HttpStatus status = e.kind() == AiException.Kind.RATE_LIMITED
                ? HttpStatus.SERVICE_UNAVAILABLE
                : HttpStatus.BAD_GATEWAY;
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setTitle("AI triage failed");
        problem.setProperty("error_code", e.kind().name());
        problem.setProperty("run_id", e.runId());
        return problem;
    }
}
