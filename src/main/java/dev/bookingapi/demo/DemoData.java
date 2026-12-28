package dev.bookingapi.demo;

import dev.bookingapi.resource.ResourceRequest;
import dev.bookingapi.resource.ResourceService;
import dev.bookingapi.resource.WeeklyHours;
import dev.bookingapi.resource.WeeklyHours.Window;
import java.time.DayOfWeek;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Creates the sample clinic once. Every name is invented. */
@Component
@Profile("demo")
class DemoData implements ApplicationRunner {

    static final UUID CLINIC = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private static final DayOfWeek[] SUNDAY_TO_THURSDAY = {
            DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY};

    private final JdbcTemplate jdbc;
    private final ResourceService resources;

    DemoData(JdbcTemplate jdbc, ResourceService resources) {
        this.jdbc = jdbc;
        this.resources = resources;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // A random value in place of a key's hash: no API key opens the sample clinic, unless --replace-key gives it one.
        int created = jdbc.update("""
                insert into tenant (id, name, api_key_hash)
                values (?, 'Sample Clinic', sha256(gen_random_uuid()::text::bytea)) on conflict (id) do nothing""", CLINIC);
        if (created == 0) {
            return;
        }
        addDoctor("Dr Nadia Rahman", 30, Stream.concat(
                week("09:00", "13:00", SUNDAY_TO_THURSDAY), week("14:00", "17:00", SUNDAY_TO_THURSDAY)));
        addDoctor("Dr Arif Hossain", 20,
                week("16:00", "20:00", DayOfWeek.SATURDAY, DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY));
        addDoctor("Dr Mitu Das", 45, week("10:00", "16:00", SUNDAY_TO_THURSDAY));
    }

    private void addDoctor(String name, int slotMinutes, Stream<Window> hours) {
        var doctor = resources.create(CLINIC, new ResourceRequest(name, "Asia/Dhaka", slotMinutes, true));
        resources.replaceOpeningHours(CLINIC, doctor.id(), new WeeklyHours(hours.toList()));
    }

    private static Stream<Window> week(String opens, String closes, DayOfWeek... days) {
        return List.of(days).stream().map(day -> new Window(day, opens, closes));
    }
}
