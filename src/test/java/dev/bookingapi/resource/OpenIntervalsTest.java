package dev.bookingapi.resource;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** New York 2027: clocks jump 02:00 to 03:00 on 14 March, and go back 02:00 to 01:00 on 7 November. */
class OpenIntervalsTest {

    private static final LocalDate SPRING_FORWARD = LocalDate.of(2027, 3, 14);
    private static final LocalDate FALL_BACK = LocalDate.of(2027, 11, 7);
    private static final int SUNDAY = 7;

    @Test
    void ordinaryDayUsesLocalTime() {
        assertThat(newYork(9 * 60, 17 * 60).openIntervals(LocalDate.of(2027, 1, 3)))
                .containsExactly(interval("2027-01-03T14:00:00Z", "2027-01-03T22:00:00Z"));
    }

    @Test
    void closedOnOtherDays() {
        assertThat(newYork(9 * 60, 17 * 60).openIntervals(LocalDate.of(2027, 1, 4))).isEmpty();
    }

    @Test
    void midnightCloseIsTheStartOfTheNextDay() {
        assertThat(newYork(22 * 60, 24 * 60).openIntervals(LocalDate.of(2027, 1, 3)))
                .containsExactly(interval("2027-01-04T03:00:00Z", "2027-01-04T05:00:00Z"));
    }

    @Test
    void springForwardShortensTheWindowByAnHour() {
        assertThat(newYork(60, 4 * 60).openIntervals(SPRING_FORWARD))
                .containsExactly(interval("2027-03-14T06:00:00Z", "2027-03-14T08:00:00Z"));
    }

    @Test
    void openingTimeThatDoesNotExistMovesToTheClockChange() {
        assertThat(newYork(150, 5 * 60).openIntervals(SPRING_FORWARD))
                .containsExactly(interval("2027-03-14T07:00:00Z", "2027-03-14T09:00:00Z"));
    }

    @Test
    void windowInsideTheSkippedHourDisappears() {
        assertThat(newYork(120, 180).openIntervals(SPRING_FORWARD)).isEmpty();
    }

    @Test
    void fallBackLengthensTheWindowByAnHour() {
        assertThat(newYork(60, 4 * 60).openIntervals(FALL_BACK))
                .containsExactly(interval("2027-11-07T05:00:00Z", "2027-11-07T09:00:00Z"));
    }

    @Test
    void closingTimeThatHappensTwiceMeansTheSecondOne() {
        assertThat(newYork(0, 90).openIntervals(FALL_BACK))
                .containsExactly(interval("2027-11-07T04:00:00Z", "2027-11-07T06:30:00Z"));
    }

    @Test
    void openOnlyWhenOneWindowCoversTheWholeTime() {
        Resource resource = newYork(9 * 60, 12 * 60);
        resource.replaceOpeningHours(List.of(
                new OpeningHours(SUNDAY, 9 * 60, 12 * 60), new OpeningHours(SUNDAY, 13 * 60, 17 * 60)));

        assertThat(isOpen(resource, "2027-01-03T14:00:00Z", "2027-01-03T17:00:00Z")).isTrue();
        assertThat(isOpen(resource, "2027-01-03T18:00:00Z", "2027-01-03T18:30:00Z")).isTrue();
        assertThat(isOpen(resource, "2027-01-03T13:59:00Z", "2027-01-03T14:30:00Z")).isFalse();
        assertThat(isOpen(resource, "2027-01-03T16:30:00Z", "2027-01-03T18:30:00Z")).isFalse();
    }

    private static Resource newYork(int opensMinute, int closesMinute) {
        var resource = new Resource(UUID.randomUUID());
        resource.update("Tutor", ZoneId.of("America/New_York"), 30, true);
        resource.replaceOpeningHours(List.of(new OpeningHours(SUNDAY, opensMinute, closesMinute)));
        return resource;
    }

    private static boolean isOpen(Resource resource, String start, String end) {
        return resource.isOpen(Instant.parse(start), Instant.parse(end));
    }

    private static Interval interval(String start, String end) {
        return new Interval(Instant.parse(start), Instant.parse(end));
    }
}
