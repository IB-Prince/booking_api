package dev.bookingapi.booking;

import static dev.bookingapi.Api.expectProblem;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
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

    @Autowired
    DataSource database;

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
        var results = sendAtOnce(Collections.nCopies(100, request(booking("10:00", "10:30"), null)));

        assertThat(statusCounts(results))
                .isEqualTo(Map.of(201, 1L, 409, 99L));
        assertThat(results).filteredOn(r -> r.statusCode() == 409).allMatch(r -> r.body().contains(TAKEN));
        assertThat(bookingCount()).isEqualTo(1);
    }

    /** Without a limit, a few requests waiting here would use up every connection and stop all tenants. */
    @Test
    void waitingForALockedResourceGivesUp() throws Exception {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            connection.createStatement().execute("select 1 from resource where id = '" + doctorId + "' for update");

            var response = send(HttpRequest.newBuilder(request(booking("10:00", "10:30"), "retry-1"), (name, value) -> true)
                    .timeout(Duration.ofSeconds(10)).build());

            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
            assertThat(response.headers().firstValue("Retry-After")).hasValue("1");
            connection.rollback();
        }
        // The failed attempt left nothing behind, so the same request now works.
        assertThat(send(request(booking("10:00", "10:30"), "retry-1")).statusCode()).isEqualTo(201);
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

    /** Holds the resource so the reschedule has to stop halfway, then cancels the same booking. */
    @Test
    void rescheduleCannotUndoASimultaneousCancel() throws Exception {
        String booking = clinic.create(BOOKINGS, booking("10:00", "10:30"));
        CompletableFuture<?> reschedule;
        CompletableFuture<?> cancel;
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            connection.createStatement().execute("select 1 from resource where id = '" + doctorId + "' for update");

            reschedule = CompletableFuture.runAsync(
                    () -> clinic.send(PATCH, booking, times("11:00", "11:30")).expectStatus().isOk());
            await().pollInterval(Duration.ofMillis(10)).until(() -> requestsWaitingForALock() == 1);
            cancel = CompletableFuture.runAsync(
                    () -> clinic.send(POST, booking + "/cancel", "").expectStatus().isOk());
            // The cancel must queue behind the reschedule. Without the booking lock it would finish here.
            await().pollInterval(Duration.ofMillis(10)).until(() -> cancel.isDone() || requestsWaitingForALock() == 2);
            connection.rollback();
        }
        reschedule.join();
        cancel.join();

        clinic.get(booking).expectBody()
                .jsonPath("$.status").isEqualTo("CANCELLED")
                .jsonPath("$.startsAt").isEqualTo(MONDAY + "T11:00:00Z");
    }

    @Test
    void startedBookingCannotBeRescheduledOrCancelled() {
        String booking = insertStartedAMinuteAgo("CONFIRMED");
        String before = clinic.get(booking).expectBody(String.class).returnResult().getResponseBody();
        String detail = "This booking has already started and cannot be changed.";

        expectProblem(clinic.send(PATCH, booking, times("11:00", "11:30")), 409, detail);
        expectProblem(clinic.send(POST, booking + "/cancel", ""), 409, detail);

        clinic.get(booking).expectBody(String.class).isEqualTo(before);
    }

    @Test
    void repeatingACancelStillWorksAfterTheStartTime() {
        clinic.send(POST, insertStartedAMinuteAgo("CANCELLED") + "/cancel", "").expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("CANCELLED");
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
    void listsTheDaysBookingsInOrderIncludingCancelledOnes() {
        String later = clinic.create(BOOKINGS, booking("14:00", "14:30"));
        String earlier = clinic.create(BOOKINGS, booking("09:00", "09:30"));
        clinic.send(POST, later + "/cancel", "").expectStatus().isOk();

        clinic.get(BOOKINGS + "?date=" + MONDAY).expectStatus().isOk().expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].id").isEqualTo(idOf(earlier))
                .jsonPath("$[0].customerName").isEqualTo("Amina Khatun")
                .jsonPath("$[1].id").isEqualTo(idOf(later))
                .jsonPath("$[1].status").isEqualTo("CANCELLED");
        expectNoBookings(clinic, "?date=" + MONDAY.plusDays(1));
        expectNoBookings(clinic, "?date=" + MONDAY.minusDays(1));
    }

    /** 20:00 UTC on Monday is already Tuesday in Dhaka and still Monday in New York. */
    @Test
    void listUsesEachResourcesOwnLocalDate() {
        String dhaka = bookingAtEightPmUtc("Asia/Dhaka", "TUESDAY", "02:00", "03:00");
        String newYork = bookingAtEightPmUtc("America/New_York", "MONDAY", "14:00", "17:00");

        clinic.get(BOOKINGS + "?date=" + MONDAY).expectBody()
                .jsonPath("$.length()").isEqualTo(1).jsonPath("$[0].id").isEqualTo(idOf(newYork));
        clinic.get(BOOKINGS + "?date=" + MONDAY.plusDays(1)).expectBody()
                .jsonPath("$.length()").isEqualTo(1).jsonPath("$[0].id").isEqualTo(idOf(dhaka));
    }

    @Test
    void listCanBeLimitedToOneResource() {
        clinic.create(BOOKINGS, booking("10:00", "10:30"));
        String other = clinic.create("/api/v1/resources", """
                {"name": "Dr Karim", "timeZone": "UTC", "slotMinutes": 30}""");

        clinic.get(BOOKINGS + "?date=" + MONDAY + "&resourceId=" + doctorId).expectBody()
                .jsonPath("$.length()").isEqualTo(1);
        expectNoBookings(clinic, "?date=" + MONDAY + "&resourceId=" + idOf(other));
        expectProblem(clinic.get(BOOKINGS + "?date=" + MONDAY + "&resourceId=" + UUID.randomUUID()),
                404, "Resource not found");
    }

    @Test
    void listShowsNothingOfAnotherTenant() {
        clinic.create(BOOKINGS, booking("10:00", "10:30"));
        expectNoBookings(salon, "?date=" + MONDAY);
        expectProblem(salon.get(BOOKINGS + "?date=" + MONDAY + "&resourceId=" + doctorId), 404, "Resource not found");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "?date=", "?date=monday", "?date=2027-02-30", "?date=2027-01-04&resourceId=x"})
    void listNeedsAValidDate(String query) {
        clinic.get(BOOKINGS + query).expectStatus().isBadRequest();
    }

    @Test
    void listCopesWithAbsurdDates() {
        for (LocalDate date : List.of(LocalDate.MIN, LocalDate.MAX)) {
            client.get().uri(BOOKINGS + "?date={date}", date).header("X-API-Key", clinic.key()).exchange()
                    .expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(0);
        }
    }

    private String bookingAtEightPmUtc(String timeZone, String day, String opens, String closes) {
        String resource = clinic.create("/api/v1/resources", """
                {"name": "Tutor", "timeZone": "%s", "slotMinutes": 30}""".formatted(timeZone));
        clinic.send(PUT, resource + "/opening-hours", """
                {"windows": [{"day": "%s", "opens": "%s", "closes": "%s"}]}""".formatted(day, opens, closes))
                .expectStatus().isOk();
        return clinic.create(BOOKINGS, booking("20:00", "20:30").replace(doctorId, idOf(resource)));
    }

    private static void expectNoBookings(Api tenant, String query) {
        tenant.get(BOOKINGS + query).expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(0);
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

    @Test
    void repeatedKeyReturnsTheOriginalBooking() throws Exception {
        String body = booking("10:00", "10:30");
        var first = send(request(body, "retry-1"));
        // The same moment written with another offset is still the same request.
        var second = send(request(body.replace("T10:00:00Z", "T16:00:00+06:00"), "retry-1"));

        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(first.headers().firstValue("Idempotency-Replayed")).isEmpty();
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(second.headers().firstValue("Idempotency-Replayed")).hasValue("true");
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(bookingCount()).isEqualTo(1);
    }

    @Test
    void replayShowsTheBookingAsItIsNow() throws Exception {
        String body = booking("10:00", "10:30");
        String booking = send(request(body, "retry-1")).headers().firstValue("Location").orElseThrow();
        clinic.send(POST, booking + "/cancel", "").expectStatus().isOk();
        clinic.send(PUT, doctor, """
                {"name": "Dr Rahman", "timeZone": "UTC", "slotMinutes": 30, "active": false}""").expectStatus().isOk();

        var replay = send(request(body, "retry-1"));

        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).contains(idOf(booking), "CANCELLED");
    }

    @Test
    void sameKeyWithADifferentBodyIsRejected() throws Exception {
        send(request(booking("10:00", "10:30"), "retry-1"));
        var different = send(request(booking("11:00", "11:30"), "retry-1"));

        assertThat(different.statusCode()).isEqualTo(422);
        assertThat(different.body()).contains("This Idempotency-Key was already used for a different request.");
        assertThat(bookingCount()).isEqualTo(1);
    }

    @Test
    void simultaneousRequestsWithOneKeyAllGetTheSameBooking() throws Exception {
        var results = sendAtOnce(Collections.nCopies(20, request(booking("10:00", "10:30"), "retry-1")));

        assertThat(statusCounts(results)).isEqualTo(Map.of(201, 1L, 200, 19L));
        assertThat(results).extracting(HttpResponse::body).containsOnly(results.getFirst().body());
        assertThat(bookingCount()).isEqualTo(1);
    }

    @Test
    void simultaneousDifferentRequestsWithOneKeyGiveOneBooking() throws Exception {
        var requests = new ArrayList<HttpRequest>();
        for (int i = 0; i < 10; i++) {
            String other = clinic.create("/api/v1/resources", """
                    {"name": "Doctor", "timeZone": "UTC", "slotMinutes": 30}""");
            clinic.send(PUT, other + "/opening-hours", """
                    {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}""").expectStatus().isOk();
            requests.add(request(booking("10:00", "10:30").replace(doctorId, idOf(other)), "retry-1"));
        }
        assertThat(statusCounts(sendAtOnce(requests))).isEqualTo(Map.of(201, 1L, 422, 9L));
    }

    @Test
    void failedRequestDoesNotUseUpItsKey() throws Exception {
        String blocker = clinic.create(BOOKINGS, booking("10:00", "10:30"));
        assertThat(send(request(booking("10:00", "10:30"), "retry-1")).statusCode()).isEqualTo(409);
        clinic.send(POST, blocker + "/cancel", "").expectStatus().isOk();
        assertThat(send(request(booking("10:00", "10:30"), "retry-1")).statusCode()).isEqualTo(201);
    }

    @Test
    void tenantsCanUseTheSameKey() throws Exception {
        assertThat(send(request(booking("10:00", "10:30"), "retry-1")).statusCode()).isEqualTo(201);

        String chair = salon.create("/api/v1/resources", """
                {"name": "Chair 1", "timeZone": "UTC", "slotMinutes": 30}""");
        salon.send(PUT, chair + "/opening-hours", """
                {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}""").expectStatus().isOk();
        clinic = salon; // request() sends as this tenant
        assertThat(send(request(booking("10:00", "10:30").replace(doctorId, idOf(chair)), "retry-1")).statusCode())
                .isEqualTo(201);
    }

    @Test
    void blankAndOverlongKeysAreRejected() throws Exception {
        assertThat(send(request(booking("10:00", "10:30"), " ")).statusCode()).isEqualTo(400);
        assertThat(send(request(booking("10:00", "10:30"), "k".repeat(201))).statusCode()).isEqualTo(400);
        assertThat(send(request(booking("10:00", "10:30"), "k".repeat(200))).statusCode()).isEqualTo(201);
    }

    private HttpRequest request(String body, String idempotencyKey) {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + BOOKINGS))
                .header("X-API-Key", clinic.key()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        return (idempotencyKey == null ? request : request.header("Idempotency-Key", idempotencyKey)).build();
    }

    private static HttpResponse<String> send(HttpRequest request) throws Exception {
        return sendAtOnce(List.of(request)).getFirst();
    }

    private static List<HttpResponse<String>> sendAtOnce(List<HttpRequest> requests) throws Exception {
        var ready = new CountDownLatch(requests.size());
        var go = new CountDownLatch(1);
        var responses = new ArrayList<Future<HttpResponse<String>>>();
        try (var http = HttpClient.newHttpClient(); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (HttpRequest request : requests) {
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
        return results;
    }

    private static Map<Integer, Long> statusCounts(List<HttpResponse<String>> results) {
        return results.stream().collect(groupingBy(HttpResponse::statusCode, counting()));
    }

    private int requestsWaitingForALock() {
        return jdbc.queryForObject("""
                select count(*) from pg_stat_activity
                where datname = current_database() and wait_event_type = 'Lock'""", Integer.class);
    }

    private int bookingCount() {
        return jdbc.queryForObject("select count(*) from booking where resource_id = ?::uuid", Integer.class, doctorId);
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

    /** The API refuses bookings in the past, so this one goes straight into the database. */
    private String insertStartedAMinuteAgo(String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into booking (id, tenant_id, resource_id, starts_at, ends_at, status, customer_name, customer_contact)
                values (?, ?, ?::uuid, now() - interval '1 minute', now() + interval '29 minutes', ?, 'A', 'B')""",
                id, tenantOf(doctorId), doctorId, status);
        return BOOKINGS + "/" + id;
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
