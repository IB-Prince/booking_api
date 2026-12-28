package dev.bookingapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import dev.bookingapi.tenant.TenantService;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Calls every endpoint with another tenant's key. A new endpoint fails this test until it is added here. */
@IntegrationTest
class TenantIsolationTest {

    @Autowired
    RestTestClient client;

    @Autowired
    TenantService tenants;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Test
    void noEndpointReadsOrChangesAnotherTenantsData() {
        var owner = new Api(client, tenants.create("Isolation owner"));
        var intruder = new Api(client, tenants.create("Isolation intruder"));
        LocalDate monday = LocalDate.now(ZoneOffset.UTC).plusWeeks(1).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        String resourceBody = """
                {"name": "Private doctor", "timeZone": "UTC", "slotMinutes": 30}""";
        String resource = owner.create("/api/v1/resources", resourceBody);
        owner.send(PUT, resource + "/opening-hours", """
                {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}""").expectStatus().isOk();
        String times = """
                "startsAt": "%sT%s:00Z", "endsAt": "%sT%s:00Z\"""";
        String bookingBody = """
                {"resourceId": "%s", "customerName": "Private patient", "customerContact": "x", %s}""";
        String resourceId = resource.substring(resource.lastIndexOf('/') + 1);
        String booking = owner.create("/api/v1/bookings",
                bookingBody.formatted(resourceId, times.formatted(monday, "10:00", monday, "10:30")));
        String freeTimes = times.formatted(monday, "11:00", monday, "11:30");

        // Endpoint -> request body. "{id}" becomes the owner's resource or booking.
        Map<String, String> mustBeNotFound = Map.of(
                "GET /api/v1/resources/{id}", "",
                "PUT /api/v1/resources/{id}", resourceBody,
                "GET /api/v1/resources/{id}/opening-hours", "",
                "PUT /api/v1/resources/{id}/opening-hours", "{\"windows\": []}",
                "GET /api/v1/resources/{id}/slots", "",
                "POST /api/v1/bookings", bookingBody.formatted(resourceId, freeTimes),
                "GET /api/v1/bookings/{id}", "",
                "PATCH /api/v1/bookings/{id}", "{" + freeTimes + "}",
                "POST /api/v1/bookings/{id}/cancel", "");
        // These take no id, so they are checked separately below.
        List<String> withoutId = List.of(
                "GET /api/v1/resources", "POST /api/v1/resources", "GET /api/v1/bookings");

        var covered = new TreeSet<>(mustBeNotFound.keySet());
        covered.addAll(withoutId);
        assertThat(covered).isEqualTo(apiEndpoints());

        List<String> before = everythingOwned(resourceId);
        assertThat(before).hasSize(3);
        mustBeNotFound.forEach((endpoint, body) -> {
            String[] parts = endpoint.split(" ");
            String path = parts[1].replace("/api/v1/resources/{id}", resource).replace("/api/v1/bookings/{id}", booking);
            if (path.endsWith("/slots")) {
                path += "?date=" + monday;
            }
            String answer = intruder.send(HttpMethod.valueOf(parts[0]), path, body).expectBody(String.class)
                    .returnResult().getResponseBody();
            assertThat(answer).as(endpoint).contains("\"status\":404", "not found").doesNotContain("Private");
        });
        String created = intruder.send(POST, "/api/v1/resources", resourceBody.replace("Private doctor", "Mine"))
                .expectStatus().isCreated().expectBody(String.class).returnResult().getResponseBody();
        assertThat(intruder.get("/api/v1/resources").expectBody(String.class).returnResult().getResponseBody())
                .isEqualTo("[" + created + "]");

        assertThat(intruder.get("/api/v1/bookings?date=" + monday).expectBody(String.class).returnResult()
                .getResponseBody()).isEqualTo("[]");

        assertThat(everythingOwned(resourceId)).isEqualTo(before);
    }

    private TreeSet<String> apiEndpoints() {
        var endpoints = new TreeSet<String>();
        mappings.getHandlerMethods().keySet().forEach(mapping -> mapping.getPatternValues().stream()
                .filter(path -> path.startsWith("/api/") && !path.startsWith("/api/test/"))
                .forEach(path -> {
                    var methods = mapping.getMethodsCondition().getMethods();
                    if (methods.isEmpty()) {
                        endpoints.add("ANY " + path); // a mapping that names no method answers all of them
                    }
                    methods.forEach(method -> endpoints.add(method + " " + path));
                }));
        return endpoints;
    }

    private List<String> everythingOwned(String resourceId) {
        return jdbc.queryForList("""
                select r::text from resource r where id = ?::uuid
                union all select o::text from opening_hours o where resource_id = ?::uuid
                union all select b::text from booking b where resource_id = ?::uuid""",
                String.class, resourceId, resourceId, resourceId);
    }
}
