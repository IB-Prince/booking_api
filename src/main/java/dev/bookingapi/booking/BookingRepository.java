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

    @Query("""
            select b from Booking b
            where b.tenantId = :tenantId and b.resourceId = :resourceId and b.status <> CANCELLED
              and b.startsAt < :end and b.endsAt > :start""")
    List<Booking> findActiveBetween(UUID tenantId, UUID resourceId, Instant start, Instant end);

    List<Booking> findByTenantIdAndStartsAtBetweenOrderByStartsAtAscIdAsc(UUID tenantId, Instant from, Instant to);

    /** Holds the row until the transaction ends, so a reschedule cannot undo a simultaneous cancel. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.tenantId = :tenantId and b.id = :id")
    Optional<Booking> findForUpdate(UUID tenantId, UUID id);
}
