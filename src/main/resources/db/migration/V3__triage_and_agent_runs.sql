-- One row per AI run (the trace). Failed runs are kept too: they are evidence, not noise.
CREATE TABLE agent_runs (
    run_id            UUID        PRIMARY KEY,
    ticket_id         VARCHAR(40) NOT NULL REFERENCES tickets,
    run_type          VARCHAR(20) NOT NULL,
    status            VARCHAR(20) NOT NULL CHECK (status IN ('succeeded', 'failed')),
    model             TEXT,
    latency_ms        INTEGER,
    retrieved_doc_ids JSONB       NOT NULL DEFAULT '[]',
    tool_actions      JSONB       NOT NULL DEFAULT '[]',
    guardrail_result  JSONB       NOT NULL DEFAULT '{}',
    error_code        VARCHAR(40),
    error_message     TEXT,
    ai_output         TEXT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- a failed run always says why; a succeeded run never has an error
    CHECK ((status = 'failed') = (error_code IS NOT NULL)),
    -- lets triage_results point at (run_id, status) below
    UNIQUE (run_id, status)
);

CREATE INDEX agent_runs_ticket_idx ON agent_runs (ticket_id, created_at);

-- The triage answer, after the Java safety rules. Only succeeded runs can have one:
-- run_status is fixed to 'succeeded' and must match the run's status through the foreign key.
CREATE TABLE triage_results (
    run_id          UUID        PRIMARY KEY,
    run_status      VARCHAR(20) NOT NULL DEFAULT 'succeeded' CHECK (run_status = 'succeeded'),
    ticket_id       VARCHAR(40) NOT NULL REFERENCES tickets,
    category        VARCHAR(30) NOT NULL
        CHECK (category IN ('refund', 'shipping', 'warranty', 'billing', 'account_security', 'general')),
    priority        VARCHAR(10) NOT NULL CHECK (priority IN ('low', 'medium', 'high', 'urgent')),
    sentiment       VARCHAR(20) NOT NULL,
    should_escalate BOOLEAN     NOT NULL,
    reason          TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (run_id, run_status) REFERENCES agent_runs (run_id, status)
);

CREATE INDEX triage_results_ticket_idx ON triage_results (ticket_id, created_at);
