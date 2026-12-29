package com.trustdesk.draft;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** A missing triage gives 409 (see ApiExceptionHandler). Drafting never creates a tool action. */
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
}
