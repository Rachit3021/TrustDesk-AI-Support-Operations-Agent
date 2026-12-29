package com.trustdesk.ticket;

public class TicketNotFoundException extends RuntimeException {

    private final String ticketId;

    public TicketNotFoundException(String ticketId) {
        super("No ticket with id '" + ticketId + "'");
        this.ticketId = ticketId;
    }

    public String ticketId() {
        return ticketId;
    }
}
