-- Step 6: approval-gated tool actions.

-- The tools the agent knows about, loaded from data/tool_actions.json on every start.
CREATE TABLE tool_catalog (
    tool_name               VARCHAR(60) PRIMARY KEY,
    description             TEXT        NOT NULL,
    risk_level              VARCHAR(10) NOT NULL CHECK (risk_level IN ('low', 'medium', 'high')),
    requires_human_approval BOOLEAN     NOT NULL,
    allowed_categories      JSONB       NOT NULL,
    required_fields         JSONB       NOT NULL,
    max_amount_inr          NUMERIC(12, 2)
);

-- An action a person asked for. The server builds the payload from the order record.
-- approval_required -> approved -> executed, or approval_required -> rejected.
CREATE TABLE tool_actions (
    action_id           UUID         PRIMARY KEY,
    ticket_id           VARCHAR(40)  NOT NULL REFERENCES tickets,
    order_id            VARCHAR(40)  NOT NULL REFERENCES orders,
    tool_name           VARCHAR(60)  NOT NULL REFERENCES tool_catalog,
    status              VARCHAR(20)  NOT NULL
                        CHECK (status IN ('approval_required', 'approved', 'rejected', 'executed')),
    reason              TEXT         NOT NULL,
    payload             JSONB        NOT NULL,
    -- Retrying with the same key never creates a second action
    idempotency_key     VARCHAR(100) NOT NULL UNIQUE,
    -- SHA-256 of the request, to tell a true retry from a different request reusing the key
    request_fingerprint CHAR(64)     NOT NULL,
    requested_by        VARCHAR(100) NOT NULL,
    requested_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    result              JSONB,
    executed_by         VARCHAR(100),
    executed_at         TIMESTAMPTZ,
    -- An executed action always has its result, and only an executed one has a result
    CHECK ((status = 'executed') = (result IS NOT NULL AND executed_by IS NOT NULL AND executed_at IS NOT NULL))
);

-- Only one live action per order: a new one is possible only after the old one is rejected
CREATE UNIQUE INDEX tool_actions_one_live_per_order
    ON tool_actions (order_id)
    WHERE status IN ('approval_required', 'approved', 'executed');

CREATE INDEX tool_actions_ticket_idx ON tool_actions (ticket_id, requested_at);

-- The human decision on an action: who, when and why. One decision per action.
CREATE TABLE approvals (
    approval_id UUID         PRIMARY KEY,
    action_id   UUID         NOT NULL UNIQUE REFERENCES tool_actions,
    decision    VARCHAR(10)  NOT NULL CHECK (decision IN ('approved', 'rejected')),
    reviewer    VARCHAR(100) NOT NULL,
    reason      TEXT         NOT NULL,
    decided_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Drafts now carry the actions the rules allowed (recommendations only, nothing is created)
ALTER TABLE drafts ADD COLUMN recommended_actions JSONB NOT NULL DEFAULT '[]';
