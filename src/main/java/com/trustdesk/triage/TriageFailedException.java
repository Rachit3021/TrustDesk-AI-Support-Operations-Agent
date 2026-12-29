package com.trustdesk.triage;

import com.trustdesk.ai.AiException;

import java.util.UUID;

/** The AI didn't give a usable answer. A failed run with this runId has already been saved. */
public class TriageFailedException extends RuntimeException {

    private final AiException.Kind kind;
    private final UUID runId;

    public TriageFailedException(AiException.Kind kind, UUID runId, String message) {
        super(message);
        this.kind = kind;
        this.runId = runId;
    }

    public AiException.Kind kind() {
        return kind;
    }

    public UUID runId() {
        return runId;
    }
}
