package com.trustdesk.web;

import com.trustdesk.action.ToolActionException;
import com.trustdesk.draft.TriageRequiredException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** problem+json for errors shared by several controllers. */
@RestControllerAdvice
public class ApiExceptionHandler {

    /** 409 Conflict: the request is fine, but the ticket isn't in the right state yet. */
    @ExceptionHandler(TriageRequiredException.class)
    public ProblemDetail triageRequired(TriageRequiredException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setTitle("Triage required");
        problem.setProperty("ticket_id", e.ticketId());
        return problem;
    }

    @ExceptionHandler(ToolActionException.class)
    public ProblemDetail toolAction(ToolActionException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
        problem.setTitle(e.title());
        e.properties().forEach(problem::setProperty);
        return problem;
    }
}
