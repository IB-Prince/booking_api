package dev.bookingapi.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The counting rules, on a clock the test controls. DemoPageTest checks the filter inside the real application. */
class DemoRateLimitTest {

    private Instant now = Instant.parse("2026-01-01T10:00:15Z");
    private final DemoRateLimit limit = new DemoRateLimit(new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    });

    @Test
    void visitorGets60RequestsAMinuteAndOthersAreNotAffected() throws Exception {
        send(60, "a", "GET", "/demo", 200);

        assertThat(send(1, "a", "GET", "/demo", 429).getHeader("Retry-After")).isEqualTo("45");
        send(1, "b", "GET", "/demo", 200);

        now = Instant.parse("2026-01-01T10:01:00Z");
        send(60, "a", "GET", "/demo", 200);
        send(1, "a", "GET", "/demo", 429);
    }

    @Test
    void visitorGets10BookingAttemptsAMinuteButCanStillLook() throws Exception {
        send(5, "a", "POST", "/demo/bookings", 200);
        send(5, "a", "POST", "/api/v1/bookings", 200);

        send(1, "a", "POST", "/demo/bookings", 429);
        send(1, "a", "GET", "/demo/slots", 200);
        send(1, "b", "POST", "/demo/bookings", 200);
    }

    @Test
    void everyoneTogetherGets600RequestsAMinute() throws Exception {
        for (int i = 0; i < 600; i++) {
            send(1, "visitor " + i, "GET", "/demo", 200);
        }
        send(1, "someone new", "GET", "/demo", 429);
    }

    @Test
    void refusedRequestsDoNotUseUpTheSharedLimit() throws Exception {
        send(60, "greedy", "GET", "/demo", 200);
        send(1000, "greedy", "GET", "/demo", 429);

        send(1, "someone else", "GET", "/demo", 200);
    }

    @Test
    void healthChecksAreNeverRefused() throws Exception {
        send(700, "a", "GET", "/actuator/health", 200);
        send(1, "a", "GET", "/demo", 200);
    }

    @Test
    void withoutAProxyTheConnectionsAddressIsUsed() throws Exception {
        send(60, null, "GET", "/demo", 200);
        send(1, null, "GET", "/demo", 429);
    }

    /** Sends the same request several times, expects the same status each time and returns the last response. */
    private MockHttpServletResponse send(int times, String visitor, String method, String path, int status)
            throws Exception {
        MockHttpServletResponse response = null;
        for (int i = 1; i <= times; i++) {
            var request = new MockHttpServletRequest(method, path);
            request.setServletPath(path);
            if (visitor != null) {
                request.addHeader("X-Real-IP", visitor);
            }
            response = new MockHttpServletResponse();
            limit.doFilter(request, response, new MockFilterChain());
            assertThat(response.getStatus()).as("%s %s, request %d", method, path, i).isEqualTo(status);
        }
        return response;
    }
}
