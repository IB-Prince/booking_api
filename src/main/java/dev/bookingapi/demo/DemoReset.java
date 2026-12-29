package dev.bookingapi.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Empties the sample clinic's diary every night, and at each start because a sleeping app misses midnight.
 * Web only, so the --create-tenant and --replace-key commands leave the bookings alone.
 */
@Component
@Profile("demo")
@ConditionalOnWebApplication
@EnableScheduling
class DemoReset {

    private static final Logger log = LoggerFactory.getLogger(DemoReset.class);

    private final JdbcTemplate jdbc;

    DemoReset(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Dhaka")
    void deleteBookings() {
        int deleted = jdbc.update("delete from booking where tenant_id = ?", DemoData.CLINIC);
        log.info("Demo reset deleted {} bookings", deleted);
    }
}
