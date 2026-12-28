package dev.bookingapi;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.slf4j.LoggerFactory;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Import(TestcontainersConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class FoundationTest {

    @Autowired
    RestTestClient client;

    @Autowired
    JdbcTemplate jdbc;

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
        client.get().uri("/no-such-path").exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(404);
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
