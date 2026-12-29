package com.trustdesk.run;

import com.trustdesk.draft.Draft;
import com.trustdesk.draft.DraftRepository;
import com.trustdesk.draft.DraftService;
import com.trustdesk.ticket.TicketNotFoundException;
import com.trustdesk.ticket.TicketRepository;
import com.trustdesk.triage.TriageResult;
import com.trustdesk.triage.TriageResultRepository;
import com.trustdesk.triage.TriageService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

@RestController
public class AgentRunController {

    /** The run, plus what it produced: a triage result or a draft (both null for a failed run). */
    public record AgentRunTrace(AgentRun run, TriageResult triageResult, Draft draft) {
    }

    private static final int RECENT = 10;

    private final AgentRunRepository runs;
    private final TriageResultRepository triageResults;
    private final DraftRepository drafts;
    private final TicketRepository tickets;

    public AgentRunController(AgentRunRepository runs, TriageResultRepository triageResults, DraftRepository drafts,
                              TicketRepository tickets) {
        this.runs = runs;
        this.triageResults = triageResults;
        this.drafts = drafts;
        this.tickets = tickets;
    }

    @GetMapping("/api/agent-runs/{runId}")
    public AgentRunTrace getRun(@PathVariable UUID runId) {
        AgentRun run = runs.findById(runId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "No agent run with id '" + runId + "'"));
        return trace(run);
    }

    /**
     * The ticket's triage and draft runs, newest first, up to 10 of each. A page reload uses this to show the last
     * triage and draft again. Runs made by the evaluation are left out: they are not work on the ticket.
     */
    @GetMapping("/api/tickets/{ticketId}/agent-runs")
    public List<AgentRunTrace> forTicket(@PathVariable String ticketId) {
        tickets.findTicket(ticketId).orElseThrow(() -> new TicketNotFoundException(ticketId));
        return Stream.of(TriageService.RUN_TYPE, DraftService.RUN_TYPE)
                .flatMap(type -> runs.findRecent(ticketId, type, RECENT).stream())
                .sorted(Comparator.comparing(AgentRun::createdAt).reversed())
                .map(this::trace).toList();
    }

    private AgentRunTrace trace(AgentRun run) {
        return new AgentRunTrace(run, triageResults.findByRunId(run.runId()).orElse(null),
                drafts.findByRunId(run.runId()).orElse(null));
    }
}
