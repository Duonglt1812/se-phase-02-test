package vn.edu.uet.cinema.persistence.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;
import vn.edu.uet.cinema.TestcontainersConfiguration;
import vn.edu.uet.cinema.business.ConflictException;
import vn.edu.uet.cinema.business.PageQuery;
import vn.edu.uet.cinema.business.PageSlice;
import vn.edu.uet.cinema.business.account.AccountService;
import vn.edu.uet.cinema.business.auditorium.Auditorium;
import vn.edu.uet.cinema.business.auditorium.AuditoriumService;
import vn.edu.uet.cinema.business.booking.BookingService;
import vn.edu.uet.cinema.business.booking.PaymentTransaction;
import vn.edu.uet.cinema.business.booking.PaymentTransactionRepository;
import vn.edu.uet.cinema.business.booking.PaymentTransactionStatus;
import vn.edu.uet.cinema.business.booking.PaymentTransactionType;
import vn.edu.uet.cinema.business.cinema.Cinema;
import vn.edu.uet.cinema.business.cinema.CinemaService;
import vn.edu.uet.cinema.business.movie.AgeRating;
import vn.edu.uet.cinema.business.movie.Movie;
import vn.edu.uet.cinema.business.movie.MovieService;
import vn.edu.uet.cinema.business.showtime.Showtime;
import vn.edu.uet.cinema.business.showtime.ShowtimeService;
import vn.edu.uet.cinema.business.showtime.inventory.AbandonOutcome;
import vn.edu.uet.cinema.business.showtime.inventory.BookedSeat;
import vn.edu.uet.cinema.business.showtime.inventory.Booking;
import vn.edu.uet.cinema.business.showtime.inventory.BookingStatus;
import vn.edu.uet.cinema.business.showtime.inventory.CancellationReason;
import vn.edu.uet.cinema.business.showtime.inventory.HoldOutcome;
import vn.edu.uet.cinema.business.showtime.inventory.PayOutcome;
import vn.edu.uet.cinema.business.showtime.inventory.SeatInventory;
import vn.edu.uet.cinema.business.showtime.inventory.SeatStatus;
import vn.edu.uet.cinema.config.BookingMetrics;

/**
 * Verification for Issue #48 (P10) and Issue #68 (P12):
 * - JpaSeatInventory.statuses() executes via JdbcClient mapping directly without dynamic JDK proxy.
 * - JpaSeatInventory.executePay() executes confirm update + transaction insert in 1 compound CTE round trip.
 * - UniqueClaim.hold() executes via JdbcClient CTE without Hibernate batch rollback warnings.
 * - ShowtimeService caches scheduled showtimes and evicts on cancel.
 * - hibernate.query.in_clause_parameter_padding: true is enabled in application.yml.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class SeatInventoryHotPathTest {

	@Autowired JdbcClient jdbc;
	@Autowired BookingEntityRepository jpa;
	@Autowired TransactionOperations transaction;
	@Autowired AccountService accounts;
	@Autowired CinemaService cinemas;
	@Autowired MovieService movies;
	@Autowired AuditoriumService auditoriums;
	@Autowired ShowtimeService showtimes;
	@Autowired BookingService bookings;
	@Autowired SeatInventory inventory;
	@Autowired PaymentTransactionRepository paymentTransactions;
	@Autowired Environment environment;

	private final Instant now = Instant.now();

	@Test
	void inClauseParameterPaddingConfigurationIsEnabled() {
		assertThat(environment.getProperty("spring.jpa.properties.hibernate.query.in_clause_parameter_padding"))
			.isEqualTo("true");
	}

	@Test
	void statusesReturnsOccupiedSeatStatusesViaJdbcClient() {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);
		UUID customer1 = customer();
		UUID customer2 = customer();
		UUID seat1 = hall.seats().get(0).id();
		UUID seat2 = hall.seats().get(1).id();

		Booking pending = bookings.book(customer1, showtimeId, List.of(seat1), now);
		Booking toPay = bookings.book(customer2, showtimeId, List.of(seat2), now);
		bookings.pay(customer2, toPay.id(), now);

		Map<UUID, SeatStatus> statuses = inventory.statuses(showtimeId, now);
		assertThat(statuses.get(seat1)).isEqualTo(SeatStatus.HELD);
		assertThat(statuses.get(seat2)).isEqualTo(SeatStatus.SOLD);
		assertThat(statuses.get(hall.seats().get(2).id())).isNull();
	}

	@Test
	void payWithSingleRoundTripCteConfirmsBookingAndRecordsPaymentTransaction() {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);
		UUID customerId = customer();
		UUID seatId = hall.seats().get(0).id();
		Booking pending = bookings.book(customerId, showtimeId, List.of(seatId), now);
		String key = "hotpath-pay-" + UUID.randomUUID();

		PayOutcome outcome = inventory.pay(customerId, pending.id(), now, key);
		assertThat(outcome).isInstanceOf(PayOutcome.Paid.class);
		Booking confirmed = ((PayOutcome.Paid) outcome).confirmed();
		assertThat(confirmed.status()).isEqualTo(BookingStatus.CONFIRMED);
		assertThat(confirmed.totalPrice()).isEqualTo(100_000L);

		List<PaymentTransaction> txs = paymentTransactions.findByBookingId(pending.id());
		assertThat(txs).hasSize(1);
		PaymentTransaction tx = txs.get(0);
		assertThat(tx.type()).isEqualTo(PaymentTransactionType.PAYMENT);
		assertThat(tx.status()).isEqualTo(PaymentTransactionStatus.COMPLETED);
		assertThat(tx.amount()).isEqualTo(100_000L);
		assertThat(tx.idempotencyKey()).isEqualTo(key);

		// Idempotent retry returns AlreadyPaid
		PayOutcome replay = inventory.pay(customerId, pending.id(), now, key);
		assertThat(replay).isInstanceOf(PayOutcome.AlreadyPaid.class);
	}

	@Test
	void showtimeScheduledCacheReturnsCachedShowtimeAndEvictsOnCancel() {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);

		Showtime first = showtimes.getScheduled(showtimeId);
		Showtime second = showtimes.getScheduled(showtimeId);
		assertThat(first).isSameAs(second);

		showtimes.cancel(showtimeId, CancellationReason.EMERGENCY, "Test cancel", now);
		assertThatThrownBy(() -> showtimes.getScheduled(showtimeId))
			.isInstanceOf(ConflictException.class)
			.hasMessageContaining("Cancelled");
	}

	@Test
	void holdWithJdbcClientCtePersistsSortedSeatsAndAvoidsBatchWarnings(CapturedOutput output) {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);
		UUID customer1 = customer();
		UUID customer2 = customer();
		List<UUID> sortedSeatIds = hall.seats().stream().map(s -> s.id()).sorted().toList();
		UUID lowerSeat = sortedSeatIds.get(0);
		UUID higherSeat = sortedSeatIds.get(1);
		UUID thirdSeat = sortedSeatIds.get(2);

		Booking request = new Booking(UUID.randomUUID(), customer1, showtimeId, BookingStatus.PENDING, now,
			now.plusSeconds(600), List.of(new BookedSeat(higherSeat, 120_000L), new BookedSeat(lowerSeat, 100_000L)));
		HoldOutcome held = inventory.hold(request, now);
		assertThat(held).isInstanceOf(HoldOutcome.Held.class);
		Booking saved = ((HoldOutcome.Held) held).booking();
		assertThat(saved.seats()).extracting(BookedSeat::seatId)
			.containsExactly(lowerSeat, higherSeat)
			.isSortedAccordingTo(Comparator.naturalOrder());

		// Same customer cannot hold a second booking while pending
		HoldOutcome pendingConflict = inventory.hold(new Booking(UUID.randomUUID(), customer1, showtimeId,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(thirdSeat, 100_000L))), now);
		assertThat(pendingConflict).isEqualTo(new HoldOutcome.CustomerHasPending(saved.id()));

		// Another customer competing for the held seat gets SeatsTaken without HHH100503 batch warning
		HoldOutcome seatConflict = inventory.hold(new Booking(UUID.randomUUID(), customer2, showtimeId,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(lowerSeat, 100_000L))), now);
		assertThat(seatConflict).isEqualTo(new HoldOutcome.SeatsTaken(List.of(lowerSeat)));
		assertThat(output.getOut()).doesNotContain("HHH100503");

		// After expiry, lapsed hold is reclaimed in the same hold call
		Instant afterExpiry = now.plusSeconds(601);
		HoldOutcome reclaimed = inventory.hold(new Booking(UUID.randomUUID(), customer2, showtimeId,
			BookingStatus.PENDING, afterExpiry, afterExpiry.plusSeconds(600),
			List.of(new BookedSeat(lowerSeat, 100_000L))), afterExpiry);
		assertThat(reclaimed).isInstanceOf(HoldOutcome.Held.class);
	}

	@Test
	void abandonViaJdbcClientDeletesPendingAndReportsNotPendingOrGone() {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);
		UUID owner = customer();
		UUID stranger = customer();
		UUID seat1 = hall.seats().get(0).id();
		UUID seat2 = hall.seats().get(1).id();

		Booking pending = bookings.book(owner, showtimeId, List.of(seat1), now);
		assertThat(inventory.abandon(stranger, pending.id())).isEqualTo(new AbandonOutcome.Gone());
		assertThat(inventory.abandon(owner, pending.id())).isEqualTo(new AbandonOutcome.Abandoned());
		assertThat(inventory.abandon(owner, pending.id())).isEqualTo(new AbandonOutcome.Gone());

		Booking paid = bookings.book(owner, showtimeId, List.of(seat2), now);
		bookings.pay(owner, paid.id(), now);
		assertThat(inventory.abandon(owner, paid.id())).isEqualTo(new AbandonOutcome.NotPending(BookingStatus.CONFIRMED));
	}

	@Test
	void bookingHistoryJdbcBatchingHandlesPagesAndOutOfRangePage() {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);
		UUID customerId = customer();
		UUID seat1 = hall.seats().get(0).id();
		UUID seat2 = hall.seats().get(1).id();
		UUID seat3 = hall.seats().get(2).id();

		Booking first = bookings.book(customerId, showtimeId, List.of(seat1, seat2), now);
		bookings.pay(customerId, first.id(), now);
		Booking second = bookings.book(customerId, showtimeId, List.of(seat3), now.plusSeconds(5));

		PageSlice<Booking> page0 = bookings.list(customerId, new PageQuery(0, 1));
		assertThat(page0.totalElements()).isEqualTo(2);
		assertThat(page0.items()).hasSize(1);
		assertThat(page0.items().get(0).id()).isEqualTo(second.id());
		assertThat(page0.items().get(0).seats()).hasSize(1);

		PageSlice<Booking> page1 = bookings.list(customerId, new PageQuery(1, 1));
		assertThat(page1.totalElements()).isEqualTo(2);
		assertThat(page1.items()).hasSize(1);
		assertThat(page1.items().get(0).id()).isEqualTo(first.id());
		assertThat(page1.items().get(0).seats()).hasSize(2);

		PageSlice<Booking> outOfRange = bookings.list(customerId, new PageQuery(5, 1));
		assertThat(outOfRange.items()).isEmpty();
		assertThat(outOfRange.totalElements()).isEqualTo(2);
	}

	@Test
	void movieAndCinemaCachesHitAndInvalidateOnWrite() {
		Cinema createdCinema = cinemas.create("Cache Cinema " + UUID.randomUUID(), "1 Cache St");
		Cinema cinemaHit1 = cinemas.get(createdCinema.id());
		Cinema cinemaHit2 = cinemas.get(createdCinema.id());
		assertThat(cinemaHit1).isSameAs(cinemaHit2);
		assertThat(cinemas.list()).isSameAs(cinemas.list());
		assertThat(cinemas.list(new PageQuery(0, 10))).isSameAs(cinemas.list(new PageQuery(0, 10)));

		Cinema updatedCinema = cinemas.update(createdCinema.id(), "Updated Cache Cinema", "2 Cache St");
		assertThat(cinemas.get(createdCinema.id())).isEqualTo(updatedCinema);

		Movie createdMovie = movies.create("Cache Movie", "Desc", 100, "Drama", AgeRating.P,
			LocalDate.parse("2026-09-01"), "poster");
		Movie movieHit1 = movies.get(createdMovie.id());
		Movie movieHit2 = movies.get(createdMovie.id());
		assertThat(movieHit1).isSameAs(movieHit2);
		assertThat(movies.list()).isSameAs(movies.list());
		assertThat(movies.list(new PageQuery(0, 10))).isSameAs(movies.list(new PageQuery(0, 10)));

		Movie updatedMovie = movies.update(createdMovie.id(), "Updated Cache Movie", "New Desc", 110, "Action",
			AgeRating.T13, LocalDate.parse("2026-10-01"), "poster-2");
		assertThat(movies.get(createdMovie.id())).isEqualTo(updatedMovie);
	}

	@Test
	void p15FastPathAndLazyLapsedCleanupHandlesMixedConflictsAndGoneShowtimes() {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);
		UUID customer1 = customer();
		UUID customer2 = customer();
		UUID liveSeat = hall.seats().get(0).id();
		UUID lapsedSeat = hall.seats().get(1).id();
		UUID thirdSeat = hall.seats().get(2).id();

		// Non-existent showtime returns ShowtimeGone from the single CTE fast path
		HoldOutcome gone = inventory.hold(new Booking(UUID.randomUUID(), customer1, UUID.randomUUID(),
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(liveSeat, 100_000L))), now);
		assertThat(gone).isEqualTo(new HoldOutcome.ShowtimeGone());

		// customer1 holds lapsedSeat in the past (expires before now) and customer2 holds liveSeat at now
		Instant past = now.minusSeconds(700);
		assertThat(inventory.hold(new Booking(UUID.randomUUID(), customer1, showtimeId, BookingStatus.PENDING,
			past, past.plusSeconds(600), List.of(new BookedSeat(lapsedSeat, 100_000L))), past))
			.isInstanceOf(HoldOutcome.Held.class);
		assertThat(inventory.hold(new Booking(UUID.randomUUID(), customer2, showtimeId, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(liveSeat, 100_000L))), now))
			.isInstanceOf(HoldOutcome.Held.class);

		// Mixed [lapsedSeat, liveSeat] conflict reports only liveSeat without treating lapsedSeat as taken
		HoldOutcome mixed = inventory.hold(new Booking(UUID.randomUUID(), customer(), showtimeId,
			BookingStatus.PENDING, now, now.plusSeconds(600),
			List.of(new BookedSeat(lapsedSeat, 100_000L), new BookedSeat(liveSeat, 100_000L))), now);
		assertThat(mixed).isEqualTo(new HoldOutcome.SeatsTaken(List.of(liveSeat)));

		// customer1's own lapsed hold on lapsedSeat does not block customer1 booking thirdSeat via fallback cleanup
		HoldOutcome ownReclaimed = inventory.hold(new Booking(UUID.randomUUID(), customer1, showtimeId,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(thirdSeat, 100_000L))), now);
		assertThat(ownReclaimed).isInstanceOf(HoldOutcome.Held.class);

		// Cancelled showtime returns ShowtimeCancelled from the single CTE fast path
		showtimes.cancel(showtimeId, CancellationReason.EMERGENCY, "Cancel test", now);
		HoldOutcome cancelled = inventory.hold(new Booking(UUID.randomUUID(), customer(), showtimeId,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(lapsedSeat, 100_000L))), now);
		assertThat(cancelled).isEqualTo(new HoldOutcome.ShowtimeCancelled());
	}

	@Test
	void raceAbandonBeforeConflictLookupSkipsFallbackTransactionAndReturnsFreeAgain() {
		Auditorium hall = auditorium();
		UUID showtimeId = showtime(hall);
		UUID seatId = hall.seats().get(0).id();
		UUID winnerId = customer();
		UUID loserId = customer();

		Booking winner = bookings.book(winnerId, showtimeId, List.of(seatId), now);

		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		AtomicBoolean abandonOnLookup = new AtomicBoolean(true);
		BookingMetrics hookMetrics = new BookingMetrics(registry) {
			@Override
			public <T> T timeDbQuery(String operation, String step, String strategy, Supplier<T> query) {
				if ("conflict_lookup".equals(step) && abandonOnLookup.compareAndSet(true, false)) {
					inventory.abandon(winnerId, winner.id());
				}
				return super.timeDbQuery(operation, step, strategy, query);
			}
		};
		UniqueClaim claim = new UniqueClaim(jpa, transaction, hookMetrics, "unique", jdbc);

		HoldOutcome outcome = claim.hold(new Booking(UUID.randomUUID(), loserId, showtimeId, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(seatId, 100_000L))), now);

		assertThat(outcome).isEqualTo(new HoldOutcome.SeatsTaken(List.of()));
		assertThat(registry.get(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "persist_booking").timer().count()).isEqualTo(1L);
		assertThat(registry.find(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "delete_lapsed_holds").timer()).isNull();
		assertThat(claim.isHotShowtime(showtimeId)).isFalse();

		// Seat was truly freed by winner's abandon, so a retry succeeds immediately.
		HoldOutcome retry = claim.hold(new Booking(UUID.randomUUID(), loserId, showtimeId, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(seatId, 100_000L))), now);
		assertThat(retry).isInstanceOf(HoldOutcome.Held.class);
	}

	@Test
	void adaptivePreCheckAvoidsWriteRollbacksOnContentionAndLeavesColdShowtimesZeroOverhead() {
		Auditorium hall = auditorium();
		Auditorium coldHall = auditorium();
		UUID hotShowtime = showtime(hall);
		UUID coldShowtime = showtime(coldHall);
		UUID seat1 = hall.seats().get(0).id();
		UUID seat2 = hall.seats().get(1).id();
		UUID seat3 = hall.seats().get(2).id();
		UUID seat4 = hall.seats().get(3).id();
		UUID coldSeat = coldHall.seats().get(0).id();

		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		AtomicLong nanos = new AtomicLong(1_000_000_000L);
		UniqueClaim claim = new UniqueClaim(jpa, transaction, new BookingMetrics(registry), "unique", jdbc,
			nanos::get, 3_000_000_000L);

		// 1. Cold showtime fast path has zero pre-check overhead.
		UUID holder1 = customer();
		HoldOutcome firstHold = claim.hold(new Booking(UUID.randomUUID(), holder1, hotShowtime, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(seat1, 100_000L))), now);
		assertThat(firstHold).isInstanceOf(HoldOutcome.Held.class);
		UUID holder1BookingId = ((HoldOutcome.Held) firstHold).booking().id();
		assertThat(claim.isHotShowtime(hotShowtime)).isFalse();
		assertThat(registry.find(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "pre_check").timer()).isNull();

		// 2. First seat conflict triggers adaptive contention window on hotShowtime.
		HoldOutcome firstConflict = claim.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(seat1, 100_000L))), now);
		assertThat(firstConflict).isEqualTo(new HoldOutcome.SeatsTaken(List.of(seat1)));
		assertThat(claim.isHotShowtime(hotShowtime)).isTrue();
		long persistAfterFirstConflict = registry.get(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "persist_booking").timer().count();
		assertThat(persistAfterFirstConflict).isEqualTo(2L);

		// 3. Subsequent contended requests hit read-only pre-check without opening any write tx.
		for (int i = 0; i < 10; i++) {
			HoldOutcome preChecked = claim.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime,
				BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(seat1, 100_000L))), now);
			assertThat(preChecked).isEqualTo(new HoldOutcome.SeatsTaken(List.of(seat1)));
		}
		// B4 precedence preserved in pre-check: CustomerHasPending takes priority over SeatsTaken.
		HoldOutcome pendingConflict = claim.hold(new Booking(UUID.randomUUID(), holder1, hotShowtime,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(seat1, 100_000L))), now);
		assertThat(pendingConflict).isEqualTo(new HoldOutcome.CustomerHasPending(holder1BookingId));

		assertThat(registry.get(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "pre_check").timer().count()).isEqualTo(11L);
		assertThat(registry.get(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "persist_booking").timer().count())
			.isEqualTo(persistAfterFirstConflict);

		// 4. Another cold showtime incurs zero pre-check queries.
		HoldOutcome coldHold = claim.hold(new Booking(UUID.randomUUID(), customer(), coldShowtime,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(coldSeat, 100_000L))), now);
		assertThat(coldHold).isInstanceOf(HoldOutcome.Held.class);
		assertThat(registry.get(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "pre_check").timer().count()).isEqualTo(11L);

		// 5. Lapsed hold on a hot showtime still reclaims via fallback cleanup.
		Instant past = now.minusSeconds(700);
		assertThat(inventory.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime, BookingStatus.PENDING,
			past, past.plusSeconds(600), List.of(new BookedSeat(seat2, 100_000L))), past))
			.isInstanceOf(HoldOutcome.Held.class);
		HoldOutcome reclaimed = claim.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime,
			BookingStatus.PENDING, now, now.plusSeconds(600), List.of(new BookedSeat(seat2, 100_000L))), now);
		assertThat(reclaimed).isInstanceOf(HoldOutcome.Held.class);
		assertThat(claim.isHotShowtime(hotShowtime)).isFalse();

		// 6. Window expiry cools showtime down automatically.
		assertThat(claim.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(seat1, 100_000L))), now))
			.isEqualTo(new HoldOutcome.SeatsTaken(List.of(seat1)));
		assertThat(claim.isHotShowtime(hotShowtime)).isTrue();
		nanos.addAndGet(3_000_000_001L);
		assertThat(claim.isHotShowtime(hotShowtime)).isFalse();
		long preChecksBeforeCoolHold = registry.get(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "pre_check").timer().count();
		assertThat(claim.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(seat3, 100_000L))), now))
			.isInstanceOf(HoldOutcome.Held.class);
		assertThat(registry.get(BookingMetrics.DB_QUERY_TIMER)
			.tag("operation", "hold").tag("step", "pre_check").timer().count()).isEqualTo(preChecksBeforeCoolHold);

		// 7. Cancelled hot showtime returns ShowtimeCancelled from pre-check and clears hot state.
		assertThat(claim.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(seat1, 100_000L))), now))
			.isEqualTo(new HoldOutcome.SeatsTaken(List.of(seat1)));
		showtimes.cancel(hotShowtime, CancellationReason.EMERGENCY, "P19 cancel", now);
		assertThat(claim.hold(new Booking(UUID.randomUUID(), customer(), hotShowtime, BookingStatus.PENDING,
			now, now.plusSeconds(600), List.of(new BookedSeat(seat4, 100_000L))), now))
			.isEqualTo(new HoldOutcome.ShowtimeCancelled());
		assertThat(claim.isHotShowtime(hotShowtime)).isFalse();
	}

	private UUID customer() {
		return accounts.registerCustomer("hotpath-" + UUID.randomUUID() + "@example.com", "password123", "Customer").id();
	}

	private Auditorium auditorium() {
		UUID cinemaId = cinemas.create("Cinema " + UUID.randomUUID(), "Address").id();
		return auditoriums.create(cinemaId, "Hall", 2, 2, List.of(), List.of());
	}

	private UUID showtime(Auditorium hall) {
		UUID movieId = movies.create("Hotpath Film", "Synopsis", 90, "Drama", AgeRating.P,
			LocalDate.parse("2026-09-01"), "poster").id();
		return showtimes.create(movieId, hall.id(), now.plus(1, ChronoUnit.DAYS), 100_000).id();
	}
}
