package com.trustdesk.triage;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TriageController {

    private final TriageService triageService;

    public TriageController(TriageService triageService) {
        this.triageService = triageService;
    }

    @PostMapping("/api/tickets/{ticketId}/triage")
    public TriageResponse triage(@PathVariable String ticketId) {
        return triageService.triage(ticketId);
    }
}
