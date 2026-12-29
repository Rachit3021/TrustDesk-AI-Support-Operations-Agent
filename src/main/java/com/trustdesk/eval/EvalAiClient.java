package com.trustdesk.eval;

import com.trustdesk.ai.AiClient;
import com.trustdesk.ai.AiException;
import com.trustdesk.ai.AiRequest;
import com.trustdesk.ai.AiResponse;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Wraps the real AI client for one eval run. It changes nothing in the request or reply. It:
 * - waits so that two calls start at least minInterval apart (OpenRouter: under 20 calls a minute),
 * - counts the calls, failed ones included, and adds up how long each call took (not the waiting),
 * - remembers which model names answered,
 * - remembers if the thread was interrupted (the app is stopping), so the runner stops instead of scoring the rest.
 * Used by one run on one thread at a time.
 */
final class EvalAiClient implements AiClient {

    private final AiClient delegate;
    private final long minIntervalNanos;
    private long lastStart;
    private int calls;
    private boolean interrupted;
    private long totalLatencyMs;
    private final Set<String> models = new LinkedHashSet<>();

    EvalAiClient(AiClient delegate, Duration minInterval) {
        this.delegate = delegate;
        this.minIntervalNanos = minInterval.toNanos();
    }

    /** 19 a minute keeps us under OpenRouter's free limit of 20, with the calls spread evenly. */
    static Duration intervalFor(int maxCallsPerMinute) {
        return maxCallsPerMinute <= 0 ? Duration.ZERO : Duration.ofMillis((60_000L + maxCallsPerMinute - 1) / maxCallsPerMinute);
    }

    @Override
    public AiResponse complete(AiRequest request) {
        waitForTurn();
        long start = System.nanoTime();
        lastStart = start;
        calls++;
        try {
            AiResponse response = delegate.complete(request);
            models.add(response.model());
            return response;
        } catch (AiException e) {
            if (e.model() != null) {
                models.add(e.model());
            }
            noteInterrupt();
            throw e;
        } finally {
            totalLatencyMs += (System.nanoTime() - start) / 1_000_000;
        }
    }

    private void waitForTurn() {
        if (calls == 0 || minIntervalNanos == 0) {
            return;
        }
        long waitNanos = lastStart + minIntervalNanos - System.nanoTime();
        if (waitNanos > 0) {
            try {
                Thread.sleep(Duration.ofNanos(waitNanos));
            } catch (InterruptedException e) {
                interrupted = true;
                throw new AiException(AiException.Kind.PROVIDER_ERROR, "The eval run was interrupted while waiting.");
            }
        }
    }

    /** Clears the thread's flag, or the database would refuse to save the trace and the run's ending. */
    private void noteInterrupt() {
        if (Thread.interrupted()) {
            interrupted = true;
        }
    }

    /** True once the app has asked this run to stop. */
    boolean interrupted() {
        noteInterrupt();
        return interrupted;
    }

    int calls() {
        return calls;
    }

    Integer averageLatencyMs() {
        return calls == 0 ? null : (int) (totalLatencyMs / calls);
    }

    String models() {
        return models.isEmpty() ? null : String.join(", ", models);
    }
}
