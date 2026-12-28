package dev.bookingapi;

import dev.bookingapi.tenant.TenantService;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import java.util.UUID;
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
    private static final String REPLACE_KEY = "replace-key";

    public static void main(String[] args) {
        var application = new SpringApplication(BookingApplication.class);
        var options = new DefaultApplicationArguments(args);
        if (!options.containsOption(CREATE_TENANT) && !options.containsOption(REPLACE_KEY)) {
            application.run(args);
            return;
        }
        application.setWebApplicationType(WebApplicationType.NONE);
        try (var context = application.run(args)) {
            var tenants = context.getBean(TenantService.class);
            if (options.containsOption(CREATE_TENANT)) {
                String apiKey = tenants.create(String.join(",", options.getOptionValues(CREATE_TENANT)));
                System.out.println("Tenant id: " + tenants.findIdByApiKey(apiKey).orElseThrow());
                printKey(apiKey);
            }
            if (options.containsOption(REPLACE_KEY)) {
                printKey(tenants.replaceKey(UUID.fromString(String.join(",", options.getOptionValues(REPLACE_KEY)))));
            }
        }
    }

    /** Printed, not logged, so the key never reaches the log pipeline as an event. */
    private static void printKey(String apiKey) {
        System.out.println("API key (shown once, store it now): " + apiKey);
    }
}
