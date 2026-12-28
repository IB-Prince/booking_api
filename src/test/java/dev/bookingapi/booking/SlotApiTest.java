package dev.bookingapi.booking;

import static dev.bookingapi.Api.expectProblem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import dev.bookingapi.Api;
import dev.bookingapi.IntegrationTest;
import dev.bookingapi.booking.SlotsResponse.Slot;
import dev.bookingapi.tenant.TenantService;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.time.zone.ZoneOffsetTransition;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class SlotApiTest {

    private static final LocalDate MONDAY =
            LocalDate.now(ZoneOffset.UTC).plusWeeks(1).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    @Autowired
    RestTestClient client;

    @Autowired
    TenantService tenants;

    @Autowired
    BookingService service;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactions;

    Api clinic;

    @BeforeEach
    void createClinic() {
        clinic = new Api(client, tenants.create("Slot test clinic"));
    }

    @Test
    void listsTheSlotsOfAnOrdinaryDayInLocalTime() {
        String doctor = resource("Asia/Dhaka", 30, window(MONDAY, "09:00", "10:30"), window(MONDAY, "14:00", "14:30"));

        SlotsResponse response = slots(doctor, MONDAY);

        assertThat(response.date()).isEqualTo(MONDAY);
        assertThat(response.timeZone()).isEqualTo("Asia/Dhaka");
        assertThat(response.slots()).containsExactly(
                slot("03:00", "03:30"), slot("03:30", "04:00"), slot("04:00", "04:30"), slot("08:00", "08:30"));
    }

    @Test
    void bookedSlotsDisappearAndCancelledOnesReturn() {
        String doctor = resource("UTC", 30, window(MONDAY, "09:00", "10:30"));
        String booking = book(doctor, slot("09:30", "10:00"));
        assertThat(slots(doctor, MONDAY).slots()).containsExactly(slot("09:00", "09:30"), slot("10:00", "10:30"));

        clinic.send(POST, booking + "/cancel", "").expectStatus().isOk();
        assertThat(slots(doctor, MONDAY).slots()).hasSize(3);
    }

    @Test
    void bookingThatCoversPartOfASlotHidesIt() {
        String doctor = resource("UTC", 30, window(MONDAY, "09:00", "11:00"));
        book(doctor, slot("09:45", "10:15"));
        assertThat(slots(doctor, MONDAY).slots()).containsExactly(slot("09:00", "09:30"), slot("10:30", "11:00"));
    }

    /** One transaction throughout, because PostgreSQL counts the rows read per connection. Rolled back at the end. */
    @Test
    void oldBookingsAreNotReadToFindFreeSlots() {
        String doctor = resource("UTC", 30, window(MONDAY, "09:00", "10:30"));
        book(doctor, slot("09:30", "10:00"));
        UUID id = UUID.fromString(doctor.substring(doctor.lastIndexOf('/') + 1));
        UUID tenant = jdbc.queryForObject("select tenant_id from resource where id = ?", UUID.class, id);

        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            jdbc.update("""
                    insert into booking (id, tenant_id, resource_id, starts_at, ends_at, status, customer_name, customer_contact)
                    select gen_random_uuid(), ?, ?, day, day + interval '30 minutes', 'CONFIRMED', 'A', 'B'
                    from generate_series(now() - interval '5000 hours', now() - interval '1 hour', interval '1 hour') day""",
                    tenant, id);
            jdbc.execute("analyze booking");

            long before = bookingRowsRead();
            List<Slot> free = service.freeSlots(tenant, id, MONDAY).slots();
            long read = bookingRowsRead() - before;

            assertThat(free).containsExactly(slot("09:00", "09:30"), slot("10:00", "10:30"));
            assertThat(read).isBetween(1L, 50L);
        });
    }

    @Test
    void leftoverTimeShorterThanASlotIsNotOffered() {
        String doctor = resource("UTC", 30, window(MONDAY, "09:00", "10:10"));
        assertThat(slots(doctor, MONDAY).slots()).containsExactly(slot("09:00", "09:30"), slot("09:30", "10:00"));
    }

    @Test
    void springChangeGivesTwoHoursForAThreeHourWindow() {
        ZoneOffsetTransition change = nextChange(true);
        LocalDate date = change.getDateTimeBefore().toLocalDate();
        String tutor = resource("America/New_York", 60, window(date, "01:00", "04:00"));

        assertThat(slots(tutor, date).slots()).containsExactly(hourFrom(change, -1), hourFrom(change, 0));
        everySlotCanBeBooked(tutor, date);
    }

    @Test
    void autumnChangeGivesFourHoursForAThreeHourWindow() {
        ZoneOffsetTransition change = nextChange(false);
        LocalDate date = change.getDateTimeBefore().toLocalDate();
        String tutor = resource("America/New_York", 60, window(date, "01:00", "04:00"));

        assertThat(slots(tutor, date).slots()).containsExactly(
                hourFrom(change, -1), hourFrom(change, 0), hourFrom(change, 1), hourFrom(change, 2));
        everySlotCanBeBooked(tutor, date);
    }

    /** 01:30 happens twice, so the first window ends after the second one starts. */
    @Test
    void autumnChangeNeverOffersOverlappingSlots() {
        LocalDate date = nextChange(false).getDateTimeBefore().toLocalDate();
        String tutor = resource("America/New_York", 30, window(date, "00:00", "01:30"), window(date, "01:30", "03:00"));

        List<Slot> slots = slots(tutor, date).slots();

        assertThat(slots).hasSize(8); // 00:00 to 03:00 lasts four real hours
        for (int i = 1; i < slots.size(); i++) {
            assertThat(slots.get(i).startsAt()).isAfterOrEqualTo(slots.get(i - 1).endsAt());
        }
        everySlotCanBeBooked(tutor, date);
    }

    @Test
    void slotsThatHaveStartedAreLeftOut() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String doctor = resource("UTC", 1, window(today, "00:00", "24:00"));
        Instant before = Instant.now();
        assertThat(slots(doctor, today).slots()).hasSizeLessThan(1440).allMatch(s -> s.startsAt().isAfter(before));
    }

    @Test
    void closedDaysInactiveResourcesAndUnbookableDatesHaveNoSlots() {
        String doctor = resource("UTC", 30, window(MONDAY, "09:00", "10:00"));
        assertThat(slots(doctor, MONDAY.plusDays(1)).slots()).isEmpty();
        assertThat(slots(doctor, MONDAY.minusYears(1).with(DayOfWeek.MONDAY)).slots()).isEmpty();
        assertThat(slots(doctor, MONDAY.plusYears(11).with(DayOfWeek.MONDAY)).slots()).isEmpty();
        assertThat(slots(doctor, LocalDate.MAX).slots()).isEmpty();
        assertThat(slots(doctor, LocalDate.MIN).slots()).isEmpty();

        clinic.send(PUT, doctor, """
                {"name": "Doctor", "timeZone": "UTC", "slotMinutes": 30, "active": false}""").expectStatus().isOk();
        assertThat(slots(doctor, MONDAY).slots()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "?date=", "?date=tomorrow", "?date=2027-02-30", "?date=01/02/2027"})
    void missingOrInvalidDateIsRejected(String query) {
        clinic.get(resource("UTC", 30) + "/slots" + query).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.status").isEqualTo(400);
    }

    @Test
    void anotherTenantCannotListSlots() {
        String doctor = resource("UTC", 30, window(MONDAY, "09:00", "10:00"));
        var salon = new Api(client, tenants.create("Slot test salon"));
        expectProblem(salon.get(doctor + "/slots?date=" + MONDAY), 404, "Resource not found");
    }

    private long bookingRowsRead() {
        return jdbc.queryForObject("""
                select seq_tup_read + idx_tup_fetch from pg_stat_xact_user_tables where relname = 'booking'""", Long.class);
    }

    private void everySlotCanBeBooked(String resource, LocalDate date) {
        slots(resource, date).slots().forEach(slot -> book(resource, slot));
        assertThat(slots(resource, date).slots()).isEmpty();
    }

    private SlotsResponse slots(String resource, LocalDate date) {
        return client.get().uri(resource + "/slots?date={date}", date).header("X-API-Key", clinic.key()).exchange()
                .expectStatus().isOk().expectBody(SlotsResponse.class).returnResult().getResponseBody();
    }

    private String book(String resource, Slot slot) {
        return clinic.create("/api/v1/bookings", """
                {"resourceId": "%s", "startsAt": "%s", "endsAt": "%s", "customerName": "A", "customerContact": "B"}"""
                .formatted(resource.substring(resource.lastIndexOf('/') + 1), slot.startsAt(), slot.endsAt()));
    }

    private String resource(String timeZone, int slotMinutes, String... windows) {
        String resource = clinic.create("/api/v1/resources", """
                {"name": "Doctor", "timeZone": "%s", "slotMinutes": %d}""".formatted(timeZone, slotMinutes));
        clinic.send(PUT, resource + "/opening-hours", "{\"windows\": [" + String.join(",", windows) + "]}")
                .expectStatus().isOk();
        return resource;
    }

    private static String window(LocalDate date, String opens, String closes) {
        return """
                {"day": "%s", "opens": "%s", "closes": "%s"}""".formatted(date.getDayOfWeek(), opens, closes);
    }

    private static Slot slot(String start, String end) {
        return new Slot(Instant.parse(MONDAY + "T" + start + ":00Z"), Instant.parse(MONDAY + "T" + end + ":00Z"));
    }

    private static Slot hourFrom(ZoneOffsetTransition change, int hours) {
        Instant start = change.getInstant().plus(Duration.ofHours(hours));
        return new Slot(start, start.plus(Duration.ofHours(1)));
    }

    /** The next time New York's clocks go forward or back, at least two days away. */
    private static ZoneOffsetTransition nextChange(boolean forward) {
        var rules = NEW_YORK.getRules();
        return Stream.iterate(rules.nextTransition(Instant.now().plus(Duration.ofDays(2))),
                        change -> rules.nextTransition(change.getInstant()))
                .filter(change -> change.isGap() == forward).findFirst().orElseThrow();
    }
}
