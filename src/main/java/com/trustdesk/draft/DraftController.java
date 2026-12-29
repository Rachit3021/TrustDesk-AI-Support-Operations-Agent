package com.trustdesk.draft;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DraftController {

    private final DraftService draftService;

    public DraftController(DraftService draftService) {
        this.draftService = draftService;
    }

    @PostMapping("/api/tickets/{ticketId}/draft-reply")
    public Draft draftReply(@PathVariable String ticketId) {
        return draftService.draftReply(ticketId);
    }

    /** 409 Conflict: the request is fine, but the ticket isn't in the right state yet. */
    @ExceptionHandler(TriageRequiredException.class)
    public ProblemDetail triageRequired(TriageRequiredException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setTitle("Triage required");
        problem.setProperty("ticket_id", e.ticketId());
        return problem;
    }
}
