package dev.bookingapi;

import static org.assertj.core.api.Assertions.assertThat;

import dev.bookingapi.tenant.TenantService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.slf4j.LoggerFactory;

@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class FoundationTest {

    @Autowired
    RestTestClient client;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TenantService tenants;

    @Test
    void healthIsUp() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void openApiDocumentDescribesThisService() {
        client.get().uri("/v3/api-docs").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.info.title").isEqualTo("Booking API");
    }

    @Test
    void swaggerUiIsServed() {
        client.get().uri("/swagger-ui/index.html").exchange().expectStatus().isOk();
    }

    @Test
    void errorsUseProblemDetails() {
        client.get().uri("/api/v1/no-such-path").header("X-API-Key", tenants.create("Foundation")).exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(404);
    }

    @Test
    void unexpectedErrorIsLoggedButNotExplainedToTheCaller(CapturedOutput output) {
        var api = new Api(client, tenants.create("Foundation"));
        Api.expectProblem(api.get("/api/test/bug"), 500, "Something went wrong on our side.");
        assertThat(output.getOut()).contains("internal detail");
    }

    @Test
    void missingDatabaseConnectionAsksTheCallerToRetry() {
        var response = new Api(client, tenants.create("Foundation")).get("/api/test/no-connection");
        response.expectHeader().valueEquals("Retry-After", "1");
        Api.expectProblem(response, 503, "The service is busy. Try again shortly.");
    }

    @Test
    void demoIsOffByDefault() {
        client.get().uri("/demo").exchange().expectStatus().isUnauthorized();
        client.get().uri("/demo/demo.css").exchange().expectStatus().isUnauthorized();
        client.get().uri("/webjars/htmx.org/dist/htmx.min.js").exchange().expectStatus().isUnauthorized();
    }

    /** The no-overlap constraint needs btree_gist to compare resource ids inside a GiST index. */
    @Test
    void migrationsInstallBtreeGist() {
        assertThat(jdbc.queryForObject(
                "select count(*) from pg_extension where extname = 'btree_gist'", Integer.class)).isEqualTo(1);
    }

    @Test
    void logsAreStructuredJson(CapturedOutput output) {
        LoggerFactory.getLogger("structured-log-check").info("hello");
        assertThat(output.getOut().lines().filter(line -> line.contains("structured-log-check")))
                .singleElement().asString().startsWith("{").contains("\"message\":\"hello\"");
    }
}
