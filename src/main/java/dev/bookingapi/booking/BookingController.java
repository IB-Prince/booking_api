package dev.bookingapi.booking;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/bookings")
@Tag(name = "Bookings")
class BookingController {

    private final BookingService service;

    BookingController(BookingService service) {
        this.service = service;
    }

    @PostMapping
    @Operation(summary = "Create a booking", description = """
            Returns 409 when the time is already booked. Send an Idempotency-Key to retry safely: repeating the
            same request returns 200 with the original booking and an Idempotency-Replayed header.""")
    ResponseEntity<BookingResponse> create(
            @AuthenticationPrincipal UUID tenantId, @Valid @RequestBody BookingRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        var creation = service.create(tenantId, request, idempotencyKey);
        BookingResponse created = creation.booking();
        if (creation.replayed()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(created);
        }
        return ResponseEntity.created(URI.create("/api/v1/bookings/" + created.id())).body(created);
    }

    @GetMapping("/{id}")
    BookingResponse get(@AuthenticationPrincipal UUID tenantId, @PathVariable UUID id) {
        return service.get(tenantId, id);
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Reschedule a booking", description = "Returns 409 when the new time is already booked.")
    BookingResponse reschedule(@AuthenticationPrincipal UUID tenantId, @PathVariable UUID id,
                               @Valid @RequestBody RescheduleRequest request) {
        return service.reschedule(tenantId, id, request);
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel a booking", description = "Safe to repeat.")
    BookingResponse cancel(@AuthenticationPrincipal UUID tenantId, @PathVariable UUID id) {
        return service.cancel(tenantId, id);
    }
}
