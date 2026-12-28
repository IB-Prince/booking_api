package dev.bookingapi;

import dev.bookingapi.tenant.TenantService;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

// Tenants are the only identities, so Boot's default user and its logged password are switched off.
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@OpenAPIDefinition(
        info = @Info(
                title = "Booking API",
                version = "v1",
                description = "Multi-tenant appointment service that cannot double-book"),
        security = @SecurityRequirement(name = "apiKey"))
@SecurityScheme(
        name = "apiKey",
        type = SecuritySchemeType.APIKEY,
        in = SecuritySchemeIn.HEADER,
        paramName = "X-API-Key")
public class BookingApplication {

    private static final String CREATE_TENANT = "create-tenant";

    public static void main(String[] args) {
        var application = new SpringApplication(BookingApplication.class);
        var options = new DefaultApplicationArguments(args);
        if (!options.containsOption(CREATE_TENANT)) {
            application.run(args);
            return;
        }
        application.setWebApplicationType(WebApplicationType.NONE);
        try (var context = application.run(args)) {
            String name = String.join(",", options.getOptionValues(CREATE_TENANT));
            String apiKey = context.getBean(TenantService.class).create(name);
            // Printed, not logged, so the key never reaches the log pipeline as an event.
            System.out.println("API key (shown once, store it now): " + apiKey);
        }
    }
}
