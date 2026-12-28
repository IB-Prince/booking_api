package dev.bookingapi;

import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test-only endpoints that fail in ways a caller cannot cause on purpose. */
@RestController
class FailingController {

    @GetMapping("/api/test/bug")
    void bug() {
        throw new IllegalStateException("internal detail");
    }

    /** What Spring throws when no database connection is free. */
    @GetMapping("/api/test/no-connection")
    void noConnection() {
        throw new CannotCreateTransactionException("internal detail");
    }
}
