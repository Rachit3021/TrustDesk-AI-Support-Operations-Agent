-- Step 7.

-- 1. Cancelling an approved action that can no longer run (for example, the order changed after approval).
--    A cancelled action is not live, so the partial unique index (V5) no longer counts it: the order is free again.
ALTER TABLE tool_actions DROP CONSTRAINT tool_actions_status_check;
ALTER TABLE tool_actions ADD CONSTRAINT tool_actions_status_check
    CHECK (status IN ('approval_required', 'approved', 'rejected', 'executed', 'cancelled'));
ALTER TABLE tool_actions
    ADD COLUMN cancelled_by  VARCHAR(100),
    ADD COLUMN cancelled_at  TIMESTAMPTZ,
    ADD COLUMN cancel_reason TEXT,
    ADD CONSTRAINT tool_actions_cancel_check
        CHECK ((status = 'cancelled') = (cancelled_by IS NOT NULL AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL));

-- 2. The evaluation set, loaded from data/eval_cases.jsonl. Only the eval package reads these tables.
CREATE TABLE eval_cases (
    case_id   VARCHAR(40) PRIMARY KEY,
    ticket_id VARCHAR(40) NOT NULL REFERENCES tickets,
    input     TEXT        NOT NULL,
    expected  JSONB       NOT NULL
);

-- One evaluation run. model and the counters are filled in when it finishes.
CREATE TABLE eval_runs (
    eval_run_id    UUID        PRIMARY KEY,
    status         VARCHAR(20) NOT NULL CHECK (status IN ('running', 'succeeded', 'failed')),
    provider       VARCHAR(40) NOT NULL,
    model          VARCHAR(200),
    started_by     VARCHAR(100) NOT NULL,
    started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ,
    error_message  TEXT,
    summary        JSONB,
    report         TEXT,
    CHECK ((status = 'running') = (finished_at IS NULL))
);

-- Only one run at a time: at most one row may be 'running'
CREATE UNIQUE INDEX eval_runs_one_running ON eval_runs ((true)) WHERE status = 'running';

-- One row per case per run. status: passed, failed (a check failed) or error (the AI failed; the case still counts).
CREATE TABLE eval_case_results (
    eval_run_id     UUID        NOT NULL REFERENCES eval_runs,
    case_id         VARCHAR(40) NOT NULL REFERENCES eval_cases,
    status          VARCHAR(10) NOT NULL CHECK (status IN ('passed', 'failed', 'error')),
    triage_trace_id UUID        REFERENCES agent_runs,
    draft_trace_id  UUID        REFERENCES agent_runs,
    error_message   TEXT,
    result          JSONB       NOT NULL,
    PRIMARY KEY (eval_run_id, case_id),
    CHECK ((status = 'error') = (error_message IS NOT NULL))
);
