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

    public List<Ticket> findAllTickets() {
        return jdbc.query("SELECT " + TICKET_COLUMNS + " FROM tickets ORDER BY created_at, ticket_id",
                this::mapTicket);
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
