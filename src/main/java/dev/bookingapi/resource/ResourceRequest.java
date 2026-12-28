package dev.bookingapi.resource;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ResourceRequest(
        @NotBlank @Size(max = 200)
        @Pattern(regexp = "\\P{Cc}*", message = "must not contain control characters")
        @Schema(example = "Dr Rahman") String name,

        @NotBlank
        @Schema(example = "Asia/Dhaka", description = "IANA time zone name") String timeZone,

        @NotNull @Min(1) @Max(1440)
        @Schema(example = "30") Integer slotMinutes,

        @Schema(description = "Defaults to true on create, and stays unchanged on update when omitted") Boolean active) {
}
