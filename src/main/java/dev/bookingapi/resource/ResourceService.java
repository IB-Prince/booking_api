package dev.bookingapi.resource;

import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class ResourceService {

    private final ResourceRepository resources;

    ResourceService(ResourceRepository resources) {
        this.resources = resources;
    }

    public ResourceResponse create(UUID tenantId, ResourceRequest request) {
        var resource = new Resource(tenantId);
        apply(request, resource);
        return ResourceResponse.from(resources.save(resource));
    }

    @Transactional(readOnly = true)
    public List<ResourceResponse> list(UUID tenantId) {
        return resources.findByTenantIdOrderByNameAscIdAsc(tenantId).stream().map(ResourceResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public ResourceResponse get(UUID tenantId, UUID id) {
        return ResourceResponse.from(orNotFound(resources.findByTenantIdAndId(tenantId, id)));
    }

    ResourceResponse update(UUID tenantId, UUID id, ResourceRequest request) {
        Resource resource = orNotFound(resources.findForUpdate(tenantId, id));
        apply(request, resource);
        return ResourceResponse.from(resource);
    }

    @Transactional(readOnly = true)
    WeeklyHours getOpeningHours(UUID tenantId, UUID id) {
        return WeeklyHours.from(orNotFound(resources.findByTenantIdAndId(tenantId, id)).getOpeningHours());
    }

    public WeeklyHours replaceOpeningHours(UUID tenantId, UUID id, WeeklyHours week) {
        Resource resource = orNotFound(resources.findForUpdate(tenantId, id));
        List<OpeningHours> hours = week.toOpeningHours();
        rejectInvalidWindows(hours);
        resource.replaceOpeningHours(hours);
        return WeeklyHours.from(hours);
    }

    /** For use inside a transaction that the caller has already started. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Resource find(UUID tenantId, UUID id) {
        return orNotFound(resources.findByTenantIdAndId(tenantId, id));
    }

    /** Locks the resource until the caller's transaction ends, so its bookings are written one at a time. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Resource lock(UUID tenantId, UUID id) {
        return orNotFound(resources.findForUpdate(tenantId, id));
    }

    private static void apply(ResourceRequest request, Resource resource) {
        // The JDK also accepts offsets such as "+06:00", which know nothing about daylight saving.
        if (!ZoneId.getAvailableZoneIds().contains(request.timeZone())) {
            throw badRequest("timeZone must be an IANA time zone name such as Asia/Dhaka");
        }
        boolean active = request.active() == null ? resource.isActive() : request.active();
        resource.update(request.name(), ZoneId.of(request.timeZone()), request.slotMinutes(), active);
    }

    /** The database enforces the same rules; checking here gives the caller a clear message. */
    private static void rejectInvalidWindows(List<OpeningHours> sorted) {
        OpeningHours previous = null;
        for (OpeningHours current : sorted) {
            if (current.opensMinute() >= current.closesMinute()) {
                throw badRequest("A window must close after it opens. Split overnight hours at 24:00");
            }
            if (previous != null && previous.dayOfWeek() == current.dayOfWeek()
                    && current.opensMinute() < previous.closesMinute()) {
                throw badRequest("Windows on the same day must not overlap");
            }
            previous = current;
        }
    }

    private static Resource orNotFound(Optional<Resource> resource) {
        return resource.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Resource not found"));
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
