package dev.bookingapi.demo;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Keeps one visitor, or a crowd, from overloading the public demo. Runs before security and any database work.
 * ponytail: counts are in memory and restart every clock minute, so each copy of the app counts alone and a burst
 * across the minute can reach twice the limit. Move the counts to a shared store if the demo ever runs several copies.
 */
@Component
@Profile("demo")
@Order(Ordered.HIGHEST_PRECEDENCE)
class DemoRateLimit extends OncePerRequestFilter {

    private static final int REQUESTS_PER_VISITOR = 60;
    private static final int BOOKINGS_PER_VISITOR = 10;
    private static final int REQUESTS_OVERALL = 600;

    private final Clock clock;
    private final Map<String, Integer> requests = new HashMap<>(); // never more entries than REQUESTS_OVERALL
    private final Map<String, Integer> bookings = new HashMap<>();
    private long minute;
    private int overall;

    DemoRateLimit() {
        this(Clock.systemUTC());
    }

    DemoRateLimit(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getServletPath().equals("/actuator/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long second = clock.instant().getEpochSecond();
        // Railway puts the visitor's address here. Anyone can forge it elsewhere, but not get past the overall limit.
        String proxied = request.getHeader("X-Real-IP");
        String visitor = proxied != null ? proxied : request.getRemoteAddr();
        boolean booking = request.getMethod().equals("POST") && request.getServletPath().endsWith("/bookings");
        if (allow(second / 60, visitor, booking)) {
            chain.doFilter(request, response);
        } else {
            refuse(response, 60 - second % 60, request.getServletPath().startsWith("/demo"));
        }
    }

    /** Counts only what it allows, so a visitor who keeps trying cannot use up everyone else's share. */
    private synchronized boolean allow(long currentMinute, String visitor, boolean booking) {
        if (currentMinute != minute) {
            minute = currentMinute;
            overall = 0;
            requests.clear();
            bookings.clear();
        }
        if (overall >= REQUESTS_OVERALL
                || requests.getOrDefault(visitor, 0) >= REQUESTS_PER_VISITOR
                || booking && bookings.getOrDefault(visitor, 0) >= BOOKINGS_PER_VISITOR) {
            return false;
        }
        overall++;
        requests.merge(visitor, 1, Integer::sum);
        if (booking) {
            bookings.merge(visitor, 1, Integer::sum);
        }
        return true;
    }

    private static void refuse(HttpServletResponse response, long seconds, boolean page) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
        response.setCharacterEncoding("UTF-8");
        if (page) {
            response.setContentType(MediaType.TEXT_HTML_VALUE);
            response.getWriter().write("<p class=\"notice problem\" role=\"alert\">Too many requests. "
                    + "Wait a minute, then reload the page.</p>");
        } else {
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write("{\"title\":\"Too Many Requests\",\"status\":429,"
                    + "\"detail\":\"Too many requests. Try again in " + seconds + " seconds.\"}");
        }
    }
}
