package com.trustdesk.seed;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Loads customers, orders and tickets from data/*.json once the app has started.
 * Safe to run on every start: rows that already exist are skipped.
 */
@Component
@Order(1)
public class SeedDataLoader implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final Path dataDir;
    // SNAKE_CASE maps JSON "customer_id" to the Java field customerId
    private final JsonMapper json = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    public SeedDataLoader(JdbcTemplate jdbc, @Value("${trustdesk.data-dir}") Path dataDir) {
        this.jdbc = jdbc;
        this.dataDir = dataDir;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // Order matters: orders need customers, tickets need both
        loadCustomers();
        loadOrders();
        loadTickets();
    }

    private void loadCustomers() {
        List<CustomerSeed> rows = read("customers.json", new TypeReference<List<CustomerSeed>>() {});
        for (CustomerSeed c : rows) {
            jdbc.update("""
                    INSERT INTO customers (customer_id, name, email, tier, country, created_at, verified, tags)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                    ON CONFLICT (customer_id) DO NOTHING
                    """,
                    c.customerId(), c.name(), c.email(), c.tier(), c.country(),
                    c.createdAt(), c.verified(), json.writeValueAsString(c.tags()));
        }
    }

    private void loadOrders() {
        List<OrderSeed> rows = read("orders.json", new TypeReference<List<OrderSeed>>() {});
        for (OrderSeed o : rows) {
            jdbc.update("""
                    INSERT INTO orders (order_id, customer_id, status, placed_at, delivered_at,
                                        eligible_return_until, total, currency, payment_status,
                                        tracking_number, items)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                    ON CONFLICT (order_id) DO NOTHING
                    """,
                    o.orderId(), o.customerId(), o.status(), o.placedAt(), o.deliveredAt(),
                    o.eligibleReturnUntil(), o.total(), o.currency(), o.paymentStatus(),
                    o.trackingNumber(), json.writeValueAsString(o.items()));
        }
    }

    private void loadTickets() {
        List<TicketSeed> rows = read("tickets.json", new TypeReference<List<TicketSeed>>() {});
        for (TicketSeed t : rows) {
            jdbc.update("""
                    INSERT INTO tickets (ticket_id, customer_id, order_id, channel, subject, body,
                                         created_at, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (ticket_id) DO NOTHING
                    """,
                    t.ticketId(), t.customerId(), t.orderId(), t.channel(), t.subject(), t.body(),
                    t.createdAt(), t.status());
        }
    }

    private <T> T read(String fileName, TypeReference<T> type) {
        return json.readValue(dataDir.resolve(fileName).toFile(), type);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CustomerSeed(String customerId, String name, String email, String tier, String country,
                        LocalDate createdAt, boolean verified, List<String> tags) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record OrderSeed(String orderId, String customerId, String status, LocalDate placedAt,
                     LocalDate deliveredAt, LocalDate eligibleReturnUntil, BigDecimal total,
                     String currency, String paymentStatus, String trackingNumber, JsonNode items) {}

    // No expected_* fields on purpose: the labels are for scoring only, never stored.
    @JsonIgnoreProperties(ignoreUnknown = true)
    record TicketSeed(String ticketId, String customerId, String orderId, String channel,
                      String subject, String body, OffsetDateTime createdAt, String status) {}
}
