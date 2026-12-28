package dev.bookingapi.booking;

import dev.bookingapi.booking.SlotsResponse.Slot;
import dev.bookingapi.resource.Interval;
import dev.bookingapi.resource.Resource;
import dev.bookingapi.resource.ResourceResponse;
import dev.bookingapi.resource.ResourceService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * PostgreSQL decides whether a time is free, through the booking_no_overlap constraint. The resource lock
 * is not what prevents double bookings: it stops simultaneous inserts from deadlocking on that constraint.
 */
@Service
@Transactional
public class BookingService {

    private static final String KEY_REUSED = "This Idempotency-Key was already used for a different request.";
    private static final Duration FURTHEST_AHEAD = Duration.ofDays(3653); // ten years

    private final BookingRepository bookings;
    private final ResourceService resources;
    private final JsonMapper json;

    BookingService(BookingRepository bookings, ResourceService resources, JsonMapper json) {
        this.bookings = bookings;
        this.resources = resources;
        this.json = json;
    }

    public record Creation(BookingResponse booking, boolean replayed) {
    }

    /** With an idempotency key, repeating the same request returns the booking it created the first time. */
    public Creation create(UUID tenantId, BookingRequest request, String idempotencyKey) {
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 200)) {
            throw problem(HttpStatus.BAD_REQUEST, "Idempotency-Key must have 1 to 200 characters.");
        }
        Resource resource = resources.lock(tenantId, request.resourceId());
        var booking = new Booking(tenantId, request.resourceId(), request.startsAt(), request.endsAt(),
                request.customerName(), request.customerContact());
        if (idempotencyKey != null) {
            byte[] requestHash = hash(request);
            // Looked up under the lock, so a simultaneous twin has either finished or not started.
            Optional<Booking> original = bookings.findByTenantIdAndIdempotencyKey(tenantId, idempotencyKey);
            if (original.isPresent()) {
                if (!original.get().wasCreatedBy(requestHash)) {
                    throw problem(HttpStatus.UNPROCESSABLE_CONTENT, KEY_REUSED);
                }
                return new Creation(BookingResponse.from(original.get()), true);
            }
            booking.rememberRequest(idempotencyKey, requestHash);
        }
        requireBookable(resource, request.startsAt(), request.endsAt());
        return new Creation(save(booking), false);
    }

    @Transactional(readOnly = true)
    BookingResponse get(UUID tenantId, UUID id) {
        return BookingResponse.from(orNotFound(bookings.findByTenantIdAndId(tenantId, id)));
    }

    /** Bookings that start on this date in their own resource's time zone, cancelled ones included. */
    @Transactional(readOnly = true)
    List<BookingResponse> list(UUID tenantId, LocalDate date, UUID resourceId) {
        List<ResourceResponse> wanted = resourceId == null
                ? resources.list(tenantId) : List.of(resources.get(tenantId, resourceId));
        if (date.getYear() < 1970 || date.getYear() > 9999) {
            return List.of(); // beyond what the database can compare, and nothing can be booked there
        }
        Map<UUID, ZoneId> zones = wanted.stream()
                .collect(Collectors.toMap(ResourceResponse::id, resource -> ZoneId.of(resource.timeZone())));
        // A local date lies within a day either side of the UTC date, wherever the resource is.
        Instant from = date.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant to = date.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant();
        return bookings.findByTenantIdAndStartsAtBetweenOrderByStartsAtAscIdAsc(tenantId, from, to).stream()
                .filter(booking -> zones.containsKey(booking.getResourceId()))
                .filter(booking -> LocalDate.ofInstant(booking.getStartsAt(), zones.get(booking.getResourceId()))
                        .equals(date))
                .map(BookingResponse::from)
                .toList();
    }

    BookingResponse reschedule(UUID tenantId, UUID id, RescheduleRequest request) {
        Booking booking = orNotFound(bookings.findForUpdate(tenantId, id));
        if (booking.getStatus() == Booking.Status.CANCELLED) {
            throw problem(HttpStatus.CONFLICT, "This booking is cancelled and cannot be rescheduled.");
        }
        requireNotStarted(booking);
        requireBookable(resources.lock(tenantId, booking.getResourceId()), request.startsAt(), request.endsAt());
        booking.moveTo(request.startsAt(), request.endsAt());
        return save(booking);
    }

    BookingResponse cancel(UUID tenantId, UUID id) {
        Booking booking = orNotFound(bookings.findForUpdate(tenantId, id));
        if (booking.getStatus() != Booking.Status.CANCELLED) { // repeating a cancel is always safe
            requireNotStarted(booking);
            booking.cancel();
        }
        return BookingResponse.from(booking);
    }

    @Transactional(readOnly = true)
    public SlotsResponse freeSlots(UUID tenantId, UUID resourceId, LocalDate date) {
        Resource resource = resources.find(tenantId, resourceId);
        Instant now = Instant.now();
        // Also keeps absurd dates away from the time zone arithmetic and the database.
        LocalDate today = LocalDate.ofInstant(now, resource.getTimeZone());
        boolean bookable = resource.isActive()
                && !date.isBefore(today) && !date.isAfter(today.plusDays(FURTHEST_AHEAD.toDays()));
        List<Interval> open = bookable ? resource.openIntervals(date) : List.of();

        List<Slot> free = new ArrayList<>();
        if (!open.isEmpty()) {
            List<Booking> booked = bookings.findActiveBetween(
                    tenantId, resourceId, open.getFirst().start(), open.getLast().end());
            Duration length = Duration.ofMinutes(resource.getSlotMinutes());
            Instant start = open.getFirst().start();
            for (Interval window : open) {
                // When the clocks go back, a window can start before the previous one has ended.
                start = start.isAfter(window.start()) ? start : window.start();
                for (Instant end = start.plus(length); !end.isAfter(window.end()); end = start.plus(length)) {
                    var slot = new Slot(start, end);
                    if (start.isAfter(now) && !start.isAfter(now.plus(FURTHEST_AHEAD))
                            && booked.stream().noneMatch(slot::overlaps)) {
                        free.add(slot);
                    }
                    start = end;
                }
            }
        }
        return new SlotsResponse(date, resource.getTimeZone().getId(), free);
    }

    private BookingResponse save(Booking booking) {
        try {
            return BookingResponse.from(bookings.saveAndFlush(booking));
        } catch (DataIntegrityViolationException e) {
            String cause = NestedExceptionUtils.getMostSpecificCause(e).getMessage();
            if (cause.contains("booking_no_overlap")) {
                throw problem(HttpStatus.CONFLICT, "This time is already booked. Choose another slot.");
            }
            // Same key, same moment, but another resource and so another lock: it cannot be the same request.
            if (cause.contains("booking_idempotency_key")) {
                throw problem(HttpStatus.UNPROCESSABLE_CONTENT, KEY_REUSED);
            }
            throw e;
        }
    }

    /** Keeps what happened on record: a missed appointment cannot be moved or cancelled afterwards. */
    private static void requireNotStarted(Booking booking) {
        if (!booking.getStartsAt().isAfter(Instant.now())) {
            throw problem(HttpStatus.CONFLICT, "This booking has already started and cannot be changed.");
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

    /** Hashes the parsed request, so spacing, field order and time offsets make no difference. */
    private byte[] hash(BookingRequest request) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(request));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java platform must provide SHA-256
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
