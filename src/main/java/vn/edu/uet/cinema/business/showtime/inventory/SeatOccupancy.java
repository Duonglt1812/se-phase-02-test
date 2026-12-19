package vn.edu.uet.cinema.business.showtime.inventory;

import java.time.Instant;

/** An occupied seat and, for a HELD seat, the actual end of its Hold. */
public record SeatOccupancy(SeatStatus status, Instant expiresAt) {
}
