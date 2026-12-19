package vn.edu.uet.cinema.persistence.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionOperations;
import vn.edu.uet.cinema.business.showtime.inventory.BookedSeat;
import vn.edu.uet.cinema.business.showtime.inventory.Booking;
import vn.edu.uet.cinema.business.showtime.inventory.BookingStatus;
import vn.edu.uet.cinema.business.showtime.inventory.HoldOutcome;

class SeatRowsClaimTest {

	private final Instant now = Instant.parse("2026-12-01T00:00:00Z");
	private final UUID seatId = UUID.randomUUID();
	private final Booking booking = new Booking(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
		BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(seatId, 100_000)));
	private final BookingEntityRepository jpa = mock(BookingEntityRepository.class);
	private final SeatRowsClaim claim = new SeatRowsClaim(jpa, TransactionOperations.withoutTransaction());

	@Test
	void absentShowtimeStopsBeforeAnyBookingOrSeatWrites() {
		when(jpa.lockShowtimeStatus(booking.showtimeId())).thenReturn(null);

		assertThat(claim.hold(booking, now)).isEqualTo(new HoldOutcome.ShowtimeGone());
		verify(jpa).lockShowtimeStatus(booking.showtimeId());
		verifyNoMoreInteractions(jpa);
	}

	@ParameterizedTest
	@ValueSource(strings = {"showtime_seat_showtime_id_fkey", "fk_booking_showtime"})
	void showtimeForeignKeyViolationsBecomeShowtimeGone(String constraint) {
		when(jpa.lockShowtimeStatus(booking.showtimeId())).thenReturn("SCHEDULED");
		when(jpa.findLivePending(booking.customerId(), now)).thenReturn(Optional.empty());
		when(jpa.claimSeats(booking.showtimeId(), new UUID[] {seatId}, booking.id())).thenThrow(violation(constraint));

		assertThat(claim.hold(booking, now)).isEqualTo(new HoldOutcome.ShowtimeGone());
	}

	@Test
	void unrelatedForeignKeyViolationIsPropagated() {
		when(jpa.lockShowtimeStatus(booking.showtimeId())).thenReturn("SCHEDULED");
		when(jpa.findLivePending(booking.customerId(), now)).thenReturn(Optional.empty());
		DataIntegrityViolationException error = violation("showtime_seat_seat_id_fkey");
		when(jpa.claimSeats(booking.showtimeId(), new UUID[] {seatId}, booking.id())).thenThrow(error);

		assertThatThrownBy(() -> claim.hold(booking, now)).isSameAs(error);
	}

	private static DataIntegrityViolationException violation(String constraint) {
		return new DataIntegrityViolationException("claim failed",
			new SQLException("violates foreign key constraint \"" + constraint + "\"", "23503"));
	}
}
