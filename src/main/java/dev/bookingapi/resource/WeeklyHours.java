package dev.bookingapi.resource;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DayOfWeek;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** The whole week, in the resource's own time zone. Used for both the request and the response. */
public record WeeklyHours(@NotNull @Size(max = 100) List<@NotNull @Valid Window> windows) {

    public record Window(
            @NotNull DayOfWeek day,

            @NotNull @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d", message = "must be a time from 00:00 to 23:59")
            @Schema(example = "09:00") String opens,

            @NotNull @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d|24:00", message = "must be a time from 00:00 to 24:00")
            @Schema(example = "17:00") String closes) {
    }

    static WeeklyHours from(Collection<OpeningHours> hours) {
        return new WeeklyHours(hours.stream()
                .sorted(Comparator.comparingInt(OpeningHours::dayOfWeek).thenComparingInt(OpeningHours::opensMinute))
                .map(h -> new Window(DayOfWeek.of(h.dayOfWeek()), format(h.opensMinute()), format(h.closesMinute())))
                .toList());
    }

    List<OpeningHours> toOpeningHours() {
        return windows.stream()
                .map(w -> new OpeningHours(w.day().getValue(), parse(w.opens()), parse(w.closes())))
                .sorted(Comparator.comparingInt(OpeningHours::dayOfWeek).thenComparingInt(OpeningHours::opensMinute))
                .toList();
    }

    // LocalTime cannot represent 24:00, so times are converted by hand.
    private static int parse(String time) {
        return Integer.parseInt(time.substring(0, 2)) * 60 + Integer.parseInt(time.substring(3));
    }

    private static String format(int minutes) {
        return "%02d:%02d".formatted(minutes / 60, minutes % 60);
    }
}
