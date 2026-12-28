package dev.bookingapi.demo;

import dev.bookingapi.booking.BookingRequest;
import dev.bookingapi.booking.BookingService;
import dev.bookingapi.resource.ResourceResponse;
import dev.bookingapi.resource.ResourceService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Validator;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/** The sample clinic's booking page. It uses the same services as the API, so the same rules apply. */
@Controller
@Profile("demo")
class DemoController {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    private final ResourceService resources;
    private final BookingService bookings;
    private final Validator validator;

    DemoController(ResourceService resources, BookingService bookings, Validator validator) {
        this.resources = resources;
        this.bookings = bookings;
        this.validator = validator;
    }

    record SlotOption(Instant startsAt, String label) {
    }

    record BookingForm(UUID resourceId, @DateTimeFormat(iso = ISO.DATE) LocalDate date, Instant startsAt,
                       String customerName, String customerContact, String idempotencyKey) {
    }

    @GetMapping("/demo")
    String page(Model model) {
        List<ResourceResponse> doctors =
                resources.list(DemoData.CLINIC).stream().filter(ResourceResponse::active).toList();
        ResourceResponse doctor = doctors.getFirst();
        LocalDate today = LocalDate.now(ZoneId.of(doctor.timeZone()));
        LocalDate date = today.datesUntil(today.plusWeeks(1))
                .filter(day -> !bookings.freeSlots(DemoData.CLINIC, doctor.id(), day).slots().isEmpty())
                .findFirst().orElse(today);
        model.addAttribute("doctors", doctors);
        model.addAttribute("today", today);
        showSlots(model, doctor, date);
        return "demo";
    }

    @GetMapping("/demo/slots")
    String slots(@RequestParam UUID resourceId,
                 @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate date, Model model) {
        showSlots(model, resources.get(DemoData.CLINIC, resourceId), date);
        return "demo :: booking";
    }

    @PostMapping("/demo/bookings")
    String book(@ModelAttribute BookingForm form, Model model, HttpServletResponse response) {
        ResourceResponse doctor = resources.get(DemoData.CLINIC, form.resourceId());
        String problem = tryToBook(form, doctor, model, response);
        if (problem != null) {
            model.addAttribute("problem", problem);
            model.addAttribute("customerName", form.customerName());
            model.addAttribute("customerContact", form.customerContact());
        }
        showSlots(model, doctor, form.date());
        return "demo :: booking";
    }

    /** Returns what went wrong in words for the visitor, or null when the booking was made. */
    private String tryToBook(BookingForm form, ResourceResponse doctor, Model model, HttpServletResponse response) {
        if (form.startsAt() == null) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return "Choose a time first.";
        }
        var request = new BookingRequest(doctor.id(), form.startsAt(),
                form.startsAt().plus(Duration.ofMinutes(doctor.slotMinutes())),
                form.customerName(), form.customerContact());
        if (!validator.validate(request).isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return "Enter your name and a phone number or email, up to 200 characters each.";
        }
        try {
            var booking = bookings.create(DemoData.CLINIC, request, form.idempotencyKey()).booking();
            var start = booking.startsAt().atZone(ZoneId.of(doctor.timeZone()));
            model.addAttribute("booked", doctor.name() + ", " + DAY.format(start) + " at " + TIME.format(start));
            return null;
        } catch (ResponseStatusException e) {
            response.setStatus(e.getStatusCode().value());
            return e.getStatusCode() == HttpStatus.CONFLICT
                    ? "Sorry, that time has just been taken. The times below are up to date, so please pick another."
                    : e.getReason();
        }
    }

    private void showSlots(Model model, ResourceResponse doctor, LocalDate date) {
        ZoneId zone = ZoneId.of(doctor.timeZone());
        model.addAttribute("doctor", doctor);
        model.addAttribute("date", date);
        model.addAttribute("day", date == null ? null : DAY.format(date));
        // A new key for every form shown, so a double click cannot book twice.
        model.addAttribute("idempotencyKey", UUID.randomUUID());
        model.addAttribute("slots", date == null ? List.of()
                : bookings.freeSlots(DemoData.CLINIC, doctor.id(), date).slots().stream()
                        .map(slot -> new SlotOption(slot.startsAt(), TIME.format(slot.startsAt().atZone(zone))))
                        .toList());
    }
}
