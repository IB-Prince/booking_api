package dev.bookingapi.booking;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Resources")
class SlotController {

    private final BookingService service;

    SlotController(BookingService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/resources/{id}/slots")
    @Operation(summary = "List free slots", description = "The date is a day in the resource's own time zone.")
    SlotsResponse slots(@AuthenticationPrincipal UUID tenantId, @PathVariable UUID id,
                        @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate date) {
        return service.freeSlots(tenantId, id, date);
    }
}
