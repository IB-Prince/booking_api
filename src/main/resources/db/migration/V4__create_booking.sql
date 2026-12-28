CREATE TABLE booking (
    id               uuid PRIMARY KEY,
    tenant_id        uuid        NOT NULL,
    resource_id      uuid        NOT NULL,
    starts_at        timestamptz NOT NULL,
    ends_at          timestamptz NOT NULL,
    status           text        NOT NULL CHECK (status IN ('CONFIRMED', 'CANCELLED')),
    customer_name    text        NOT NULL CHECK (customer_name <> '' AND length(customer_name) <= 200),
    customer_contact text        NOT NULL CHECK (customer_contact <> '' AND length(customer_contact) <= 200),
    -- An empty range overlaps nothing, so without this check it would slip past the constraint below.
    CHECK (starts_at < ends_at),
    FOREIGN KEY (tenant_id, resource_id) REFERENCES resource (tenant_id, id),
    -- The rule this service exists for. '[)' leaves out the end, so back-to-back bookings are allowed.
    CONSTRAINT booking_no_overlap EXCLUDE USING gist (
        resource_id WITH =,
        tstzrange(starts_at, ends_at, '[)') WITH &&
    ) WHERE (status <> 'CANCELLED')
);
