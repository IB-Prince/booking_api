package dev.bookingapi.resource;

import java.util.UUID;

public record ResourceResponse(UUID id, String name, String timeZone, int slotMinutes, boolean active) {

    static ResourceResponse from(Resource resource) {
        return new ResourceResponse(resource.getId(), resource.getName(), resource.getTimeZone().getId(),
                resource.getSlotMinutes(), resource.isActive());
    }
}
