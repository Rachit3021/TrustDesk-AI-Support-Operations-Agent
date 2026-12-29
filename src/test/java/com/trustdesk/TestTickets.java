package com.trustdesk;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

/**
 * Copies a seeded ticket and its order under new IDs, so each test gets an order of its own
 * (an order can have only one live action). The copy keeps the text, dates and order details.
 */
public final class TestTickets {

    private TestTickets() {
    }

    /** Returns the new ticket ID. The copied order ID is the ticket ID with "tkt" replaced by "ord". */
    public static String copy(JdbcTemplate jdbc, String ticketId) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String newTicket = "tkt_t_" + suffix;
        String newOrder = "ord_t_" + suffix;
        jdbc.update("""
                INSERT INTO orders (order_id, customer_id, status, placed_at, delivered_at, eligible_return_until,
                                    total, currency, payment_status, tracking_number, items)
                SELECT ?, o.customer_id, o.status, o.placed_at, o.delivered_at, o.eligible_return_until,
                       o.total, o.currency, o.payment_status, o.tracking_number, o.items
                FROM orders o JOIN tickets t ON t.order_id = o.order_id WHERE t.ticket_id = ?
                """, newOrder, ticketId);
        jdbc.update("""
                INSERT INTO tickets (ticket_id, customer_id, order_id, channel, subject, body, created_at, status)
                SELECT ?, customer_id, ?, channel, subject, body, created_at, status FROM tickets WHERE ticket_id = ?
                """, newTicket, newOrder, ticketId);
        return newTicket;
    }

    public static String orderOf(String copiedTicketId) {
        return copiedTicketId.replaceFirst("^tkt", "ord");
    }
}
