package com.trustdesk.ticket;

import java.time.OffsetDateTime;

/** One row of the tickets table. */
public record Ticket(
        String ticketId,
        String customerId,
        String orderId,
        String channel,
        String subject,
        String body,
        OffsetDateTime createdAt,
        String status) {
}
