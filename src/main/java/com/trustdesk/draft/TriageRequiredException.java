package com.trustdesk.draft;

/** A draft needs a successful triage first (it uses the category, priority and escalation). */
public class TriageRequiredException extends RuntimeException {

    private final String ticketId;

    public TriageRequiredException(String ticketId) {
        super("Ticket '" + ticketId + "' has no successful triage yet. Run POST /api/tickets/" + ticketId + "/triage first.");
        this.ticketId = ticketId;
    }

    public String ticketId() {
        return ticketId;
    }
}
