package dev.bookingapi.booking;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Every read takes a tenant id. There is deliberately no plain findById. */
interface BookingRepository extends Repository<Booking, UUID> {

    Booking saveAndFlush(Booking booking);

    Optional<Booking> findByTenantIdAndId(UUID tenantId, UUID id);

    Optional<Booking> findByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

    /**
     * Native, because JPQL has no range overlap operator. The range and the status condition must stay the same
     * as in the booking_no_overlap constraint, or PostgreSQL reads the resource's whole history instead of its index.
     */
    @Query(nativeQuery = true, value = """
            select * from booking
            where tenant_id = :tenantId and resource_id = :resourceId and status <> 'CANCELLED'
              and tstzrange(starts_at, ends_at, '[)')
                  && tstzrange(cast(:start as timestamptz), cast(:end as timestamptz), '[)')""")
    List<Booking> findActiveBetween(UUID tenantId, UUID resourceId, Instant start, Instant end);

    List<Booking> findByTenantIdAndStartsAtBetweenOrderByStartsAtAscIdAsc(UUID tenantId, Instant from, Instant to);

    /** Holds the row until the transaction ends, so a reschedule cannot undo a simultaneous cancel. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.tenantId = :tenantId and b.id = :id")
    Optional<Booking> findForUpdate(UUID tenantId, UUID id);
}
