package dev.bookingapi.tenant;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import java.util.UUID;

@Entity
class Tenant {

    @Id
    @GeneratedValue
    private UUID id;

    private String name;

    private byte[] apiKeyHash;

    protected Tenant() {
    }

    Tenant(String name, byte[] apiKeyHash) {
        this.name = name;
        this.apiKeyHash = apiKeyHash;
    }

    void replaceKey(byte[] apiKeyHash) {
        this.apiKeyHash = apiKeyHash;
    }

    UUID getId() {
        return id;
    }
}
