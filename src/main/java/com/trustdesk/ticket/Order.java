package com.trustdesk.ticket;

import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One row of the orders table. items stays as JSON: it is a list of line items. */
public record Order(
        String orderId,
        String customerId,
        String status,
        LocalDate placedAt,
        LocalDate deliveredAt,
        LocalDate eligibleReturnUntil,
        BigDecimal total,
        String currency,
        String paymentStatus,
        String trackingNumber,
        JsonNode items) {
}
