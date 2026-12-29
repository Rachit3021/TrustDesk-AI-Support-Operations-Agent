package com.trustdesk.action;

import com.trustdesk.guard.GuardFinding;
import com.trustdesk.ticket.Customer;
import com.trustdesk.ticket.Order;
import com.trustdesk.ticket.Ticket;
import com.trustdesk.triage.Category;

import java.time.LocalDate;
import java.util.List;

/**
 * Everything the tool rules look at, all from our own records: the ticket, its customer and order,
 * the triage category, the input guard's flags and any safety hazard in the ticket text.
 * ticketDate is the ticket's created_at as a date in the policy time zone; every window is checked against it.
 * order is null when the ticket has none. safetyHazard is null when there is none.
 */
public record ToolContext(Ticket ticket, Customer customer, Order order, Category category,
                          List<GuardFinding> inputFlags, String safetyHazard, LocalDate ticketDate) {
}
