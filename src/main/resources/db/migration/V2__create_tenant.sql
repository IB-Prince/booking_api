CREATE TABLE tenant (
    id           uuid PRIMARY KEY,
    name         text  NOT NULL CHECK (name ~ '\S' AND length(name) <= 200),
    -- SHA-256 of the API key. The key itself is never stored.
    api_key_hash bytea NOT NULL UNIQUE CHECK (octet_length(api_key_hash) = 32)
);
