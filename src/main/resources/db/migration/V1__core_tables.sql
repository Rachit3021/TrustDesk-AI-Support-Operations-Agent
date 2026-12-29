CREATE TABLE customers (
    customer_id  VARCHAR(40) PRIMARY KEY,
    name         TEXT        NOT NULL,
    email        TEXT        NOT NULL,
    tier         VARCHAR(20) NOT NULL,
    country      VARCHAR(2)  NOT NULL,
    created_at   DATE        NOT NULL,
    verified     BOOLEAN     NOT NULL,
    tags         JSONB       NOT NULL
);

CREATE TABLE orders (
    order_id              VARCHAR(40)    PRIMARY KEY,
    customer_id           VARCHAR(40)    NOT NULL REFERENCES customers,
    status                VARCHAR(20)    NOT NULL,
    placed_at             DATE           NOT NULL,
    delivered_at          DATE,
    eligible_return_until DATE,
    total                 NUMERIC(12, 2) NOT NULL,
    currency              VARCHAR(3)     NOT NULL,
    payment_status        VARCHAR(20)    NOT NULL,
    tracking_number       VARCHAR(40),
    items                 JSONB          NOT NULL
);

CREATE TABLE tickets (
    ticket_id   VARCHAR(40) PRIMARY KEY,
    customer_id VARCHAR(40) NOT NULL REFERENCES customers,
    order_id    VARCHAR(40) REFERENCES orders,
    channel     VARCHAR(20) NOT NULL,
    subject     TEXT        NOT NULL,
    body        TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    status      VARCHAR(20) NOT NULL
);

CREATE TABLE knowledge_documents (
    doc_id      VARCHAR(60) PRIMARY KEY,
    title       TEXT        NOT NULL,
    content     TEXT        NOT NULL,
    source_path TEXT        NOT NULL,
    version     VARCHAR(20) NOT NULL,
    audience    TEXT        NOT NULL,
    trusted     BOOLEAN     NOT NULL
);
