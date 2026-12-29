package com.trustdesk.ticket;

/** A ticket with the customer who wrote it and the order it is about (order may be null). */
public record TicketDetail(Ticket ticket, Customer customer, Order order) {
}
