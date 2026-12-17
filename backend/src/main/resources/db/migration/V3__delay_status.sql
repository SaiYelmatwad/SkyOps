ALTER TABLE gate_assignment
    ADD COLUMN status        VARCHAR(12) NOT NULL DEFAULT 'ON_TIME',
    ADD COLUMN delay_minutes INTEGER     NOT NULL DEFAULT 0 CHECK (delay_minutes >= 0);
