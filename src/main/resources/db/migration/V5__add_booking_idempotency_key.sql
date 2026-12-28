ALTER TABLE booking
    ADD COLUMN idempotency_key text CHECK (length(idempotency_key) BETWEEN 1 AND 200),
    -- SHA-256 of the request, to notice a key reused for something else.
    ADD COLUMN request_hash bytea CHECK (octet_length(request_hash) = 32),
    ADD CHECK ((idempotency_key IS NULL) = (request_hash IS NULL)),
    ADD CONSTRAINT booking_idempotency_key UNIQUE (tenant_id, idempotency_key);
