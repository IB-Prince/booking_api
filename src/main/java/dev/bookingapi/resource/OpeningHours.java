package dev.bookingapi.resource;

import jakarta.persistence.Embeddable;

/** One weekly window in local time. Day is ISO (1 = Monday); minutes count from midnight, 1440 being 24:00. */
@Embeddable
record OpeningHours(int dayOfWeek, int opensMinute, int closesMinute) {
}
