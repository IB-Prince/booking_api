package dev.bookingapi.resource;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Every read takes a tenant id. There is deliberately no plain findById. */
interface ResourceRepository extends Repository<Resource, UUID> {

    Resource save(Resource resource);

    List<Resource> findByTenantIdOrderByNameAscIdAsc(UUID tenantId);

    Optional<Resource> findByTenantIdAndId(UUID tenantId, UUID id);

    /** Holds the row until the transaction ends, so changes to one resource happen one at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Resource r where r.tenantId = :tenantId and r.id = :id")
    Optional<Resource> findForUpdate(UUID tenantId, UUID id);
}
