package dev.bookingapi.booking;

import static dev.bookingapi.Api.expectProblem;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import dev.bookingapi.Api;
import dev.bookingapi.IntegrationTest;
import dev.bookingapi.tenant.TenantService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;

/** The resource is open 09:00 to 17:00 UTC on Mondays. Times below are on a Monday at least a week away. */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class BookingApiTest {

    private static final String BOOKINGS = "/api/v1/bookings";
    private static final String TAKEN = "This time is already booked. Choose another slot.";
    private static final LocalDate MONDAY =
            LocalDate.now(ZoneOffset.UTC).plusWeeks(1).with(TemporalAdjusters.next(DayOfWeek.MONDAY));

    @Autowired
    RestTestClient client;

    @Autowired
    TenantService tenants;

    @Autowired
    JdbcTemplate jdbc;

    @LocalServerPort
    int port;

    Api clinic;
    Api salon;
    String doctor;
    String doctorId;

    @BeforeEach
    void createDoctor() {
        clinic = new Api(client, tenants.create("Booking test clinic"));
        salon = new Api(client, tenants.create("Booking test salon"));
        doctor = clinic.create("/api/v1/resources", """
                {"name": "Dr Rahman", "timeZone": "UTC", "slotMinutes": 30}""");
        doctorId = idOf(doctor);
        clinic.send(PUT, doctor + "/opening-hours", """
                {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}""").expectStatus().isOk();
    }

    @Test
    void createsAndReadsABooking() {
        String booking = clinic.create(BOOKINGS, booking("10:00", "10:30"));

        clinic.get(booking).expectStatus().isOk().expectBody()
                .jsonPath("$.id").isEqualTo(idOf(booking))
                .jsonPath("$.resourceId").isEqualTo(doctorId)
                .jsonPath("$.startsAt").isEqualTo(MONDAY + "T10:00:00Z")
                .jsonPath("$.endsAt").isEqualTo(MONDAY + "T10:30:00Z")
                .jsonPath("$.status").isEqualTo("CONFIRMED")
                .jsonPath("$.customerName").isEqualTo("Amina Khatun")
                .jsonPath("$.customerContact").isEqualTo("+8801700000000");
    }

    @Test
    void oneHundredSimultaneousRequestsForOneSlotGiveOneBooking() throws Exception {
        int requests = 100;
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + BOOKINGS))
                .header("X-API-Key", clinic.key()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(booking("10:00", "10:30"))).build();
        var ready = new CountDownLatch(requests);
        var go = new CountDownLatch(1);
        var responses = new ArrayList<Future<HttpResponse<String>>>();

        try (var http = HttpClient.newHttpClient(); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                responses.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    return http.send(request, HttpResponse.BodyHandlers.ofString());
                }));
            }
            ready.await();
            go.countDown();
        }

        var results = new ArrayList<HttpResponse<String>>();
        for (var response : responses) {
            results.add(response.get());
        }
        assertThat(results.stream().collect(groupingBy(HttpResponse::statusCode, counting())))
                .isEqualTo(Map.of(201, 1L, 409, 99L));
        assertThat(results).filteredOn(r -> r.statusCode() == 409).allMatch(r -> r.body().contains(TAKEN));
        assertThat(jdbc.queryForObject("select count(*) from booking where resource_id = ?::uuid",
                Integer.class, doctorId)).isEqualTo(1);
    }

    @Test
    void backToBackBookingsAreAllowed() {
        clinic.create(BOOKINGS, booking("10:00", "10:30"));
        clinic.create(BOOKINGS, booking("10:30", "11:00"));
        clinic.create(BOOKINGS, booking("09:30", "10:00"));
    }

    @ParameterizedTest
    @CsvSource({"10:00,11:00", "09:30,10:01", "10:59,11:30", "10:15,10:45", "09:30,11:30"})
    void overlappingBookingsAreRejected(String start, String end) {
        clinic.create(BOOKINGS, booking("10:00", "11:00"));
        expectProblem(clinic.send(POST, BOOKINGS, booking(start, end)), 409, TAKEN);
    }

    @Test
    void sameTimeOnAnotherResourceIsAllowed() {
        clinic.create(BOOKINGS, booking("10:00", "10:30"));
        String other = clinic.create("/api/v1/resources", """
                {"name": "Dr Karim", "timeZone": "UTC", "slotMinutes": 30}""");
        clinic.send(PUT, other + "/opening-hours", """
                {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}""").expectStatus().isOk();
        clinic.create(BOOKINGS, booking("10:00", "10:30").replace(doctorId, idOf(other)));
    }

    @Test
    void cancellingFreesTheSlotAndCanBeRepeated() {
        String booking = clinic.create(BOOKINGS, booking("10:00", "10:30"));
        for (int i = 0; i < 2; i++) {
            clinic.send(POST, booking + "/cancel", "").expectStatus().isOk()
                    .expectBody().jsonPath("$.status").isEqualTo("CANCELLED");
        }
        clinic.create(BOOKINGS, booking("10:00", "10:30"));
    }

    @Test
    void reschedulingMovesTheBookingAndFreesTheOldTime() {
        String booking = clinic.create(BOOKINGS, booking("10:00", "11:00"));

        // Overlaps its own old time, which must not count as a conflict.
        clinic.send(PATCH, booking, times("10:30", "11:30")).expectStatus().isOk().expectBody()
                .jsonPath("$.startsAt").isEqualTo(MONDAY + "T10:30:00Z")
                .jsonPath("$.endsAt").isEqualTo(MONDAY + "T11:30:00Z")
                .jsonPath("$.customerName").isEqualTo("Amina Khatun");

        clinic.create(BOOKINGS, booking("10:00", "10:30"));
    }

    @Test
    void reschedulingOntoATakenTimeChangesNothing() {
        clinic.create(BOOKINGS, booking("10:00", "10:30"));
        String booking = clinic.create(BOOKINGS, booking("14:00", "14:30"));

        expectProblem(clinic.send(PATCH, booking, times("10:15", "10:45")), 409, TAKEN);

        clinic.get(booking).expectBody().jsonPath("$.startsAt").isEqualTo(MONDAY + "T14:00:00Z");
    }

    @Test
    void cancelledBookingCannotBeRescheduled() {
        String booking = clinic.create(BOOKINGS, booking("10:00", "10:30"));
        clinic.send(POST, booking + "/cancel", "").expectStatus().isOk();
        expectProblem(clinic.send(PATCH, booking, times("11:00", "11:30")), 409,
                "This booking is cancelled and cannot be rescheduled.");
    }

    @ParameterizedTest
    @CsvSource({"08:30,09:30", "16:30,17:30", "18:00,18:30"})
    void timeOutsideOpeningHoursIsRejected(String start, String end) {
        String detail = "The resource is not open for the whole of this time.";
        expectProblem(clinic.send(POST, BOOKINGS, booking(start, end)), 422, detail);
        String booking = clinic.create(BOOKINGS, booking("10:00", "10:30"));
        expectProblem(clinic.send(PATCH, booking, times(start, end)), 422, detail);
    }

    @Test
    void pastAndFarFutureTimesAreRejected() {
        String body = booking("10:00", "10:30");
        expectProblem(clinic.send(POST, BOOKINGS, body.replace(MONDAY.toString(), "2020-01-06")), 422,
                "Bookings must start in the future.");
        expectProblem(clinic.send(POST, BOOKINGS, body.replace(MONDAY.toString(), "+999999-01-04")), 422,
                "Bookings can be made up to 10 years ahead.");
    }

    @Test
    void inactiveResourceCannotBeBooked() {
        clinic.send(PUT, doctor, """
                {"name": "Dr Rahman", "timeZone": "UTC", "slotMinutes": 30, "active": false}""").expectStatus().isOk();
        expectProblem(clinic.send(POST, BOOKINGS, booking("10:00", "10:30")), 422,
                "This resource is not taking bookings.");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "not json",
            """
            {"resourceId": "%s", "startsAt": "%sT10:00:00Z", "endsAt": "%sT10:00:00Z", "customerName": "A", "customerContact": "B"}""",
            """
            {"resourceId": "%s", "startsAt": "%sT10:00:01Z", "endsAt": "%sT10:30:00Z", "customerName": "A", "customerContact": "B"}""",
            """
            {"resourceId": "%s", "startsAt": "%sT10:00:00Z", "endsAt": "%sT10:30:00Z", "customerName": " ", "customerContact": "B"}""",
            """
            {"resourceId": "%s", "startsAt": "%sT10:00:00Z", "endsAt": "%sT10:30:00Z", "customerName": "A"}"""})
    void invalidBookingIsRejected(String body) {
        clinic.send(POST, BOOKINGS, body.formatted(doctorId, MONDAY, MONDAY)).expectStatus().isBadRequest();
    }

    @Test
    void anotherTenantCannotTouchABookingOrBookTheResource() {
        String booking = clinic.create(BOOKINGS, booking("10:00", "10:30"));

        expectProblem(salon.get(booking), 404, "Booking not found");
        expectProblem(salon.send(PATCH, booking, times("11:00", "11:30")), 404, "Booking not found");
        expectProblem(salon.send(POST, booking + "/cancel", ""), 404, "Booking not found");
        expectProblem(salon.send(POST, BOOKINGS, booking("12:00", "12:30")), 404, "Resource not found");

        clinic.get(booking).expectBody()
                .jsonPath("$.status").isEqualTo("CONFIRMED")
                .jsonPath("$.startsAt").isEqualTo(MONDAY + "T10:00:00Z");
    }

    @Test
    void databaseItselfRejectsOverlapsAndCrossTenantRows() {
        UUID clinicId = tenantOf(doctorId);
        insert(clinicId, "10:00", "10:30", "CONFIRMED");
        insert(clinicId, "10:30", "11:00", "CONFIRMED");
        insert(clinicId, "10:00", "10:30", "CANCELLED");

        assertThatThrownBy(() -> insert(clinicId, "10:29", "10:31", "CONFIRMED"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("booking_no_overlap");

        UUID salonId = tenantOf(idOf(salon.create("/api/v1/resources", """
                {"name": "Chair 1", "timeZone": "UTC", "slotMinutes": 30}""")));
        assertThatThrownBy(() -> insert(salonId, "12:00", "12:30", "CONFIRMED"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("foreign key");
    }

    @Test
    void customerDetailsAndConflictsStayOutOfTheLogs(CapturedOutput output) {
        int before = output.getAll().length();
        clinic.create(BOOKINGS, booking("10:00", "10:30"));
        clinic.send(POST, BOOKINGS, booking("10:00", "10:30")).expectStatus().isEqualTo(409);
        clinic.send(POST, BOOKINGS, booking("10:00", "10:30").replace("10:30:00Z", "nonsense")).expectStatus().isBadRequest();

        assertThat(output.getAll().substring(before)).doesNotContain("Amina", "+8801700000000", "\"level\":\"ERROR\"", "\"level\":\"WARN\"");
    }

    private String booking(String start, String end) {
        return """
                {"resourceId": "%s", "startsAt": "%sT%s:00Z", "endsAt": "%sT%s:00Z",
                 "customerName": "Amina Khatun", "customerContact": "+8801700000000"}"""
                .formatted(doctorId, MONDAY, start, MONDAY, end);
    }

    private static String times(String start, String end) {
        return """
                {"startsAt": "%sT%s:00Z", "endsAt": "%sT%s:00Z"}""".formatted(MONDAY, start, MONDAY, end);
    }

    private void insert(UUID tenantId, String start, String end, String status) {
        jdbc.update("""
                insert into booking (id, tenant_id, resource_id, starts_at, ends_at, status, customer_name, customer_contact)
                values (?, ?, ?::uuid, ?, ?, ?, 'A', 'B')""",
                UUID.randomUUID(), tenantId, doctorId, timestamp(start), timestamp(end), status);
    }

    private static Timestamp timestamp(String time) {
        return Timestamp.from(Instant.parse(MONDAY + "T" + time + ":00Z"));
    }

    private UUID tenantOf(String resourceId) {
        return jdbc.queryForObject("select tenant_id from resource where id = ?::uuid", UUID.class, resourceId);
    }

    private static String idOf(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
