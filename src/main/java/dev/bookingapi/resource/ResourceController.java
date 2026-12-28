package dev.bookingapi.resource;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/resources")
@Tag(name = "Resources")
class ResourceController {

    private final ResourceService service;

    ResourceController(ResourceService service) {
        this.service = service;
    }

    @PostMapping
    ResponseEntity<ResourceResponse> create(
            @AuthenticationPrincipal UUID tenantId, @Valid @RequestBody ResourceRequest request) {
        ResourceResponse created = service.create(tenantId, request);
        return ResponseEntity.created(URI.create("/api/v1/resources/" + created.id())).body(created);
    }

    @GetMapping
    List<ResourceResponse> list(@AuthenticationPrincipal UUID tenantId) {
        return service.list(tenantId);
    }

    @GetMapping("/{id}")
    ResourceResponse get(@AuthenticationPrincipal UUID tenantId, @PathVariable UUID id) {
        return service.get(tenantId, id);
    }

    @PutMapping("/{id}")
    ResourceResponse update(
            @AuthenticationPrincipal UUID tenantId, @PathVariable UUID id, @Valid @RequestBody ResourceRequest request) {
        return service.update(tenantId, id, request);
    }

    @GetMapping("/{id}/opening-hours")
    WeeklyHours getOpeningHours(@AuthenticationPrincipal UUID tenantId, @PathVariable UUID id) {
        return service.getOpeningHours(tenantId, id);
    }

    @PutMapping("/{id}/opening-hours")
    WeeklyHours replaceOpeningHours(
            @AuthenticationPrincipal UUID tenantId, @PathVariable UUID id, @Valid @RequestBody WeeklyHours week) {
        return service.replaceOpeningHours(tenantId, id, week);
    }
}
