package dev.bookingapi.tenant;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class TenantService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final TenantRepository tenants;

    TenantService(TenantRepository tenants) {
        this.tenants = tenants;
    }

    /** Creates a tenant and returns its API key. Only a hash is stored, so the key cannot be shown again. */
    public String create(String name) {
        if (name == null || name.isBlank() || name.length() > 200) {
            throw new IllegalArgumentException("Tenant name must have 1 to 200 characters");
        }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String apiKey = "bk_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        tenants.save(new Tenant(name.strip(), hash(apiKey)));
        return apiKey;
    }

    Optional<UUID> findIdByApiKey(String apiKey) {
        return tenants.findByApiKeyHash(hash(apiKey)).map(Tenant::getId);
    }

    /** Plain SHA-256 is enough: the key is 256 random bits, so there is nothing to guess or look up. */
    private static byte[] hash(String apiKey) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(apiKey.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java platform must provide SHA-256
        }
    }
}
