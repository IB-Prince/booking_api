package dev.bookingapi;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/** Calls the API as one tenant. */
public record Api(RestTestClient client, String key) {

    public ResponseSpec get(String path) {
        return client.get().uri(path).header("X-API-Key", key).exchange();
    }

    public ResponseSpec send(HttpMethod method, String path, String body) {
        return client.method(method).uri(path).header("X-API-Key", key)
                .contentType(MediaType.APPLICATION_JSON).body(body).exchange();
    }

    /** Posts, expects 201 and returns the path of what was created. */
    public String create(String path, String body) {
        return send(HttpMethod.POST, path, body).expectStatus().isCreated()
                .returnResult(Void.class).getResponseHeaders().getLocation().getPath();
    }

    public static void expectProblem(ResponseSpec response, int status, String detail) {
        response.expectStatus().isEqualTo(status)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(status).jsonPath("$.detail").isEqualTo(detail);
    }
}
