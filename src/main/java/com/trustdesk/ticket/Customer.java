package com.trustdesk.ticket;

import java.time.LocalDate;
import java.util.List;

/** One row of the customers table. */
public record Customer(
        String customerId,
        String name,
        String email,
        String tier,
        String country,
        LocalDate createdAt,
        boolean verified,
        List<String> tags) {
}
