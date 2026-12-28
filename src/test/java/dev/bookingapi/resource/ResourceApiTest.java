package dev.bookingapi.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.bookingapi.IntegrationTest;
import dev.bookingapi.tenant.TenantService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

@IntegrationTest
class ResourceApiTest {

    private static final String DOCTOR = """
            {"name": "Dr Rahman", "timeZone": "Asia/Dhaka", "slotMinutes": 30}""";

    private static final String SPLIT_MONDAY = """
            {"windows": [
              {"day": "MONDAY", "opens": "14:00", "closes": "24:00"},
              {"day": "MONDAY", "opens": "09:00", "closes": "14:00"}]}""";

    @Autowired
    RestTestClient client;

    @Autowired
    TenantService tenants;

    @Autowired
    JdbcTemplate jdbc;

    String clinic;
    String salon;

    @BeforeEach
    void createTenants() {
        clinic = tenants.create("Resource test clinic");
        salon = tenants.create("Resource test salon");
    }

    @Test
    void createsReadsListsAndUpdatesAResource() {
        String doctor = create(clinic, DOCTOR);

        get(clinic, doctor).expectStatus().isOk().expectBody()
                .jsonPath("$.id").isEqualTo(doctor.substring(doctor.lastIndexOf('/') + 1))
                .jsonPath("$.name").isEqualTo("Dr Rahman")
                .jsonPath("$.timeZone").isEqualTo("Asia/Dhaka")
                .jsonPath("$.slotMinutes").isEqualTo(30)
                .jsonPath("$.active").isEqualTo(true);

        put(clinic, doctor, """
                {"name": "Dr Karim", "timeZone": "Europe/London", "slotMinutes": 15, "active": false}""")
                .expectStatus().isOk().expectBody().jsonPath("$.name").isEqualTo("Dr Karim");

        get(clinic, "/api/v1/resources").expectStatus().isOk().expectBody()
                .jsonPath("$.length()").isEqualTo(1)
                .jsonPath("$[0].name").isEqualTo("Dr Karim")
                .jsonPath("$[0].timeZone").isEqualTo("Europe/London")
                .jsonPath("$[0].slotMinutes").isEqualTo(15)
                .jsonPath("$[0].active").isEqualTo(false);
    }

    @Test
    void updateWithoutActiveDoesNotSilentlyReactivate() {
        String doctor = create(clinic, """
                {"name": "Dr Rahman", "timeZone": "Asia/Dhaka", "slotMinutes": 30, "active": false}""");
        put(clinic, doctor, DOCTOR).expectStatus().isOk().expectBody().jsonPath("$.active").isEqualTo(false);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "not json",
            """
            {"name": " ", "timeZone": "Asia/Dhaka", "slotMinutes": 30}""",
            """
            {"name": "nul \\u0000 byte", "timeZone": "Asia/Dhaka", "slotMinutes": 30}""",
            """
            {"name": "Dr", "timeZone": "Mars/Olympus", "slotMinutes": 30}""",
            """
            {"name": "Dr", "timeZone": "+06:00", "slotMinutes": 30}""",
            """
            {"name": "Dr", "timeZone": "Asia/Dhaka", "slotMinutes": 0}""",
            """
            {"name": "Dr", "timeZone": "Asia/Dhaka", "slotMinutes": 1441}"""})
    void invalidResourceIsRejected(String body) {
        expectProblem(send(HttpMethod.POST, clinic, "/api/v1/resources", body), 400);
        expectProblem(put(clinic, create(clinic, DOCTOR), body), 400);
    }

    @Test
    void validationErrorsNameTheField() {
        send(HttpMethod.POST, clinic, "/api/v1/resources", """
                {"name": "Dr", "timeZone": "Asia/Dhaka", "slotMinutes": 0}""")
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors.slotMinutes").exists();
    }

    @Test
    void malformedIdIsRejected() {
        expectProblem(get(clinic, "/api/v1/resources/not-a-uuid"), 400);
    }

    @Test
    void replacesTheWholeWeekAndReturnsItInOrder() {
        String hours = create(clinic, DOCTOR) + "/opening-hours";
        get(clinic, hours).expectStatus().isOk().expectBody().jsonPath("$.windows.length()").isEqualTo(0);

        put(clinic, hours, SPLIT_MONDAY).expectStatus().isOk();
        get(clinic, hours).expectStatus().isOk().expectBody()
                .jsonPath("$.windows.length()").isEqualTo(2)
                .jsonPath("$.windows[0].opens").isEqualTo("09:00")
                .jsonPath("$.windows[0].closes").isEqualTo("14:00")
                .jsonPath("$.windows[1].opens").isEqualTo("14:00")
                .jsonPath("$.windows[1].closes").isEqualTo("24:00");

        // Overlaps the old Monday windows, so this only works if the old rows go first.
        put(clinic, hours, """
                {"windows": [{"day": "SUNDAY", "opens": "10:00", "closes": "12:00"},
                             {"day": "MONDAY", "opens": "10:00", "closes": "16:30"}]}""").expectStatus().isOk();
        get(clinic, hours).expectBody()
                .jsonPath("$.windows.length()").isEqualTo(2)
                .jsonPath("$.windows[0].day").isEqualTo("MONDAY")
                .jsonPath("$.windows[0].closes").isEqualTo("16:30")
                .jsonPath("$.windows[1].day").isEqualTo("SUNDAY");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            """
            {"windows": [null]}""",
            """
            {"windows": [{"day": "FUNDAY", "opens": "09:00", "closes": "10:00"}]}""",
            """
            {"windows": [{"day": "MONDAY", "opens": "9am", "closes": "10:00"}]}""",
            """
            {"windows": [{"day": "MONDAY", "opens": "24:00", "closes": "24:00"}]}""",
            """
            {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "24:30"}]}""",
            """
            {"windows": [{"day": "MONDAY", "opens": "10:00", "closes": "10:00"}]}""",
            """
            {"windows": [{"day": "MONDAY", "opens": "22:00", "closes": "06:00"}]}""",
            """
            {"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "12:00"},
                         {"day": "MONDAY", "opens": "11:59", "closes": "13:00"}]}"""})
    void invalidOpeningHoursChangeNothing(String body) {
        String hours = create(clinic, DOCTOR) + "/opening-hours";
        put(clinic, hours, SPLIT_MONDAY).expectStatus().isOk();

        expectProblem(put(clinic, hours, body), 400);

        get(clinic, hours).expectBody().jsonPath("$.windows.length()").isEqualTo(2);
    }

    @Test
    void databaseItselfRejectsOverlappingWindows() {
        UUID id = UUID.fromString(create(clinic, DOCTOR).replaceAll(".*/", ""));
        String insert = "insert into opening_hours (resource_id, day_of_week, opens_minute, closes_minute) values (?, ?, ?, ?)";
        jdbc.update(insert, id, 1, 540, 720);
        jdbc.update(insert, id, 1, 720, 800);
        jdbc.update(insert, id, 2, 540, 720);
        assertThatThrownBy(() -> jdbc.update(insert, id, 1, 700, 730))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("opening_hours_no_overlap");
    }

    @Test
    void anotherTenantCannotSeeOrChangeAResource() {
        String doctor = create(clinic, DOCTOR);
        String hours = doctor + "/opening-hours";
        put(clinic, hours, SPLIT_MONDAY).expectStatus().isOk();
        create(salon, """
                {"name": "Chair 1", "timeZone": "Asia/Dhaka", "slotMinutes": 45}""");

        expectProblem(get(salon, doctor), 404);
        expectProblem(put(salon, doctor, """
                {"name": "Stolen", "timeZone": "Asia/Dhaka", "slotMinutes": 5}"""), 404);
        expectProblem(get(salon, hours), 404);
        expectProblem(put(salon, hours, "{\"windows\": []}"), 404);

        get(salon, "/api/v1/resources").expectBody()
                .jsonPath("$.length()").isEqualTo(1).jsonPath("$[0].name").isEqualTo("Chair 1");
        get(clinic, doctor).expectBody().jsonPath("$.name").isEqualTo("Dr Rahman");
        get(clinic, hours).expectBody().jsonPath("$.windows.length()").isEqualTo(2);
    }

    @Test
    void foreignAndMissingResourcesLookTheSame() {
        String foreign = get(salon, create(clinic, DOCTOR)).expectBody(String.class).returnResult().getResponseBody();
        String missing = get(salon, "/api/v1/resources/" + UUID.randomUUID())
                .expectStatus().isNotFound().expectBody(String.class).returnResult().getResponseBody();
        assertThat(foreign).isEqualTo(missing);
    }

    @Test
    void apiDocsListTheEndpointsWithoutATenantParameter() {
        String docs = client.get().uri("/v3/api-docs").exchange()
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(docs).contains("/api/v1/resources/{id}/opening-hours").doesNotContain("tenantId");
    }

    private String create(String key, String body) {
        return send(HttpMethod.POST, key, "/api/v1/resources", body)
                .expectStatus().isCreated()
                .returnResult(Void.class).getResponseHeaders().getLocation().getPath();
    }

    private ResponseSpec get(String key, String path) {
        return client.get().uri(path).header("X-API-Key", key).exchange();
    }

    private ResponseSpec put(String key, String path, String body) {
        return send(HttpMethod.PUT, key, path, body);
    }

    private ResponseSpec send(HttpMethod method, String key, String path, String body) {
        return client.method(method).uri(path).header("X-API-Key", key)
                .contentType(MediaType.APPLICATION_JSON).body(body).exchange();
    }

    private static void expectProblem(ResponseSpec response, int status) {
        response.expectStatus().isEqualTo(status)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(status).jsonPath("$.detail").exists();
    }
}
