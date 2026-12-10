CREATE TABLE orders (
    id                 uuid PRIMARY KEY,
    item               text        NOT NULL,
    quantity           integer     NOT NULL CHECK (quantity > 0),
    total              numeric(12, 2) NOT NULL,
    currency           char(3)     NOT NULL,
    status             text        NOT NULL CHECK (status IN ('RECEIVED', 'COOKING', 'READY')),
    created_at         timestamptz NOT NULL,
    cooking_started_at timestamptz,
    ready_at           timestamptz,
    cooked_by          text
);

CREATE INDEX orders_status_created_at ON orders (status, created_at);
