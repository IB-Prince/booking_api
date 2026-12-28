package dev.bookingapi.resource;

import java.time.Instant;

/** A span of real time. The end is not part of it, so touching intervals do not overlap. */
public record Interval(Instant start, Instant end) {
}
