package com.trustdesk.action;

import com.trustdesk.auth.AuthUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * The who (requested_by, reviewer, executed_by) always comes from the token, never from the request body:
 * a "reviewer" field in the body is simply ignored.
 */
@RestController
public class ToolActionController {

    /** The only field a person sends to approve or reject: why. */
    public record DecisionRequest(String reason) {
    }

    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final ToolActionService service;

    public ToolActionController(ToolActionService service) {
        this.service = service;
    }

    /** 201 when a new action is created, 200 with Idempotent-Replayed: true when the same request is retried. */
    @PostMapping("/api/tool-actions")
    public ResponseEntity<ToolAction> request(@RequestBody ToolActionService.CreateRequest body,
                                              @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        ToolActionService.Outcome outcome = service.request(body, user);
        return respond(outcome, HttpStatus.CREATED);
    }

    @PostMapping("/api/tool-actions/{actionId}/approve")
    public ToolAction approve(@PathVariable UUID actionId, @RequestBody(required = false) DecisionRequest body,
                              @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        return service.approve(actionId, body == null ? null : body.reason(), user);
    }

    @PostMapping("/api/tool-actions/{actionId}/reject")
    public ToolAction reject(@PathVariable UUID actionId, @RequestBody(required = false) DecisionRequest body,
                             @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        return service.reject(actionId, body == null ? null : body.reason(), user);
    }

    @PostMapping("/api/tool-actions/{actionId}/cancel")
    public ToolAction cancel(@PathVariable UUID actionId, @RequestBody(required = false) DecisionRequest body,
                             @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        return service.cancel(actionId, body == null ? null : body.reason(), user);
    }

    @PostMapping("/api/tool-actions/{actionId}/execute")
    public ResponseEntity<ToolAction> execute(@PathVariable UUID actionId,
                                              @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        return respond(service.execute(actionId, user), HttpStatus.OK);
    }

    @GetMapping("/api/tool-actions/{actionId}")
    public ToolAction get(@PathVariable UUID actionId) {
        return service.get(actionId);
    }

    @GetMapping("/api/tickets/{ticketId}/tool-actions")
    public List<ToolAction> forTicket(@PathVariable String ticketId) {
        return service.forTicket(ticketId);
    }

    private static ResponseEntity<ToolAction> respond(ToolActionService.Outcome outcome, HttpStatus whenNew) {
        if (outcome.created()) {
            return ResponseEntity.status(whenNew).body(outcome.action());
        }
        return ResponseEntity.ok().header(REPLAYED_HEADER, "true").body(outcome.action());
    }
}
