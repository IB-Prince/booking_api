package dev.bookingapi.booking;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

@Entity
class Booking {

    enum Status { CONFIRMED, CANCELLED }

    @Id
    @GeneratedValue
    private UUID id;

    private UUID tenantId;

    private UUID resourceId;

    private Instant startsAt;

    private Instant endsAt;

    @Enumerated(EnumType.STRING)
    private Status status = Status.CONFIRMED;

    private String customerName;

    private String customerContact;

    private String idempotencyKey;

    private byte[] requestHash;

    protected Booking() {
    }

    Booking(UUID tenantId, UUID resourceId, Instant startsAt, Instant endsAt,
            String customerName, String customerContact) {
        this.tenantId = tenantId;
        this.resourceId = resourceId;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.customerName = customerName;
        this.customerContact = customerContact;
    }

    void rememberRequest(String idempotencyKey, byte[] requestHash) {
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
    }

    boolean wasCreatedBy(byte[] requestHash) {
        return Arrays.equals(this.requestHash, requestHash);
    }

    void moveTo(Instant startsAt, Instant endsAt) {
        this.startsAt = startsAt;
        this.endsAt = endsAt;
    }

    void cancel() {
        status = Status.CANCELLED;
    }

    UUID getId() {
        return id;
    }

    UUID getResourceId() {
        return resourceId;
    }

    Instant getStartsAt() {
        return startsAt;
    }

    Instant getEndsAt() {
        return endsAt;
    }

    Status getStatus() {
        return status;
    }

    String getCustomerName() {
        return customerName;
    }

    String getCustomerContact() {
        return customerContact;
    }
}
