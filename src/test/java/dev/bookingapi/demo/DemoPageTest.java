package dev.bookingapi.demo;

import static org.assertj.core.api.Assertions.assertThat;

import dev.bookingapi.Api;
import dev.bookingapi.IntegrationTest;
import dev.bookingapi.tenant.TenantService;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.SimpleTriggerContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

@IntegrationTest
@ActiveProfiles("demo")
class DemoPageTest {

    private static final LocalDate MONDAY =
            LocalDate.now(ZoneOffset.UTC).plusWeeks(1).with(TemporalAdjusters.next(DayOfWeek.MONDAY));

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ApplicationRunner seed;

    @Autowired
    TenantService tenants;

    @Autowired
    RestTestClient client;

    @Autowired
    DemoReset reset;

    @Autowired
    ApplicationContext context;

    String doctorId;

    @BeforeEach
    void startWithoutBookings() {
        jdbc.update("delete from booking");
        doctorId = jdbc.queryForObject("select id::text from resource where name = 'Dr Nadia Rahman'", String.class);
    }

    @Test
    void pageShowsDoctorsSlotsAndItsOwnHtmxButNoApiKey() throws Exception {
        var visitor = new Visitor();
        var page = visitor.get("/demo");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Dr Nadia Rahman", "Dr Arif Hossain", "name=\"startsAt\"")
                .doesNotContain("bk_", "X-API-Key", "https://");
        assertThat(page.headers().firstValue("Content-Security-Policy").orElse("")).contains("default-src 'self'");
        assertThat(visitor.get(find(page.body(), "<script src=\"([^\"]+)\"")).statusCode()).isEqualTo(200);
        assertThat(visitor.get(find(page.body(), "<link rel=\"stylesheet\" href=\"([^\"]+)\"")).statusCode()).isEqualTo(200);
    }

    @Test
    void visitorBooksASlotAndItDisappears() throws Exception {
        var visitor = new Visitor();
        String form = visitor.openSlots();
        String startsAt = firstSlot(form);

        var result = visitor.book(form, Map.of());

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.body()).contains("Booked", "Dr Nadia Rahman", "09:00")
                .doesNotContain("value=\"" + startsAt + "\"");
        assertThat(bookingCount()).isEqualTo(1);
    }

    @Test
    void slotTakenByAnotherVisitorGivesAFriendlyMessageAndKeepsTheDetails() throws Exception {
        var slow = new Visitor();
        String slowForm = slow.openSlots();
        var quick = new Visitor();
        quick.book(quick.openSlots(), Map.of());

        var result = slow.book(slowForm, Map.of("customerName", "Slow <b>Visitor</b>"));

        assertThat(result.statusCode()).isEqualTo(409);
        assertThat(result.body()).contains("just been taken", "Slow &lt;b&gt;Visitor&lt;/b&gt;")
                .doesNotContain("<b>Visitor", "value=\"" + firstSlot(slowForm) + "\"");
        assertThat(bookingCount()).isEqualTo(1);
    }

    @Test
    void submittingTheSameFormTwiceBooksOnce() throws Exception {
        var visitor = new Visitor();
        String form = visitor.openSlots();
        assertThat(visitor.book(form, Map.of()).statusCode()).isEqualTo(200);
        assertThat(visitor.book(form, Map.of()).statusCode()).isEqualTo(200);
        assertThat(bookingCount()).isEqualTo(1);
    }

    @Test
    void formWithoutItsCsrfTokenIsRejected() throws Exception {
        var visitor = new Visitor();
        assertThat(visitor.book(visitor.openSlots(), Map.of("_csrf", "forged")).statusCode()).isEqualTo(403);
        assertThat(bookingCount()).isZero();
    }

    @Test
    void missingDetailsAreExplained() throws Exception {
        var visitor = new Visitor();
        String form = visitor.openSlots();
        assertThat(visitor.book(form, Map.of("customerName", " ")).statusCode()).isEqualTo(400);
        assertThat(visitor.book(form, Map.of("startsAt", "")).body()).contains("Choose a time");
        assertThat(bookingCount()).isZero();
    }

    @Test
    void demoCannotReachAnotherTenant() throws Exception {
        String other = new Api(client, tenants.create("Real tenant")).create("/api/v1/resources", """
                {"name": "Private doctor", "timeZone": "UTC", "slotMinutes": 30}""");
        String otherId = other.substring(other.lastIndexOf('/') + 1);
        var visitor = new Visitor();

        assertThat(visitor.get("/demo").body()).doesNotContain("Private doctor");
        assertThat(visitor.get("/demo/slots?resourceId=" + otherId + "&date=" + MONDAY).statusCode()).isEqualTo(404);
        assertThat(visitor.book(visitor.openSlots(), Map.of("resourceId", otherId)).statusCode()).isEqualTo(404);
    }

    @Test
    void restartingDoesNotDuplicateTheSampleClinic() throws Exception {
        String count = "select count(*) from resource where name like 'Dr %'";
        Integer before = jdbc.queryForObject(count, Integer.class);
        seed.run(null);
        assertThat(jdbc.queryForObject(count, Integer.class)).isEqualTo(before).isEqualTo(3);
    }

    @Test
    void tooManyBookingAttemptsAreRefusedInWordsBeforeAnyOtherCheck() throws Exception {
        var visitor = new Visitor();
        String form = visitor.openSlots();
        for (int i = 0; i < 10; i++) {
            assertThat(visitor.book(form, Map.of("_csrf", "forged")).statusCode()).isEqualTo(403);
        }

        var refused = visitor.book(form, Map.of("_csrf", "forged"));

        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.headers().firstValue("Content-Type").orElse("")).startsWith("text/html");
        assertThat(refused.body()).contains("role=\"alert\"", "Too many requests");
        assertThat(new Visitor().get("/demo").statusCode()).isEqualTo(200);
    }

    @Test
    void tooManyApiRequestsGetAProblemResponseButHealthStillAnswers() throws Exception {
        var visitor = new Visitor();
        for (int i = 0; i < 60; i++) {
            assertThat(visitor.get("/api/v1/resources").statusCode()).isEqualTo(401);
        }

        var refused = visitor.get("/api/v1/resources");

        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        assertThat(refused.headers().firstValueAsLong("Retry-After").orElse(0)).isBetween(1L, 60L);
        assertThat(refused.body()).contains("\"status\":429", "\"title\":\"Too Many Requests\"");
        assertThat(visitor.get("/actuator/health").statusCode()).isEqualTo(200);
    }

    @Test
    void resetDeletesTheClinicsBookingsAndNothingElse() throws Exception {
        String doctors = "select count(*) from resource where tenant_id = '" + DemoData.CLINIC + "'";
        var realTenant = new Api(client, tenants.create("Real tenant"));
        String resource = realTenant.create("/api/v1/resources", """
                {"name": "Real doctor", "timeZone": "UTC", "slotMinutes": 30}""");
        realTenant.send(HttpMethod.PUT, resource + "/opening-hours", """
                {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}""").expectStatus().isOk();
        String realBooking = realTenant.create("/api/v1/bookings", """
                {"resourceId": "%s", "startsAt": "%sT10:00:00Z", "endsAt": "%sT10:30:00Z",
                 "customerName": "Test Customer", "customerContact": "test@example.com"}"""
                .formatted(resource.substring(resource.lastIndexOf('/') + 1), MONDAY, MONDAY));
        var visitor = new Visitor();
        String form = visitor.openSlots();
        assertThat(visitor.book(form, Map.of()).statusCode()).isEqualTo(200);
        assertThat(bookingCount()).isEqualTo(2);

        reset.deleteBookings();

        assertThat(bookingCount()).isEqualTo(1);
        realTenant.get(realBooking).expectStatus().isOk();
        assertThat(jdbc.queryForObject(doctors, Integer.class)).isEqualTo(3);
        assertThat(visitor.openSlots()).contains("value=\"" + firstSlot(form) + "\"");
    }

    @Test
    void resetRunsWhenTheApplicationStarts() throws Exception {
        var visitor = new Visitor();
        visitor.book(visitor.openSlots(), Map.of());
        assertThat(bookingCount()).isEqualTo(1);

        context.publishEvent(new ApplicationReadyEvent(
                new SpringApplication(), new String[0], (ConfigurableApplicationContext) context, Duration.ZERO));

        assertThat(bookingCount()).isZero();
    }

    @Test
    void resetIsScheduledForMidnightAtTheClinic() {
        var triggers = context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(ScheduledTask::getTask).filter(CronTask.class::isInstance)
                .map(task -> ((CronTask) task).getTrigger()).toList();

        assertThat(triggers).singleElement().satisfies(trigger -> {
            var next = trigger.nextExecution(new SimpleTriggerContext()).atZone(ZoneId.of("Asia/Dhaka"));
            assertThat(next.toLocalTime()).isEqualTo(LocalTime.MIDNIGHT);
            assertThat(next.toLocalDate()).isEqualTo(LocalDate.now(ZoneId.of("Asia/Dhaka")).plusDays(1));
        });
    }

    @Test
    void formOffersSampleDetailsInsteadOfTheVisitorsOwn() throws Exception {
        String page = new Visitor().get("/demo").body();

        assertThat(find(page, "(<input name=\"customerName\"[^>]*>)"))
                .contains("value=\"Sample Visitor\"", "autocomplete=\"off\"");
        assertThat(find(page, "(<input name=\"customerContact\"[^>]*>)"))
                .contains("value=\"visitor@example.com\"", "autocomplete=\"off\"");
    }

    private int bookingCount() {
        return jdbc.queryForObject("select count(*) from booking", Integer.class);
    }

    private static String firstSlot(String form) {
        return find(form, "name=\"startsAt\"[^>]*value=\"([^\"]+)\"");
    }

    private static String find(String html, String regex) {
        var matcher = Pattern.compile(regex).matcher(html);
        assertThat(matcher.find()).as(regex).isTrue();
        return matcher.group(1);
    }

    /** One browser with its own cookies and address, so each has its own rate limit. */
    private class Visitor {

        private final String address = UUID.randomUUID().toString();
        private final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).header("X-Real-IP", address).build(), HttpResponse.BodyHandlers.ofString());
        }

        String openSlots() throws Exception {
            return get("/demo/slots?resourceId=" + doctorId + "&date=" + MONDAY).body();
        }

        HttpResponse<String> book(String form, Map<String, String> changes) throws Exception {
            var fields = new LinkedHashMap<String, String>();
            for (String hidden : new String[] {"_csrf", "resourceId", "date", "idempotencyKey"}) {
                fields.put(hidden, find(form, "name=\"" + hidden + "\"[^>]*value=\"([^\"]+)\""));
            }
            fields.put("startsAt", firstSlot(form));
            fields.put("customerName", "Test Visitor");
            fields.put("customerContact", "visitor@example.com");
            fields.putAll(changes);
            String body = fields.entrySet().stream()
                    .map(f -> f.getKey() + "=" + URLEncoder.encode(f.getValue(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
            return http.send(HttpRequest.newBuilder(uri("/demo/bookings"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("X-Real-IP", address)
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }

        private URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }
}
