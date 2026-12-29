package com.trustdesk.eval;

import com.trustdesk.auth.AuthUser;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

@RestController
public class EvalController {

    public record Started(UUID evalRunId, String status) {
    }

    private final EvalService service;

    public EvalController(EvalService service) {
        this.service = service;
    }

    /** 202 Accepted: the run has started in the background. 409 if one is already running. */
    @PostMapping("/api/eval-runs")
    public ResponseEntity<Started> start(@RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        UUID id = service.start(user);
        return ResponseEntity.accepted().location(URI.create("/api/eval-runs/" + id)).body(new Started(id, EvalRun.RUNNING));
    }

    @GetMapping("/api/eval-runs/latest")
    public EvalRun latest() {
        return service.latest();
    }

    @GetMapping("/api/eval-runs/{evalRunId}")
    public EvalRun get(@PathVariable UUID evalRunId) {
        return service.get(evalRunId);
    }

    @GetMapping(value = "/api/eval-runs/{evalRunId}/report", produces = "text/markdown;charset=UTF-8")
    public String report(@PathVariable UUID evalRunId) {
        return service.report(evalRunId);
    }
}
