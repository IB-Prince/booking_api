package dev.bookingapi.resource;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Something that can be booked: a doctor, a chair or a tutor. */
@Entity
class Resource {

    @Id
    @GeneratedValue
    private UUID id;

    private UUID tenantId;

    private String name;

    private ZoneId timeZone;

    private int slotMinutes;

    private boolean active = true;

    @ElementCollection
    @CollectionTable(name = "opening_hours", joinColumns = @JoinColumn(name = "resource_id"))
    private Set<OpeningHours> openingHours = new HashSet<>();

    protected Resource() {
    }

    Resource(UUID tenantId) {
        this.tenantId = tenantId;
    }

    void update(String name, ZoneId timeZone, int slotMinutes, boolean active) {
        this.name = name;
        this.timeZone = timeZone;
        this.slotMinutes = slotMinutes;
        this.active = active;
    }

    void replaceOpeningHours(Collection<OpeningHours> windows) {
        openingHours.clear();
        openingHours.addAll(windows);
    }

    UUID getId() {
        return id;
    }

    String getName() {
        return name;
    }

    ZoneId getTimeZone() {
        return timeZone;
    }

    int getSlotMinutes() {
        return slotMinutes;
    }

    boolean isActive() {
        return active;
    }

    Set<OpeningHours> getOpeningHours() {
        return openingHours;
    }
}
