package dev.bookingapi.booking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Free slots of one local date. Times are UTC; the time zone lets a page show them as local times. */
public record SlotsResponse(LocalDate date, String timeZone, List<Slot> slots) {

    public record Slot(Instant startsAt, Instant endsAt) {

        boolean overlaps(Booking booking) {
            return booking.getStartsAt().isBefore(endsAt) && booking.getEndsAt().isAfter(startsAt);
        }
    }
}
