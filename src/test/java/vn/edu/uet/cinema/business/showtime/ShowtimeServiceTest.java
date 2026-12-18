package vn.edu.uet.cinema.business.showtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import vn.edu.uet.cinema.business.ConflictException;
import vn.edu.uet.cinema.business.NotFoundException;
import vn.edu.uet.cinema.business.audit.AuditAction;
import vn.edu.uet.cinema.business.audit.AuditTargetType;
import vn.edu.uet.cinema.business.audit.InMemoryAuditLogs;
import vn.edu.uet.cinema.business.auditorium.Auditorium;
import vn.edu.uet.cinema.business.auditorium.AuditoriumService;
import vn.edu.uet.cinema.business.auditorium.InMemoryAuditoriums;
import vn.edu.uet.cinema.business.auditorium.Seat;
import vn.edu.uet.cinema.business.auditorium.SeatType;
import vn.edu.uet.cinema.business.cinema.CinemaService;
import vn.edu.uet.cinema.business.cinema.InMemoryCinemas;
import vn.edu.uet.cinema.business.movie.AgeRating;
import vn.edu.uet.cinema.business.movie.InMemoryMovies;
import vn.edu.uet.cinema.business.movie.Movie;
import vn.edu.uet.cinema.business.movie.MovieService;
import vn.edu.uet.cinema.business.showtime.inventory.BookedSeat;
import vn.edu.uet.cinema.business.showtime.inventory.Booking;
import vn.edu.uet.cinema.business.showtime.inventory.BookingStatus;
import vn.edu.uet.cinema.business.showtime.inventory.Cancellation;
import vn.edu.uet.cinema.business.showtime.inventory.CancellationReason;
import vn.edu.uet.cinema.business.showtime.inventory.InMemorySeatInventory;
import vn.edu.uet.cinema.business.showtime.inventory.SeatStatus;

class ShowtimeServiceTest {

	private static final Instant STARTS_AT = Instant.parse("2026-10-01T14:00:00Z");

	private final InMemoryAuditLogs auditLogs = new InMemoryAuditLogs();
	private final InMemoryAuditoriums auditoriumRows = new InMemoryAuditoriums();
	private final InMemoryShowtimes repository = new InMemoryShowtimes(auditoriumRows, auditLogs);
	private final InMemorySeatInventory bookings = new InMemorySeatInventory(repository, auditLogs);
	private final InMemoryMovies movieRows = new InMemoryMovies();
	private final MovieService movies = new MovieService(movieRows, repository);
	private final AuditoriumService auditoriums = new AuditoriumService(
		new CinemaService(new InMemoryCinemas(), auditoriumRows), auditoriumRows, repository);
	private final ShowtimeService service = new ShowtimeService(movies, auditoriums, repository, bookings);

	private final UUID auditoriumId = auditoriumRows.save(new Auditorium(UUID.randomUUID(), UUID.randomUUID(), "Hall",
		1, 1, List.of())).id();

	@Test
	void rejectsNonPositiveBasePrice() {
		assertThatThrownBy(() -> service.create(UUID.randomUUID(), UUID.randomUUID(), Instant.now(), 0))
			.isInstanceOf(InvalidShowtimeException.class);
	}

	@Test
	void rejectsBasePriceAboveTheMaximumAndAcceptsTheMaximum() {
		UUID movieId = movie(120);

		assertThatThrownBy(() -> service.create(movieId, auditoriumId, STARTS_AT, SeatPricing.MAX_BASE_PRICE + 1))
			.isInstanceOf(InvalidShowtimeException.class);
		assertThat(service.create(movieId, auditoriumId, STARTS_AT, SeatPricing.MAX_BASE_PRICE).basePrice())
			.isEqualTo(SeatPricing.MAX_BASE_PRICE);
	}

	@Test
	void pricedSeatsReadEachAuditoriumsLayoutOnce() {
		Showtime first = withSeats();
		Showtime sameHall = repository.save(new Showtime(UUID.randomUUID(), UUID.randomUUID(), first.auditoriumId(),
			STARTS_AT.plusSeconds(86_400), STARTS_AT.plusSeconds(86_400 + 8_100), 50_000L));
		Seat other = new Seat(UUID.randomUUID(), "A", 1, SeatType.STANDARD);
		Auditorium otherHall = auditoriumRows.save(new Auditorium(UUID.randomUUID(), UUID.randomUUID(), "Other", 1, 1,
			List.of(other)));
		Showtime elsewhere = repository.save(new Showtime(UUID.randomUUID(), UUID.randomUUID(), otherHall.id(),
			STARTS_AT, STARTS_AT.plusSeconds(8_100), 100_000L));
		AtomicInteger reads = new AtomicInteger();
		AuditoriumService counting = new AuditoriumService(new CinemaService(new InMemoryCinemas(), auditoriumRows),
			auditoriumRows, repository) {
			@Override
			public Auditorium get(UUID id) {
				reads.incrementAndGet();
				return super.get(id);
			}
		};
		ShowtimeService cached = new ShowtimeService(movies, counting, repository, bookings);

		cached.pricedSeats(first);
		Map<UUID, PricedSeat> again = cached.pricedSeats(sameHall);
		Map<UUID, PricedSeat> otherPrices = cached.pricedSeats(elsewhere);

		assertThat(again.keySet()).containsExactly(standard.id(), vip.id(), couple.id(), lapsed.id());
		assertThat(again.get(standard.id()).price()).isEqualTo(50_000L);
		assertThat(otherPrices).containsOnlyKeys(other.id());
		assertThat(reads).hasValue(2);
	}

	@Test
	void seatsByIdCachesPerAuditoriumAndReturnsEverySeat() {
		Showtime showtime = withSeats();
		AtomicInteger reads = new AtomicInteger();
		AuditoriumService counting = new AuditoriumService(new CinemaService(new InMemoryCinemas(), auditoriumRows),
			auditoriumRows, repository) {
			@Override
			public Auditorium get(UUID id) {
				reads.incrementAndGet();
				return super.get(id);
			}
		};
		ShowtimeService cached = new ShowtimeService(movies, counting, repository, bookings);

		Map<UUID, Seat> firstLookup = cached.seatsById(showtime.auditoriumId());
		Map<UUID, Seat> secondLookup = cached.seatsById(showtime.auditoriumId());

		assertThat(firstLookup).containsOnlyKeys(standard.id(), vip.id(), couple.id(), lapsed.id());
		assertThat(secondLookup).isSameAs(firstLookup);
		assertThat(reads).hasValue(1);
	}

	@Test
	void creationSnapshotsMovieDurationPlusCleaningTime() {
		UUID movieId = movie(120);

		Showtime showtime = service.create(movieId, auditoriumId, STARTS_AT, 100_000L);

		assertThat(showtime.startsAt()).isEqualTo(STARTS_AT);
		assertThat(showtime.endsAt()).isEqualTo(Instant.parse("2026-10-01T16:15:00Z"));
		assertThat(showtime.basePrice()).isEqualTo(100_000L);
		assertThat(showtime.movieId()).isEqualTo(movieId);
		assertThat(showtime.auditoriumId()).isEqualTo(auditoriumId);
		assertThat(service.get(showtime.id())).isEqualTo(showtime);
	}

	@Test
	void overlappingShowtimeInSameAuditoriumIsRejected() {
		UUID movieId = movie(120);
		service.create(movieId, auditoriumId, STARTS_AT, 100_000);

		assertThatThrownBy(() -> service.create(movieId, auditoriumId, STARTS_AT.plusSeconds(134 * 60), 100_000))
			.isInstanceOf(ConflictException.class);
		service.create(movieId, auditoriumId, STARTS_AT.plusSeconds(135 * 60), 100_000);
	}

	@Test
	void durationArithmeticDoesNotOverflow() {
		UUID movieId = movie(Integer.MAX_VALUE);

		assertThat(service.create(movieId, auditoriumId, STARTS_AT, 100_000L).endsAt())
			.isEqualTo(STARTS_AT.plusSeconds(((long) Integer.MAX_VALUE + 15) * 60));
	}

	@Test
	void cancellingReturnsTheCancelledShowtimeAndSettlesItsBookings() {
		Showtime scheduled = scheduled();
		Instant now = Instant.parse("2026-10-01T15:00:00Z");
		Booking pending = booking(scheduled, BookingStatus.PENDING, now.plusSeconds(60));
		Booking confirmed = booking(scheduled, BookingStatus.CONFIRMED, now.minusSeconds(60));

		Showtime cancelled = service.cancel(scheduled.id(), CancellationReason.EMERGENCY, "Fire alarm", now);

		assertThat(cancelled).isEqualTo(new Showtime(scheduled.id(), scheduled.movieId(), scheduled.auditoriumId(),
			scheduled.startsAt(), scheduled.endsAt(), scheduled.basePrice(), ShowtimeStatus.CANCELLED,
			new Cancellation(CancellationReason.EMERGENCY, "Fire alarm")));
		assertThat(service.get(scheduled.id())).isEqualTo(cancelled);
		assertThat(bookings.rows()).doesNotContainKey(pending.id());
		assertThat(bookings.rows().get(confirmed.id()).status()).isEqualTo(BookingStatus.REFUNDED);
	}

	@Test
	void unknownShowtimeCannotBeCancelled() {
		assertThatThrownBy(() -> service.cancel(UUID.randomUUID(), CancellationReason.EMERGENCY, null, Instant.now()))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void endedOrAlreadyCancelledShowtimeCannotBeCancelled() {
		Showtime ended = scheduled();
		Showtime twice = scheduled();
		Instant now = Instant.parse("2026-10-01T13:00:00Z");
		service.cancel(twice.id(), CancellationReason.EMERGENCY, null, now);

		assertThatThrownBy(() -> service.cancel(ended.id(), CancellationReason.POWER_OUTAGE, null, ended.endsAt()))
			.isInstanceOf(ConflictException.class);
		assertThatThrownBy(() -> service.cancel(twice.id(), CancellationReason.POWER_OUTAGE, null, now))
			.isInstanceOf(ConflictException.class);
	}

	@Test
	void otherNeedsANoteAndABlankNoteIsNoNote() {
		Showtime showtime = scheduled();
		Instant now = Instant.parse("2026-10-01T13:00:00Z");

		for (String missing : new String[] {null, "", "   "}) {
			assertThatThrownBy(() -> service.cancel(showtime.id(), CancellationReason.OTHER, missing, now))
				.as("note %s", missing).isInstanceOf(InvalidShowtimeException.class);
		}
		assertThat(service.cancel(showtime.id(), CancellationReason.EQUIPMENT_FAILURE, "  ", now).cancellation())
			.isEqualTo(new Cancellation(CancellationReason.EQUIPMENT_FAILURE, null));
	}

	@Test
	void noteIsAtMostTwoHundredCharacters() {
		Showtime showtime = scheduled();
		Instant now = Instant.parse("2026-10-01T13:00:00Z");

		assertThatThrownBy(() -> service.cancel(showtime.id(), CancellationReason.OTHER, "x".repeat(201), now))
			.isInstanceOf(InvalidShowtimeException.class);
		assertThat(service.cancel(showtime.id(), CancellationReason.OTHER, "x".repeat(200), now).cancellation().note())
			.hasSize(200);
	}

	@Test
	void deletingAtAFixedTimeRemovesLapsedHoldsButALiveHoldBlocks() {
		Instant now = Instant.parse("2026-10-01T13:00:00Z");
		Showtime lapsedOnly = scheduled();
		Booking lapsed = booking(lapsedOnly, BookingStatus.PENDING, now.minusSeconds(1));
		Showtime held = scheduled();
		booking(held, BookingStatus.PENDING, now.plusSeconds(1));

		service.delete(lapsedOnly.id(), now);

		assertThatThrownBy(() -> service.get(lapsedOnly.id())).isInstanceOf(NotFoundException.class);
		assertThat(bookings.rows()).doesNotContainKey(lapsed.id());
		assertThatThrownBy(() -> service.delete(held.id(), now)).isInstanceOf(ConflictException.class);
		assertThat(service.get(held.id())).isEqualTo(held);
	}

	@Test
	void unknownShowtimeCannotBeDeleted() {
		assertThatThrownBy(() -> service.delete(UUID.randomUUID(), Instant.now()))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void pricedSeatsPriceEachSeatTypeFromTheBasePrice() {
		Showtime showtime = withSeats();

		assertThat(service.pricedSeats(showtime)).containsExactly(
			Map.entry(standard.id(), new PricedSeat(standard, 100_000)), Map.entry(vip.id(), new PricedSeat(vip, 120_000)),
			Map.entry(couple.id(), new PricedSeat(couple, 210_000)), Map.entry(lapsed.id(), new PricedSeat(lapsed, 100_000)));
	}

	@Test
	void seatMapShowsPriceAndStatusOfEverySeat() {
		Showtime showtime = withSeats();
		Instant now = Instant.parse("2026-10-01T13:00:00Z");
		booking(showtime, BookingStatus.PENDING, now.plusSeconds(1), standard);
		booking(showtime, BookingStatus.CONFIRMED, now.minusSeconds(1), vip);
		booking(showtime, BookingStatus.PENDING, now, couple);
		booking(showtime, BookingStatus.PENDING, now.minusSeconds(1), lapsed);

		assertThat(service.seatMap(showtime.id(), now)).containsExactly(
			new SeatMapEntry(new PricedSeat(standard, 100_000), SeatStatus.HELD),
			new SeatMapEntry(new PricedSeat(vip, 120_000), SeatStatus.SOLD),
			new SeatMapEntry(new PricedSeat(couple, 210_000), SeatStatus.AVAILABLE),
			new SeatMapEntry(new PricedSeat(lapsed, 100_000), SeatStatus.AVAILABLE));
	}

	@Test
	void seatMapOfAnUnknownShowtimeIsNotFoundAndOfACancelledOneAConflict() {
		Showtime cancelled = withSeats();
		Instant now = Instant.parse("2026-10-01T13:00:00Z");
		service.cancel(cancelled.id(), CancellationReason.EMERGENCY, null, now);

		assertThatThrownBy(() -> service.seatMap(UUID.randomUUID(), now)).isInstanceOf(NotFoundException.class);
		assertThatThrownBy(() -> service.seatMap(cancelled.id(), now)).isInstanceOf(ConflictException.class)
			.hasMessage("Showtime is Cancelled");
	}

	@Test
	void auditedShowtimeCreateCancelAndDeleteRecordStructuredEntriesOnlyOnSuccess() {
		UUID adminId = UUID.randomUUID();
		UUID movieId = movie(120);
		Instant now = Instant.parse("2026-10-01T13:00:00Z");

		Showtime created = service.create(adminId, movieId, auditoriumId, STARTS_AT, 100_000L, now);
		assertThatThrownBy(() -> service.create(adminId, movieId, auditoriumId, STARTS_AT.plusSeconds(60), 100_000L, now))
			.isInstanceOf(ConflictException.class);

		booking(created, BookingStatus.PENDING, now.plusSeconds(600));
		booking(created, BookingStatus.CONFIRMED, now.minusSeconds(60));
		service.cancel(adminId, created.id(), CancellationReason.EQUIPMENT_FAILURE, "Bulb failed", now);
		assertThatThrownBy(() -> service.cancel(adminId, created.id(), CancellationReason.POWER_OUTAGE, null, now))
			.isInstanceOf(ConflictException.class);

		Showtime deletable = service.create(adminId, movieId, auditoriumId, STARTS_AT.plusSeconds(20_000), 90_000L, now);
		booking(deletable, BookingStatus.PENDING, now.minusSeconds(1));
		service.delete(adminId, deletable.id(), now);
		assertThatThrownBy(() -> service.delete(adminId, deletable.id(), now)).isInstanceOf(NotFoundException.class);

		assertThat(auditLogs.all()).extracting(e -> e.action())
			.containsExactly(
				AuditAction.SHOWTIME_CREATED,
				AuditAction.SHOWTIME_CANCELLED,
				AuditAction.SHOWTIME_CREATED,
				AuditAction.SHOWTIME_DELETED);
		assertThat(auditLogs.all()).allSatisfy(e -> {
			assertThat(e.actorId()).isEqualTo(adminId);
			assertThat(e.targetType()).isEqualTo(AuditTargetType.SHOWTIME);
		});
		assertThat(auditLogs.all().get(1).details())
			.contains("\"reason\":\"EQUIPMENT_FAILURE\"")
			.contains("\"deletedPendingBookings\":1")
			.contains("\"refundedConfirmedBookings\":1");
		assertThat(auditLogs.all().get(3).details()).contains("\"purgedLapsedHolds\":1");
	}

	@Test
	void listCachesResultsAndInvalidatesOnCreateCancelAndDelete() {
		AtomicInteger listReads = new AtomicInteger();
		InMemoryShowtimes countingRepo = new InMemoryShowtimes(auditoriumRows, auditLogs) {
			@Override
			public List<Showtime> findByStartsAtBetween(Instant fromInclusive, Instant toExclusive, UUID cinemaId,
				UUID movieId) {
				listReads.incrementAndGet();
				return super.findByStartsAtBetween(fromInclusive, toExclusive, cinemaId, movieId);
			}
		};
		InMemorySeatInventory countingInventory = new InMemorySeatInventory(countingRepo, auditLogs);
		ShowtimeService cached = new ShowtimeService(movies, auditoriums, countingRepo, countingInventory);
		UUID movieId = movie(120);
		Instant from = STARTS_AT.minusSeconds(3600);
		Instant to = STARTS_AT.plusSeconds(86_400);

		Showtime first = cached.create(movieId, auditoriumId, STARTS_AT, 100_000);
		assertThat(cached.list(from, to, null, null)).containsExactly(first);
		assertThat(cached.list(from, to, null, null)).containsExactly(first);
		assertThat(listReads).hasValue(1);

		Showtime second = cached.create(movieId, auditoriumId, STARTS_AT.plusSeconds(14_400), 100_000);
		assertThat(cached.list(from, to, null, null)).containsExactly(first, second);
		assertThat(cached.list(from, to, null, null)).containsExactly(first, second);
		assertThat(listReads).hasValue(2);

		cached.cancel(first.id(), CancellationReason.EMERGENCY, null, STARTS_AT.minusSeconds(60));
		assertThat(cached.list(from, to, null, null)).containsExactly(second);
		assertThat(listReads).hasValue(3);

		cached.delete(second.id(), STARTS_AT.minusSeconds(60));
		assertThat(cached.list(from, to, null, null)).isEmpty();
		assertThat(listReads).hasValue(4);
	}

	@Test
	void seatMapReusesCachedPricedSeatWrappersAcrossCalls() {
		Showtime showtime = withSeats();
		Instant now = Instant.parse("2026-10-01T13:00:00Z");

		List<SeatMapEntry> first = service.seatMap(showtime.id(), now);
		List<SeatMapEntry> second = service.seatMap(showtime.id(), now);

		assertThat(first).hasSameSizeAs(second);
		for (int i = 0; i < first.size(); i++) {
			assertThat(second.get(i).seat()).isSameAs(first.get(i).seat());
		}
	}

	@Test
	void listEpochIncrementsOnWritesAndSeatMapDataReusesCachedPricedSeats() {
		Showtime showtime = withSeats();
		Instant now = Instant.parse("2026-10-01T13:00:00Z");
		booking(showtime, BookingStatus.PENDING, now.plusSeconds(60), standard);
		booking(showtime, BookingStatus.CONFIRMED, now.minusSeconds(60), vip);

		SeatMapData first = service.seatMapData(showtime.id(), now);
		SeatMapData second = service.seatMapData(showtime.id(), now);

		assertThat(first.showtimeId()).isEqualTo(showtime.id());
		assertThat(second.pricedSeats()).isSameAs(first.pricedSeats());
		assertThat(first.statuses()).containsEntry(standard.id(), SeatStatus.HELD)
			.containsEntry(vip.id(), SeatStatus.SOLD);

		long initialEpoch = service.listEpoch();
		UUID movieId = movie(90);
		Auditorium auditorium = auditoriumRows.save(new Auditorium(UUID.randomUUID(), UUID.randomUUID(), "Hall", 1, 1,
			List.of(new Seat(UUID.randomUUID(), "A", 1, SeatType.STANDARD))));
		Showtime created = service.create(movieId, auditorium.id(), STARTS_AT.plusSeconds(20_000), 100_000);
		assertThat(service.listEpoch()).isEqualTo(initialEpoch + 1);

		service.cancel(created.id(), CancellationReason.EMERGENCY, null, STARTS_AT);
		assertThat(service.listEpoch()).isEqualTo(initialEpoch + 2);
	}

	@Test
	void createRejectsBoundaryInstantOverflowAsInvalidShowtime() {
		UUID movieId = movie(90);
		Auditorium auditorium = auditoriumRows.save(new Auditorium(UUID.randomUUID(), UUID.randomUUID(), "Hall", 1, 1,
			List.of(new Seat(UUID.randomUUID(), "A", 1, SeatType.STANDARD))));

		assertThatThrownBy(() -> service.create(movieId, auditorium.id(), Instant.MAX, 100_000))
			.isInstanceOf(InvalidShowtimeException.class);
	}

	@Test
	void concurrentGetCannotPoisonScheduledCacheAcrossDeleteOrCancel() throws Exception {
		AtomicBoolean pauseNextFindById = new AtomicBoolean(false);
		CountDownLatch readerReadDb = new CountDownLatch(1);
		CountDownLatch releaseReader = new CountDownLatch(1);
		InMemoryShowtimes racingRepo = new InMemoryShowtimes(auditoriumRows, auditLogs) {
			@Override
			public Optional<Showtime> findById(UUID id) {
				Optional<Showtime> result = super.findById(id);
				if (pauseNextFindById.compareAndSet(true, false)) {
					readerReadDb.countDown();
					try {
						if (!releaseReader.await(5, TimeUnit.SECONDS)) {
							throw new AssertionError("Timed out waiting for writer");
						}
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(ex);
					}
				}
				return result;
			}
		};
		InMemorySeatInventory racingInventory = new InMemorySeatInventory(racingRepo, auditLogs);
		ShowtimeService racingService = new ShowtimeService(movies, auditoriums, racingRepo, racingInventory);
		UUID movieId = movie(90);
		Showtime toDelete = racingService.create(movieId, auditoriumId, STARTS_AT, 100_000);

		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			// Race 1: slow get() reads SCHEDULED before delete() commits, then finishes after delete().
			pauseNextFindById.set(true);
			Future<Showtime> deleteReader = pool.submit(() -> racingService.get(toDelete.id()));
			assertThat(readerReadDb.await(5, TimeUnit.SECONDS)).isTrue();
			racingService.delete(toDelete.id(), STARTS_AT.minusSeconds(60));
			releaseReader.countDown();
			assertThat(deleteReader.get(5, TimeUnit.SECONDS).status()).isEqualTo(ShowtimeStatus.SCHEDULED);
			assertThatThrownBy(() -> racingService.get(toDelete.id()))
				.isInstanceOf(NotFoundException.class);
			assertThatThrownBy(() -> racingService.getScheduled(toDelete.id()))
				.isInstanceOf(NotFoundException.class);
		} finally {
			pool.shutdownNow();
		}

		// Race 2: slow get() reads SCHEDULED before cancel() commits, then finishes after cancel().
		CountDownLatch cancelReaderReadDb = new CountDownLatch(1);
		CountDownLatch releaseCancelReader = new CountDownLatch(1);
		AtomicBoolean pauseCancelRead = new AtomicBoolean(false);
		InMemoryShowtimes cancelRepo = new InMemoryShowtimes(auditoriumRows, auditLogs) {
			@Override
			public Optional<Showtime> findById(UUID id) {
				Optional<Showtime> result = super.findById(id);
				if (pauseCancelRead.compareAndSet(true, false)) {
					cancelReaderReadDb.countDown();
					try {
						if (!releaseCancelReader.await(5, TimeUnit.SECONDS)) {
							throw new AssertionError("Timed out waiting for cancel");
						}
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(ex);
					}
				}
				return result;
			}
		};
		InMemorySeatInventory cancelInventory = new InMemorySeatInventory(cancelRepo, auditLogs);
		ShowtimeService cancelService = new ShowtimeService(movies, auditoriums, cancelRepo, cancelInventory);
		Showtime createdToCancel = cancelService.create(movieId, auditoriumId, STARTS_AT.plusSeconds(28_800), 100_000);

		ExecutorService pool2 = Executors.newSingleThreadExecutor();
		try {
			pauseCancelRead.set(true);
			Future<Showtime> cancelReader = pool2.submit(() -> cancelService.get(createdToCancel.id()));
			assertThat(cancelReaderReadDb.await(5, TimeUnit.SECONDS)).isTrue();
			cancelService.cancel(createdToCancel.id(), CancellationReason.EMERGENCY, null, STARTS_AT.minusSeconds(60));
			releaseCancelReader.countDown();
			assertThat(cancelReader.get(5, TimeUnit.SECONDS).status()).isEqualTo(ShowtimeStatus.SCHEDULED);
			assertThat(cancelService.get(createdToCancel.id()).status()).isEqualTo(ShowtimeStatus.CANCELLED);
			assertThatThrownBy(() -> cancelService.getScheduled(createdToCancel.id()))
				.isInstanceOf(ConflictException.class);
		} finally {
			pool2.shutdownNow();
		}
	}

	private final Seat standard = new Seat(UUID.randomUUID(), "A", 1, SeatType.STANDARD);
	private final Seat vip = new Seat(UUID.randomUUID(), "B", 1, SeatType.VIP);
	private final Seat couple = new Seat(UUID.randomUUID(), "C", 1, SeatType.COUPLE);
	private final Seat lapsed = new Seat(UUID.randomUUID(), "D", 1, SeatType.STANDARD);

	private Showtime withSeats() {
		Auditorium auditorium = auditoriumRows.save(new Auditorium(UUID.randomUUID(), UUID.randomUUID(), "Seated", 4, 1,
			List.of(standard, vip, couple, lapsed)));
		return repository.save(new Showtime(UUID.randomUUID(), UUID.randomUUID(), auditorium.id(), STARTS_AT,
			Instant.parse("2026-10-01T16:15:00Z"), 100_000L));
	}

	private void booking(Showtime showtime, BookingStatus status, Instant expiresAt, Seat seat) {
		Booking booking = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtime.id(), status,
			expiresAt.minusSeconds(600), expiresAt, List.of(new BookedSeat(seat.id(), 100_000)));
		bookings.store(booking);
	}

	private UUID movie(int durationMinutes) {
		return movieRows.save(new Movie(UUID.randomUUID(), "Film", "Synopsis", durationMinutes, "Drama", AgeRating.P,
			LocalDate.parse("2026-09-01"), "poster")).id();
	}

	private Showtime scheduled() {
		return repository.save(new Showtime(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), STARTS_AT,
			Instant.parse("2026-10-01T16:15:00Z"), 100_000L));
	}

	private Booking booking(Showtime showtime, BookingStatus status, Instant expiresAt) {
		Booking booking = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtime.id(), status,
			expiresAt.minusSeconds(600), expiresAt, List.of(new BookedSeat(UUID.randomUUID(), 100_000)));
		bookings.store(booking);
		return booking;
	}
}
