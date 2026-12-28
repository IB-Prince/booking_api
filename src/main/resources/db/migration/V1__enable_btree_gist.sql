-- Lets a GiST exclusion constraint compare plain columns (resource id) with "=" alongside range overlap.
CREATE EXTENSION IF NOT EXISTS btree_gist;
