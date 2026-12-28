package dev.bookingapi.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.bookingapi.BookingApplication;
import dev.bookingapi.IntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;

@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class ApiKeyTest {

    @Autowired
    RestTestClient client;

    @Autowired
    TenantService tenants;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JdbcConnectionDetails database;

    @Autowired
    DataSource pool;

    @LocalServerPort
    int port;

    @Test
    void missingKeyIsRejected() {
        expectUnauthorized(client.get().uri("/api/test/whoami").exchange());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "nonsense", "bk_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    void malformedOrUnknownKeyIsRejected(String key) {
        expectUnauthorized(client.get().uri("/api/test/whoami").header("X-API-Key", key).exchange());
    }

    @Test
    void validKeyResolvesToItsOwnTenant() {
        String clinicKey = tenants.create("Clinic");
        String salonKey = tenants.create("Salon");

        assertThat(whoAmI(clinicKey)).isEqualTo(tenantId("Clinic"));
        assertThat(whoAmI(salonKey)).isEqualTo(tenantId("Salon"));
    }

    @Test
    void authenticationKeepsNoSession() {
        client.get().uri("/api/test/whoami").header("X-API-Key", tenants.create("Stateless")).exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("Set-Cookie");
    }

    @Test
    void pathsOutsideTheApiAreDeniedByDefault() {
        expectUnauthorized(client.get().uri("/no-such-path").exchange());
        client.get().uri("/no-such-path").header("X-API-Key", tenants.create("Curious")).exchange()
                .expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }

    /** The key is checked before Spring MVC starts, where its error handlers do not apply by themselves. */
    @Test
    void databaseTroubleWhileCheckingTheKeyIsAProblemToo() throws Exception {
        String key = tenants.create("Unlucky");
        try (var connection = pool.getConnection(); var http = HttpClient.newHttpClient()) {
            connection.setAutoCommit(false);
            connection.createStatement().execute("lock table tenant in access exclusive mode");

            var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/test/whoami"))
                    .header("X-API-Key", key).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
            connection.rollback();
        }
    }

    @Test
    void databaseHoldsOnlyAHashOfTheKey() throws Exception {
        String key = tenants.create("Hashed");
        String sha256 = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));

        assertThat(jdbc.queryForObject(
                "select encode(api_key_hash, 'hex') from tenant where name = 'Hashed'", String.class))
                .isEqualTo(sha256);
        assertThat(jdbc.queryForObject("select t::text from tenant t where name = 'Hashed'", String.class))
                .doesNotContain(key);
    }

    @Test
    void blankTenantNameIsRejected() {
        assertThatThrownBy(() -> tenants.create("  ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void commandLineOptionCreatesATenantAndPrintsAWorkingKeyOnce(CapturedOutput output) {
        String printed = runCommand("--create-tenant=From the command line", output);

        UUID id = tenantId("From the command line");
        assertThat(whoAmI(onlyKeyIn(printed))).isEqualTo(id);
        assertThat(printed).contains("Tenant id: " + id);
    }

    @Test
    void commandLineOptionReplacesALeakedKey(CapturedOutput output) {
        String leaked = tenants.create("Leaked");
        String bystander = tenants.create("Bystander");
        UUID id = tenantId("Leaked");

        String replacement = onlyKeyIn(runCommand("--replace-key=" + id, output));

        expectUnauthorized(client.get().uri("/api/test/whoami").header("X-API-Key", leaked).exchange());
        assertThat(whoAmI(replacement)).isEqualTo(id);
        assertThat(whoAmI(bystander)).isEqualTo(tenantId("Bystander"));
    }

    @Test
    void replacingTheKeyOfAnUnknownTenantFails() {
        UUID unknown = UUID.randomUUID();
        assertThatThrownBy(() -> tenants.replaceKey(unknown))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(unknown.toString());
    }

    private String runCommand(String option, CapturedOutput output) {
        int before = output.getOut().length();
        BookingApplication.main(new String[] {
                option,
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword()});
        return output.getOut().substring(before);
    }

    private static String onlyKeyIn(String printed) {
        var keys = Pattern.compile("bk_[A-Za-z0-9_-]{43}").matcher(printed).results().toList();
        assertThat(keys).hasSize(1);
        return keys.getFirst().group();
    }

    private UUID whoAmI(String key) {
        return client.get().uri("/api/test/whoami").header("X-API-Key", key).exchange()
                .expectStatus().isOk()
                .expectBody(UUID.class).returnResult().getResponseBody();
    }

    private UUID tenantId(String name) {
        return jdbc.queryForObject("select id from tenant where name = ?", UUID.class, name);
    }

    private static void expectUnauthorized(RestTestClient.ResponseSpec response) {
        response.expectStatus().isUnauthorized()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().exists("WWW-Authenticate")
                .expectBody()
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.detail").exists();
    }
}
