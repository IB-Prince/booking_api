package dev.bookingapi.booking;

import java.time.Instant;
import java.util.UUID;

public record BookingResponse(UUID id, UUID resourceId, Instant startsAt, Instant endsAt, Booking.Status status,
                       String customerName, String customerContact) {

    static BookingResponse from(Booking booking) {
        return new BookingResponse(booking.getId(), booking.getResourceId(), booking.getStartsAt(),
                booking.getEndsAt(), booking.getStatus(), booking.getCustomerName(), booking.getCustomerContact());
    }
}
