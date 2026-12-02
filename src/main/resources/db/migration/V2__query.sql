CREATE TABLE finance_query_run (
    id UUID PRIMARY KEY,
    owner_subject VARCHAR(240) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    ledger VARCHAR(128) NOT NULL DEFAULT '',
    period VARCHAR(64) NOT NULL DEFAULT '',
    asset_code VARCHAR(128) NOT NULL DEFAULT '',
    kind VARCHAR(40) NOT NULL
        CHECK (kind IN ('READ_ONLY', 'ASSET_CARD_TASK')),
    status VARCHAR(40) NOT NULL
        CHECK (status IN ('RUNNING', 'NEEDS_CLARIFICATION', 'SUCCEEDED', 'NO_DATA', 'FAILED')),
    release_id TEXT,
    template_key TEXT,
    template_version TEXT,
    evidence_json JSONB,
    response_json JSONB,
    http_status SMALLINT,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT finance_query_run_owner_idempotency
        UNIQUE (owner_subject, idempotency_key),
    CONSTRAINT finance_query_run_terminal_response
        CHECK (
            (status = 'RUNNING' AND response_json IS NULL AND http_status IS NULL)
            OR
            (status <> 'RUNNING' AND response_json IS NOT NULL
                AND http_status IS NOT NULL AND http_status BETWEEN 100 AND 599)
        )
);

CREATE INDEX finance_query_run_owner_created
    ON finance_query_run (owner_subject, created_at DESC);

CREATE TABLE finance_query_audit (
    id UUID PRIMARY KEY,
    query_id UUID REFERENCES finance_query_run(id),
    actor_subject VARCHAR(240) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    outcome VARCHAR(40) NOT NULL,
    code VARCHAR(80) NOT NULL,
    request_id VARCHAR(128),
    occurred_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX finance_query_audit_query_time
    ON finance_query_audit (query_id, occurred_at);
