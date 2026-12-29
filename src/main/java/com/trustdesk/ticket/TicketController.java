package com.trustdesk.ticket;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/tickets")
public class TicketController {

    private final TicketRepository repository;

    public TicketController(TicketRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public List<TicketListItem> listTickets() {
        return repository.findTicketList();
    }

    @GetMapping("/{ticketId}")
    public TicketDetail getTicket(@PathVariable String ticketId) {
        Ticket ticket = repository.findTicket(ticketId)
                .orElseThrow(() -> new TicketNotFoundException(ticketId));

        // The foreign key guarantees the customer exists
        Customer customer = repository.findCustomer(ticket.customerId()).orElseThrow();
        Order order = ticket.orderId() == null ? null
                : repository.findOrder(ticket.orderId()).orElse(null);

        return new TicketDetail(ticket, customer, order);
    }
}
