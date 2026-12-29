package com.trustdesk.ticket;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * One row of GET /api/tickets: the ticket's own fields, plus how far the work on it has got.
 * category, priority and escalated come from the latest triage and are null before it.
 * stage is one of: needs_triage, needs_draft, action_suggested, needs_approval, ready_to_execute, executed,
 * with_a_person, draft_ready.
 */
public record TicketListItem(@JsonUnwrapped Ticket ticket, String customerName, String category, String priority,
                             Boolean escalated, String stage) {
}
