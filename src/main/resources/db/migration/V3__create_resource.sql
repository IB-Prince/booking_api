CREATE TABLE resource (
    id           uuid PRIMARY KEY,
    tenant_id    uuid    NOT NULL REFERENCES tenant (id),
    name         text    NOT NULL CHECK (name <> '' AND length(name) <= 200),
    time_zone    text    NOT NULL,
    slot_minutes integer NOT NULL CHECK (slot_minutes BETWEEN 1 AND 1440),
    active       boolean NOT NULL,
    -- Target for composite foreign keys, so a child row cannot point at another tenant's resource.
    UNIQUE (tenant_id, id)
);

-- Weekly windows in the resource's local time, as minutes since midnight (1440 = 24:00).
CREATE TABLE opening_hours (
    resource_id   uuid    NOT NULL REFERENCES resource (id),
    day_of_week   integer NOT NULL CHECK (day_of_week BETWEEN 1 AND 7), -- ISO: 1 = Monday
    opens_minute  integer NOT NULL CHECK (opens_minute >= 0),
    closes_minute integer NOT NULL CHECK (closes_minute <= 1440),
    PRIMARY KEY (resource_id, day_of_week, opens_minute),
    CHECK (opens_minute < closes_minute),
    CONSTRAINT opening_hours_no_overlap EXCLUDE USING gist (
        resource_id WITH =,
        day_of_week WITH =,
        int4range(opens_minute, closes_minute) WITH &&
    )
);
