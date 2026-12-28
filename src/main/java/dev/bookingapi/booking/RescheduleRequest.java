package dev.bookingapi.booking;

import jakarta.validation.constraints.NotNull;
import java.time.Instant;

record RescheduleRequest(@NotNull Instant startsAt, @NotNull Instant endsAt) {
}
