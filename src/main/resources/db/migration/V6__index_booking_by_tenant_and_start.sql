-- For listing one day of a tenant's bookings.
CREATE INDEX booking_by_tenant_and_start ON booking (tenant_id, starts_at);
