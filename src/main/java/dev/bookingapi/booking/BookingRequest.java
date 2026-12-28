package dev.bookingapi.booking;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public record BookingRequest(
        @NotNull UUID resourceId,

        @NotNull Instant startsAt,

        @NotNull Instant endsAt,

        @NotBlank @Size(max = 200)
        @Pattern(regexp = "\\P{Cc}*", message = "must not contain control characters")
        @Schema(example = "Amina Khatun") String customerName,

        @NotBlank @Size(max = 200)
        @Pattern(regexp = "\\P{Cc}*", message = "must not contain control characters")
        @Schema(example = "amina@example.com", description = "Phone number or email") String customerContact) {
}
