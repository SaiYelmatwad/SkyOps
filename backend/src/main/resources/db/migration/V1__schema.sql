CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE gate (
    id       BIGSERIAL PRIMARY KEY,
    code     VARCHAR(10) NOT NULL UNIQUE,
    terminal VARCHAR(10) NOT NULL
);

CREATE TABLE gate_assignment (
    id            BIGSERIAL PRIMARY KEY,
    gate_id       BIGINT      NOT NULL REFERENCES gate (id),
    flight_number VARCHAR(12) NOT NULL,
    start_time    TIMESTAMPTZ NOT NULL,
    end_time      TIMESTAMPTZ NOT NULL,
    CONSTRAINT valid_range CHECK (end_time > start_time),
    -- Final safety net: the database refuses two overlapping slots on one gate.
    CONSTRAINT no_gate_overlap EXCLUDE USING gist (
        gate_id WITH =,
        tstzrange(start_time, end_time) WITH &&
    )
);

CREATE INDEX idx_assignment_gate_start ON gate_assignment (gate_id, start_time);
