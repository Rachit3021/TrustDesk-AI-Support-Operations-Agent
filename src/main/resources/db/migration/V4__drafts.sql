-- Reply drafts. Every draft belongs to one succeeded run (the trace explains how it was made).
-- generated: written by the AI and passed the output guard
-- refused:   the input guard flagged the message; a fixed refusal, no AI call
-- escalated: a fixed reply handed to a human (safety hazard, unsupported by policy, or rejected by the output guard)
CREATE TABLE drafts (
    draft_id        UUID        PRIMARY KEY,
    ticket_id       VARCHAR(40) NOT NULL REFERENCES tickets,
    run_id          UUID        NOT NULL UNIQUE,
    run_status      VARCHAR(20) NOT NULL DEFAULT 'succeeded' CHECK (run_status = 'succeeded'),
    status          VARCHAR(20) NOT NULL CHECK (status IN ('generated', 'refused', 'escalated')),
    body            TEXT        NOT NULL,
    citations       JSONB       NOT NULL DEFAULT '[]',
    should_escalate BOOLEAN     NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (run_id, run_status) REFERENCES agent_runs (run_id, status),
    -- refused and escalated drafts always go to a human
    CHECK (status = 'generated' OR should_escalate)
);

CREATE INDEX drafts_ticket_idx ON drafts (ticket_id, created_at);
