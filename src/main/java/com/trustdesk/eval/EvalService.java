package com.trustdesk.eval;

import com.trustdesk.ai.AiClient;
import com.trustdesk.ai.AiProperties;
import com.trustdesk.ai.MockAiClient;
import com.trustdesk.auth.AuthUser;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.web.ErrorResponseException;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Starts eval runs in the background and reads them back.
 * One run at a time is enforced by the database (a unique index allows only one 'running' row), so two clicks
 * at the same moment can't both start one. With OpenRouter, calls are spaced to stay under 20 a minute.
 */
@Service
public class EvalService {

    private final EvalRepository repository;
    private final EvalRunner runner;
    private final AiClient ai;
    private final String provider;
    private final int maxCallsPerMinute;
    private final ExecutorService background = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("eval-run-", 0).factory());
    /** The runs this app is really working on now. A "running" row that isn't here lost its runner. */
    private final Set<UUID> active = ConcurrentHashMap.newKeySet();

    public EvalService(EvalRepository repository, EvalRunner runner, AiClient ai, AiProperties aiProperties,
                       @Value("${trustdesk.eval.max-calls-per-minute:19}") int maxCallsPerMinute) {
        this.repository = repository;
        this.runner = runner;
        this.ai = ai;
        this.provider = aiProperties.provider() == null ? "" : aiProperties.provider().strip().toLowerCase(Locale.ROOT);
        this.maxCallsPerMinute = maxCallsPerMinute;
    }

    public UUID start(AuthUser user) {
        return start(user.name(), ai);
    }

    /** With a given AI client: the app's own, or a fake one in tests. Returns at once; the run goes on in the background. */
    UUID start(String startedBy, AiClient client) {
        UUID runId = UUID.randomUUID();
        active.add(runId); // before the row exists, so another request never takes this run for an abandoned one
        try {
            try {
                repository.insertRunning(runId, provider, startedBy);
            } catch (DuplicateKeyException e) {
                if (!failAbandonedRun()) {
                    throw e;
                }
                repository.insertRunning(runId, provider, startedBy);
            }
        } catch (DuplicateKeyException e) {
            active.remove(runId);
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                    "An evaluation run is already running. Wait for it to finish.");
            problem.setTitle("Eval run in progress");
            repository.findRunning().ifPresent(r -> problem.setProperty("running_eval_run_id", r.evalRunId()));
            throw new ErrorResponseException(HttpStatus.CONFLICT, problem, e);
        } catch (RuntimeException e) {
            active.remove(runId);
            throw e;
        }
        Duration interval = "openrouter".equals(provider) ? EvalAiClient.intervalFor(maxCallsPerMinute) : Duration.ZERO;
        EvalAiClient counted = new EvalAiClient(client, interval);
        boolean mockAi = client instanceof MockAiClient;
        try {
            background.submit(() -> {
                try {
                    runner.run(runId, counted, mockAi);
                } finally {
                    active.remove(runId);
                }
            });
        } catch (RuntimeException e) {
            active.remove(runId);
            repository.finish(runId, EvalRun.FAILED, null, null, null, "Could not start: " + e.getMessage());
            throw e;
        }
        return runId;
    }

    /**
     * A run whose ending could not be saved (the database was down, for example) stays "running" with nobody
     * working on it. Marks it failed. Returns false when the running run is a real one.
     */
    private boolean failAbandonedRun() {
        Optional<EvalRun> running = repository.findRunning();
        if (running.isEmpty()) {
            return true; // it finished a moment ago
        }
        UUID id = running.get().evalRunId();
        if (active.contains(id)) {
            return false;
        }
        repository.finish(id, EvalRun.FAILED, null, null, null, "Abandoned: nothing is working on this run any more.");
        return true;
    }

    public EvalRun get(UUID runId) {
        EvalRun run = repository.findRun(runId).orElseThrow(() -> notFound("No eval run with id '" + runId + "'."));
        return run.withCases(repository.findCases().size(), repository.findCaseResults(runId));
    }

    public EvalRun latest() {
        EvalRun run = repository.findLatestRun().orElseThrow(() -> notFound("No eval run yet. Start one with POST /api/eval-runs."));
        return run.withCases(repository.findCases().size(), repository.findCaseResults(run.evalRunId()));
    }

    public String report(UUID runId) {
        EvalRun run = repository.findRun(runId).orElseThrow(() -> notFound("No eval run with id '" + runId + "'."));
        return repository.findReport(runId).orElseThrow(() -> {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, EvalRun.RUNNING.equals(run.status())
                    ? "The run is still going. Try again when it has finished."
                    : "This run has no report: it failed (" + run.errorMessage() + ").");
            problem.setTitle("No report");
            problem.setProperty("status_of_run", run.status());
            return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        });
    }

    @PreDestroy
    void stop() {
        // A run cut off here stays 'running' and is marked failed at the next start (EvalStartupRecovery)
        background.shutdownNow();
    }

    private static ErrorResponseException notFound(String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, detail);
        problem.setTitle("Not found");
        return new ErrorResponseException(HttpStatus.NOT_FOUND, problem, null);
    }
}
