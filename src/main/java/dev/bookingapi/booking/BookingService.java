package dev.bookingapi.booking;

import dev.bookingapi.resource.Resource;
import dev.bookingapi.resource.ResourceService;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * PostgreSQL decides whether a time is free, through the booking_no_overlap constraint. The resource lock
 * is not what prevents double bookings: it stops simultaneous inserts from deadlocking on that constraint.
 */
@Service
@Transactional
class BookingService {

    private static final Duration FURTHEST_AHEAD = Duration.ofDays(3653); // ten years

    private final BookingRepository bookings;
    private final ResourceService resources;

    BookingService(BookingRepository bookings, ResourceService resources) {
        this.bookings = bookings;
        this.resources = resources;
    }

    BookingResponse create(UUID tenantId, BookingRequest request) {
        requireBookable(resources.lock(tenantId, request.resourceId()), request.startsAt(), request.endsAt());
        return save(new Booking(tenantId, request.resourceId(), request.startsAt(), request.endsAt(),
                request.customerName(), request.customerContact()));
    }

    @Transactional(readOnly = true)
    BookingResponse get(UUID tenantId, UUID id) {
        return BookingResponse.from(orNotFound(bookings.findByTenantIdAndId(tenantId, id)));
    }

    BookingResponse reschedule(UUID tenantId, UUID id, RescheduleRequest request) {
        Booking booking = orNotFound(bookings.findForUpdate(tenantId, id));
        if (booking.getStatus() == Booking.Status.CANCELLED) {
            throw problem(HttpStatus.CONFLICT, "This booking is cancelled and cannot be rescheduled.");
        }
        requireBookable(resources.lock(tenantId, booking.getResourceId()), request.startsAt(), request.endsAt());
        booking.moveTo(request.startsAt(), request.endsAt());
        return save(booking);
    }

    BookingResponse cancel(UUID tenantId, UUID id) {
        Booking booking = orNotFound(bookings.findForUpdate(tenantId, id));
        booking.cancel();
        return BookingResponse.from(booking);
    }

    private BookingResponse save(Booking booking) {
        try {
            return BookingResponse.from(bookings.saveAndFlush(booking));
        } catch (DataIntegrityViolationException e) {
            if (NestedExceptionUtils.getMostSpecificCause(e).getMessage().contains("booking_no_overlap")) {
                throw problem(HttpStatus.CONFLICT, "This time is already booked. Choose another slot.");
            }
            throw e;
        }
    }

    private static void requireBookable(Resource resource, Instant start, Instant end) {
        if (!start.isBefore(end)) {
            throw problem(HttpStatus.BAD_REQUEST, "endsAt must be after startsAt.");
        }
        if (!isWholeMinute(start) || !isWholeMinute(end)) {
            throw problem(HttpStatus.BAD_REQUEST, "startsAt and endsAt must be whole minutes.");
        }
        Instant now = Instant.now();
        if (!start.isAfter(now)) {
            throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "Bookings must start in the future.");
        }
        if (start.isAfter(now.plus(FURTHEST_AHEAD))) {
            throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "Bookings can be made up to 10 years ahead.");
        }
        if (!resource.isActive()) {
            throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "This resource is not taking bookings.");
        }
        if (!resource.isOpen(start, end)) {
            throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "The resource is not open for the whole of this time.");
        }
    }

    private static boolean isWholeMinute(Instant time) {
        return time.getNano() == 0 && time.getEpochSecond() % 60 == 0;
    }

    private static Booking orNotFound(Optional<Booking> booking) {
        return booking.orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "Booking not found"));
    }

    private static ResponseStatusException problem(HttpStatus status, String detail) {
        return new ResponseStatusException(status, detail);
    }
}
