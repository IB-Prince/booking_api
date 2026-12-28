package dev.bookingapi.resource;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.zone.ZoneOffsetTransition;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Something that can be booked: a doctor, a chair or a tutor. */
@Entity
public class Resource {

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

    /** The opening windows of one local date as real time, in order, allowing for daylight saving. */
    public List<Interval> openIntervals(LocalDate date) {
        return openingHours.stream()
                .filter(window -> window.dayOfWeek() == date.getDayOfWeek().getValue())
                .map(window -> new Interval(
                        toInstant(date, window.opensMinute(), ZoneOffsetTransition::getOffsetBefore),
                        toInstant(date, window.closesMinute(), ZoneOffsetTransition::getOffsetAfter)))
                .filter(interval -> interval.start().isBefore(interval.end()))
                .sorted(Comparator.comparing(Interval::start))
                .toList();
    }

    /** True when a single opening window covers the whole time. */
    public boolean isOpen(Instant start, Instant end) {
        return openIntervals(LocalDate.ofInstant(start, timeZone)).stream()
                .anyMatch(open -> !start.isBefore(open.start()) && !end.isAfter(open.end()));
    }

    /**
     * A local time skipped by the clocks becomes the moment they change. A local time that happens twice
     * uses the given offset: the first one for opening, the second for closing.
     */
    private Instant toInstant(LocalDate date, int minute, Function<ZoneOffsetTransition, ZoneOffset> whenRepeated) {
        LocalDateTime local = date.atStartOfDay().plusMinutes(minute);
        ZoneOffsetTransition change = timeZone.getRules().getTransition(local);
        if (change == null) {
            return local.atZone(timeZone).toInstant();
        }
        return change.isGap() ? change.getInstant() : local.toInstant(whenRepeated.apply(change));
    }

    UUID getId() {
        return id;
    }

    String getName() {
        return name;
    }

    public ZoneId getTimeZone() {
        return timeZone;
    }

    public int getSlotMinutes() {
        return slotMinutes;
    }

    public boolean isActive() {
        return active;
    }

    Set<OpeningHours> getOpeningHours() {
        return openingHours;
    }
}
