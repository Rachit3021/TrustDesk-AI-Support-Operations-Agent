package com.trustdesk.ticket;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/** All SQL for tickets, customers and orders lives here. */
@Repository
public class TicketRepository {

    private static final String TICKET_COLUMNS =
            "ticket_id, customer_id, order_id, channel, subject, body, created_at, status";

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public TicketRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Every ticket with the stage of the work on it: newest triage, newest draft, and its live action if any. */
    public List<TicketListItem> findTicketList() {
        return jdbc.query("""
                SELECT t.ticket_id, t.customer_id, t.order_id, t.channel, t.subject, t.body, t.created_at, t.status,
                       c.name AS customer_name, tr.category, tr.priority, tr.should_escalate AS escalated,
                       CASE
                           WHEN a.status = 'approval_required' THEN 'needs_approval'
                           WHEN a.status = 'approved' THEN 'ready_to_execute'
                           WHEN a.status = 'executed' THEN 'executed'
                           WHEN tr.ticket_id IS NULL THEN 'needs_triage'
                           WHEN d.ticket_id IS NULL OR d.created_at < tr.created_at THEN 'needs_draft'
                           WHEN d.recommended_actions @> '[{"tool_name": "create_replacement_order"}]'
                             OR d.recommended_actions @> '[{"tool_name": "start_refund_review"}]' THEN 'action_suggested'
                           WHEN d.should_escalate THEN 'with_a_person'
                           ELSE 'draft_ready'
                       END AS stage
                FROM tickets t
                JOIN customers c ON c.customer_id = t.customer_id
                LEFT JOIN LATERAL (SELECT * FROM triage_results r WHERE r.ticket_id = t.ticket_id
                                   ORDER BY r.created_at DESC, r.run_id LIMIT 1) tr ON true
                LEFT JOIN LATERAL (SELECT * FROM drafts x WHERE x.ticket_id = t.ticket_id
                                   ORDER BY x.created_at DESC, x.draft_id LIMIT 1) d ON true
                LEFT JOIN LATERAL (SELECT status FROM tool_actions x WHERE x.ticket_id = t.ticket_id
                                     AND x.status IN ('approval_required', 'approved', 'executed') LIMIT 1) a ON true
                ORDER BY t.created_at, t.ticket_id
                """, (rs, n) -> new TicketListItem(mapTicket(rs, n), rs.getString("customer_name"), rs.getString("category"),
                rs.getString("priority"), rs.getObject("escalated", Boolean.class), rs.getString("stage")));
    }

    public Optional<Ticket> findTicket(String ticketId) {
        return jdbc.query("SELECT " + TICKET_COLUMNS + " FROM tickets WHERE ticket_id = ?",
                this::mapTicket, ticketId).stream().findFirst();
    }

    public Optional<Customer> findCustomer(String customerId) {
        return jdbc.query("""
                SELECT customer_id, name, email, tier, country, created_at, verified, tags::text AS tags
                FROM customers WHERE customer_id = ?
                """, this::mapCustomer, customerId).stream().findFirst();
    }

    public Optional<Order> findOrder(String orderId) {
        return jdbc.query("""
                SELECT order_id, customer_id, status, placed_at, delivered_at, eligible_return_until,
                       total, currency, payment_status, tracking_number, items::text AS items
                FROM orders WHERE order_id = ?
                """, this::mapOrder, orderId).stream().findFirst();
    }

    private Ticket mapTicket(ResultSet rs, int rowNum) throws SQLException {
        return new Ticket(
                rs.getString("ticket_id"),
                rs.getString("customer_id"),
                rs.getString("order_id"),
                rs.getString("channel"),
                rs.getString("subject"),
                rs.getString("body"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("status"));
    }

    private Customer mapCustomer(ResultSet rs, int rowNum) throws SQLException {
        return new Customer(
                rs.getString("customer_id"),
                rs.getString("name"),
                rs.getString("email"),
                rs.getString("tier"),
                rs.getString("country"),
                rs.getObject("created_at", LocalDate.class),
                rs.getBoolean("verified"),
                json.readValue(rs.getString("tags"), new TypeReference<List<String>>() {}));
    }

    private Order mapOrder(ResultSet rs, int rowNum) throws SQLException {
        return new Order(
                rs.getString("order_id"),
                rs.getString("customer_id"),
                rs.getString("status"),
                rs.getObject("placed_at", LocalDate.class),
                rs.getObject("delivered_at", LocalDate.class),
                rs.getObject("eligible_return_until", LocalDate.class),
                rs.getBigDecimal("total"),
                rs.getString("currency"),
                rs.getString("payment_status"),
                rs.getString("tracking_number"),
                json.readTree(rs.getString("items")));
    }
}
