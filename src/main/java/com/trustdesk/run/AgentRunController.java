package com.trustdesk.run;

import com.trustdesk.draft.Draft;
import com.trustdesk.draft.DraftRepository;
import com.trustdesk.triage.TriageResult;
import com.trustdesk.triage.TriageResultRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
public class AgentRunController {

    /** The run, plus what it produced: a triage result or a draft (both null for a failed run). */
    public record AgentRunTrace(AgentRun run, TriageResult triageResult, Draft draft) {
    }

    private final AgentRunRepository runs;
    private final TriageResultRepository triageResults;
    private final DraftRepository drafts;

    public AgentRunController(AgentRunRepository runs, TriageResultRepository triageResults, DraftRepository drafts) {
        this.runs = runs;
        this.triageResults = triageResults;
        this.drafts = drafts;
    }

    @GetMapping("/api/agent-runs/{runId}")
    public AgentRunTrace getRun(@PathVariable UUID runId) {
        AgentRun run = runs.findById(runId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "No agent run with id '" + runId + "'"));
        return new AgentRunTrace(run, triageResults.findByRunId(runId).orElse(null),
                drafts.findByRunId(runId).orElse(null));
    }
}
