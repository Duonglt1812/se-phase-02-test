package vn.edu.uet.cinema.business.showtime.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import vn.edu.uet.cinema.business.auditorium.InMemoryAuditoriums;
import vn.edu.uet.cinema.business.showtime.InMemoryShowtimes;
import vn.edu.uet.cinema.business.showtime.Showtime;
import vn.edu.uet.cinema.business.showtime.ShowtimeStatus;

class SingleWriterSeatInventoryTest {

	private final Instant now = Instant.now();

	@Test
	void coldLoadedHoldsExpireAtTheirOwnDeadline() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new InMemoryAuditoriums()));
		SingleWriterSeatInventory writer = new SingleWriterSeatInventory(fake);
		UUID showtimeId = UUID.randomUUID();
		UUID shortSeat = UUID.randomUUID();
		UUID longSeat = UUID.randomUUID();
		UUID soldSeat = UUID.randomUUID();
		Instant shortExpiry = now.plusSeconds(5);
		Instant longExpiry = now.plusSeconds(30);
		fake.store(pending(showtimeId, UUID.randomUUID(), shortSeat, shortExpiry));
		fake.store(pending(showtimeId, UUID.randomUUID(), longSeat, longExpiry));
		fake.store(pending(showtimeId, UUID.randomUUID(), soldSeat, shortExpiry).confirmed());

		Booking next = pending(showtimeId, UUID.randomUUID(), shortSeat, now.plusSeconds(600));
		assertThat(writer.hold(next, now)).isEqualTo(new HoldOutcome.SeatsTaken(List.of(shortSeat)));
		assertThat(writer.statuses(showtimeId, shortExpiry.minusNanos(1)))
			.containsEntry(shortSeat, SeatStatus.HELD);
		assertThat(writer.statuses(showtimeId, shortExpiry))
			.doesNotContainKey(shortSeat).containsEntry(longSeat, SeatStatus.HELD)
			.containsEntry(soldSeat, SeatStatus.SOLD);
		assertThat(writer.hold(next, shortExpiry)).isEqualTo(new HoldOutcome.Held(next));
		assertThat(writer.statuses(showtimeId, longExpiry))
			.doesNotContainKey(longSeat).containsEntry(soldSeat, SeatStatus.SOLD);
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void showtimeMutationWaitsForCommittedHoldToPublishItsIndex(boolean delete) throws Exception {
		InMemoryShowtimes showtimes = new InMemoryShowtimes(new InMemoryAuditoriums());
		UUID showtimeId = UUID.randomUUID();
		showtimes.save(new Showtime(showtimeId, UUID.randomUUID(), UUID.randomUUID(), now,
			now.plusSeconds(3600), 100_000, ShowtimeStatus.SCHEDULED, null));
		CountDownLatch committed = new CountDownLatch(1);
		CountDownLatch publish = new CountDownLatch(1);
		CountDownLatch mutationStarted = new CountDownLatch(1);
		CountDownLatch mutationEntered = new CountDownLatch(1);
		UUID customer = UUID.randomUUID();
		Booking first = pending(showtimeId, customer, UUID.randomUUID(), now.plusSeconds(5));
		InMemorySeatInventory fake = new InMemorySeatInventory(showtimes) {
			@Override
			public HoldOutcome hold(Booking booking, Instant at) {
				HoldOutcome result = super.hold(booking, at);
				if (booking.id().equals(first.id())) {
					committed.countDown();
					await(publish);
				}
				return result;
			}

			@Override
			public CancelOutcome cancel(UUID actorId, UUID id, Cancellation cancellation, Instant at) {
				mutationEntered.countDown();
				return super.cancel(actorId, id, cancellation, at);
			}

			@Override
			public DeleteOutcome delete(UUID actorId, UUID id, Instant at) {
				mutationEntered.countDown();
				return super.delete(actorId, id, at);
			}
		};
		SingleWriterSeatInventory writer = new SingleWriterSeatInventory(fake);
		Instant mutationTime = delete ? first.expiresAt() : now;
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<HoldOutcome> hold = pool.submit(() -> writer.hold(first, now));
			await(committed);
			Future<?> mutation = pool.submit(() -> {
				mutationStarted.countDown();
				UUID actor = UUID.randomUUID();
				return delete ? writer.delete(actor, showtimeId, mutationTime)
					: writer.cancel(actor, showtimeId, new Cancellation(CancellationReason.POWER_OUTAGE, "storm"), mutationTime);
			});
			await(mutationStarted);
			assertThat(mutationEntered.await(200, TimeUnit.MILLISECONDS)).isFalse();
			publish.countDown();
			assertThat(hold.get(5, TimeUnit.SECONDS)).isEqualTo(new HoldOutcome.Held(first));
			assertThat(mutation.get(5, TimeUnit.SECONDS))
				.isEqualTo(delete ? new DeleteOutcome.Deleted() : new CancelOutcome.Cancelled());
			assertThat(fake.rows()).doesNotContainKey(first.id());
			Booking next = pending(UUID.randomUUID(), customer, UUID.randomUUID(), now.plusSeconds(600));
			assertThat(writer.hold(next, mutationTime)).isEqualTo(new HoldOutcome.Held(next));
		} finally {
			publish.countDown();
			pool.shutdownNow();
		}
	}

	private Booking pending(UUID showtimeId, UUID customerId, UUID seatId, Instant expiry) {
		return new Booking(UUID.randomUUID(), customerId, showtimeId, BookingStatus.PENDING, now, expiry,
			List.of(new BookedSeat(seatId, 100_000)));
	}

	private static void await(CountDownLatch latch) {
		try {
			assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AssertionError(e);
		}
	}

	@Test
	void evictionKeepsTheLaneSharedWithAlreadyQueuedHolds() throws Exception {
		UUID showtimeId = UUID.randomUUID();
		Booking first = pending(showtimeId, UUID.randomUUID(), UUID.randomUUID(), now.plusSeconds(600));
		Booking second = pending(showtimeId, UUID.randomUUID(), UUID.randomUUID(), now.plusSeconds(600));
		Booking third = pending(showtimeId, UUID.randomUUID(), UUID.randomUUID(), now.plusSeconds(600));
		CountDownLatch firstEntered = new CountDownLatch(1);
		CountDownLatch releaseFirst = new CountDownLatch(1);
		CountDownLatch secondStarted = new CountDownLatch(1);
		CountDownLatch secondEntered = new CountDownLatch(1);
		CountDownLatch releaseSecond = new CountDownLatch(1);
		AtomicReference<Thread> secondThread = new AtomicReference<>();
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new InMemoryAuditoriums())) {
			@Override
			public HoldOutcome hold(Booking booking, Instant at) {
				if (booking.id().equals(first.id())) {
					firstEntered.countDown();
					await(releaseFirst);
					return new HoldOutcome.ShowtimeGone();
				}
				if (booking.id().equals(second.id())) {
					secondEntered.countDown();
					await(releaseSecond);
				}
				return super.hold(booking, at);
			}
		};
		SingleWriterSeatInventory writer = new SingleWriterSeatInventory(fake, 2);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<HoldOutcome> firstResult = pool.submit(() -> writer.hold(first, now));
			await(firstEntered);
			Future<HoldOutcome> secondResult = pool.submit(() -> {
				secondThread.set(Thread.currentThread());
				secondStarted.countDown();
				return writer.hold(second, now);
			});
			await(secondStarted);
			// Wait until the second caller is parked in the timed lane acquisition.
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
			while (secondThread.get().getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
				Thread.sleep(1);
			}
			assertThat(secondThread.get().getState()).isEqualTo(Thread.State.TIMED_WAITING);
			releaseFirst.countDown();
			assertThat(firstResult.get(5, TimeUnit.SECONDS)).isEqualTo(new HoldOutcome.ShowtimeGone());
			await(secondEntered);
			assertThat(writer.hold(third, now)).isEqualTo(new HoldOutcome.Busy());
			releaseSecond.countDown();
			assertThat(secondResult.get(5, TimeUnit.SECONDS)).isEqualTo(new HoldOutcome.Held(second));
			assertThat(writer.hold(third, now)).isEqualTo(new HoldOutcome.Held(third));
		} finally {
			releaseFirst.countDown();
			releaseSecond.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void fastPathRejectsTakenSeatsLockFree() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new vn.edu.uet.cinema.business.auditorium.InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seatId = UUID.randomUUID();
		UUID customer1 = UUID.randomUUID();
		UUID customer2 = UUID.randomUUID();

		Booking b1 = new Booking(UUID.randomUUID(), customer1, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));

		HoldOutcome outcome1 = singleWriter.hold(b1, now);
		assertThat(outcome1).isInstanceOf(HoldOutcome.Held.class);

		Booking b2 = new Booking(UUID.randomUUID(), customer2, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));

		HoldOutcome outcome2 = singleWriter.hold(b2, now);
		assertThat(outcome2).isInstanceOf(HoldOutcome.SeatsTaken.class);
		assertThat(((HoldOutcome.SeatsTaken) outcome2).seatIds()).containsExactly(seatId);
	}

	@Test
	void timeoutOnContendedLaneReturnsBusyOutcome() throws Exception {
		CountDownLatch delegateEntered = new CountDownLatch(1);
		CountDownLatch releaseDelegate = new CountDownLatch(1);

		UUID showtimeId = UUID.randomUUID();
		UUID seatA = UUID.randomUUID();
		UUID seatB = UUID.randomUUID();

		SeatInventory blockingDelegate = new SeatInventory() {
			@Override
			public HoldOutcome hold(Booking pending, Instant now) {
				delegateEntered.countDown();
				try {
					releaseDelegate.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return new HoldOutcome.Held(pending);
			}

			@Override
			public PayOutcome pay(UUID customerId, UUID bookingId, Instant now) {
				return new PayOutcome.Paid(null);
			}

			@Override
			public PayOutcome pay(Booking booking, Instant now) {
				return new PayOutcome.Paid(booking.confirmed());
			}

			@Override
			public AbandonOutcome abandon(UUID customerId, UUID bookingId) {
				return new AbandonOutcome.Abandoned();
			}

			@Override
			public AbandonOutcome abandon(Booking booking) {
				return new AbandonOutcome.Abandoned();
			}

			@Override
			public Map<UUID, SeatStatus> statuses(UUID showtimeId, Instant now) {
				return Map.of();
			}

			@Override
			public Map<UUID, SeatOccupancy> occupancies(UUID showtimeId, Instant now) {
				return Map.of();
			}

			@Override
			public CancelOutcome cancel(UUID showtimeId, Cancellation cancellation, Instant now) {
				return new CancelOutcome.Cancelled();
			}

			@Override
			public DeleteOutcome delete(UUID showtimeId, Instant now) {
				return new DeleteOutcome.Deleted();
			}
		};

		// 1 second lock timeout
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(blockingDelegate, 1);

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<HoldOutcome> firstHold = pool.submit(() -> {
				Booking b1 = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING, now,
					now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatA, 100_000)));
				return singleWriter.hold(b1, now);
			});

			assertThat(delegateEntered.await(5, TimeUnit.SECONDS)).isTrue();

			Future<HoldOutcome> secondHold = pool.submit(() -> {
				Booking b2 = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING, now,
					now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatB, 100_000)));
				return singleWriter.hold(b2, now);
			});

			HoldOutcome busyOutcome = secondHold.get(3, TimeUnit.SECONDS);
			assertThat(busyOutcome).isInstanceOf(HoldOutcome.Busy.class);

			releaseDelegate.countDown();
			HoldOutcome firstOutcome = firstHold.get(3, TimeUnit.SECONDS);
			assertThat(firstOutcome).isInstanceOf(HoldOutcome.Held.class);
		} finally {
			releaseDelegate.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void postAbandonImmediateHoldByAnotherCustomerSucceedsWithoutFalse409() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new vn.edu.uet.cinema.business.auditorium.InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seatId = UUID.randomUUID();
		UUID customer1 = UUID.randomUUID();
		UUID customer2 = UUID.randomUUID();

		Booking b1 = new Booking(UUID.randomUUID(), customer1, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));

		assertThat(singleWriter.hold(b1, now)).isInstanceOf(HoldOutcome.Held.class);
		assertThat(singleWriter.abandon(b1)).isEqualTo(new AbandonOutcome.Abandoned());

		Booking b2 = new Booking(UUID.randomUUID(), customer2, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));

		// Must succeed immediately with no false 409
		assertThat(singleWriter.hold(b2, now)).isInstanceOf(HoldOutcome.Held.class);
	}

	@Test
	void payMarksSeatSoldInStatuses() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new vn.edu.uet.cinema.business.auditorium.InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seatId = UUID.randomUUID();
		UUID customer = UUID.randomUUID();

		Booking b = new Booking(UUID.randomUUID(), customer, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));

		singleWriter.hold(b, now);
		assertThat(singleWriter.statuses(showtimeId, now)).containsEntry(seatId, SeatStatus.HELD);

		singleWriter.pay(b, now);
		assertThat(singleWriter.statuses(showtimeId, now)).containsEntry(seatId, SeatStatus.SOLD);
	}

	@Test
	void cancellationEvictsShowtimeModel() {
		InMemoryAuditoriums auditoriums = new InMemoryAuditoriums();
		InMemoryShowtimes showtimes = new InMemoryShowtimes(auditoriums);
		InMemorySeatInventory fake = new InMemorySeatInventory(showtimes);
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seatId = UUID.randomUUID();
		showtimes.save(new vn.edu.uet.cinema.business.showtime.Showtime(showtimeId, UUID.randomUUID(), UUID.randomUUID(),
			now, now.plus(2, ChronoUnit.HOURS), 100_000, vn.edu.uet.cinema.business.showtime.ShowtimeStatus.SCHEDULED, null));

		Booking b1 = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));
		singleWriter.hold(b1, now);

		CancelOutcome outcome = singleWriter.cancel(showtimeId, new Cancellation(CancellationReason.POWER_OUTAGE, "storm"), now);
		assertThat(outcome).isInstanceOf(CancelOutcome.Cancelled.class);

		// Model is evicted and bookings purged
		assertThat(singleWriter.statuses(showtimeId, now)).isEmpty();
	}

	@Test
	void deleteEvictsShowtimeModel() {
		InMemoryAuditoriums auditoriums = new InMemoryAuditoriums();
		InMemoryShowtimes showtimes = new InMemoryShowtimes(auditoriums);
		InMemorySeatInventory fake = new InMemorySeatInventory(showtimes);
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seatId = UUID.randomUUID();
		showtimes.save(new vn.edu.uet.cinema.business.showtime.Showtime(showtimeId, UUID.randomUUID(), UUID.randomUUID(),
			now, now.plus(2, ChronoUnit.HOURS), 100_000, vn.edu.uet.cinema.business.showtime.ShowtimeStatus.SCHEDULED, null));

		Instant expiredAt = now.minus(5, ChronoUnit.MINUTES);
		Booking b1 = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING,
			now.minus(15, ChronoUnit.MINUTES), expiredAt, List.of(new BookedSeat(seatId, 100_000)));
		fake.store(b1);

		DeleteOutcome outcome = singleWriter.delete(showtimeId, now);
		assertThat(outcome).isInstanceOf(DeleteOutcome.Deleted.class);

		// Model is evicted
		assertThat(singleWriter.statuses(showtimeId, now)).isEmpty();
	}

	@Test
	void abandonByCustomerAndBookingIdReleasesWarmHoldImmediately() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seatId = UUID.randomUUID();
		UUID customer1 = UUID.randomUUID();
		UUID customer2 = UUID.randomUUID();

		Booking b1 = new Booking(UUID.randomUUID(), customer1, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));
		assertThat(singleWriter.hold(b1, now)).isInstanceOf(HoldOutcome.Held.class);

		// Production controllers call abandon(customerId, bookingId), not abandon(Booking)
		assertThat(singleWriter.abandon(customer1, b1.id())).isEqualTo(new AbandonOutcome.Abandoned());

		Booking b2 = new Booking(UUID.randomUUID(), customer2, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seatId, 100_000)));
		assertThat(singleWriter.hold(b2, now)).isInstanceOf(HoldOutcome.Held.class);

		// customer1 is also unblocked to book another seat cleanly
		Booking b3 = new Booking(UUID.randomUUID(), customer1, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(UUID.randomUUID(), 100_000)));
		assertThat(singleWriter.hold(b3, now)).isInstanceOf(HoldOutcome.Held.class);
	}

	@Test
	void abandonByCustomerAndBookingIdEvictsColdLoadedHoldModel() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID coldSeat = UUID.randomUUID();
		UUID otherSeat = UUID.randomUUID();
		UUID customer1 = UUID.randomUUID();

		// Pre-existing cold hold directly in underlying delegate (simulating restart or multi-instance seed)
		Booking coldHold = new Booking(UUID.randomUUID(), customer1, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(coldSeat, 100_000)));
		fake.store(coldHold);

		// Trigger loadModel for showtimeId so coldSeat is loaded with bookingId == null
		Booking warmup = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(otherSeat, 100_000)));
		assertThat(singleWriter.hold(warmup, now)).isInstanceOf(HoldOutcome.Held.class);

		assertThat(singleWriter.abandon(customer1, coldHold.id())).isEqualTo(new AbandonOutcome.Abandoned());

		Booking nextHold = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(coldSeat, 100_000)));
		assertThat(singleWriter.hold(nextHold, now)).isInstanceOf(HoldOutcome.Held.class);
	}

	@Test
	void driftSeatsTakenEvictsModelInsteadOfMarkingSeatPermanentlySold() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID warmSeat = UUID.randomUUID();
		UUID driftedSeat = UUID.randomUUID();

		// Warm showtime model before driftedSeat is inserted out-of-band into fake
		Booking initial = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(warmSeat, 100_000)));
		assertThat(singleWriter.hold(initial, now)).isInstanceOf(HoldOutcome.Held.class);

		// Simulate an out-of-band hold with only 30 seconds of its lifetime left.
		Booking outOfBandHold = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING,
			now.minusSeconds(570), now.plusSeconds(30), List.of(new BookedSeat(driftedSeat, 100_000)));
		fake.store(outOfBandHold);

		// Hold hits delegate drift -> SeatsTaken, must NOT permanently mark driftedSeat as SOLD
		Booking attempt1 = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(driftedSeat, 100_000)));
		assertThat(singleWriter.hold(attempt1, now)).isInstanceOf(HoldOutcome.SeatsTaken.class);
		// Force a reload while the out-of-band hold is still live.
		assertThat(singleWriter.hold(attempt1, now.plusSeconds(10))).isInstanceOf(HoldOutcome.SeatsTaken.class);

		// After the out-of-band hold expires, holding driftedSeat must succeed
		Instant afterLapse = outOfBandHold.expiresAt();
		Booking attempt2 = new Booking(UUID.randomUUID(), UUID.randomUUID(), showtimeId, BookingStatus.PENDING,
			afterLapse, afterLapse.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(driftedSeat, 100_000)));
		assertThat(singleWriter.hold(attempt2, afterLapse)).isInstanceOf(HoldOutcome.Held.class);
	}

	@Test
	void customerHasPendingTakesPrecedenceOverSeatsTakenInFastPath() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seat1 = UUID.randomUUID();
		UUID seat2 = UUID.randomUUID();
		UUID customerA = UUID.randomUUID();
		UUID customerB = UUID.randomUUID();

		Booking holdB = new Booking(UUID.randomUUID(), customerB, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seat1, 100_000)));
		assertThat(singleWriter.hold(holdB, now)).isInstanceOf(HoldOutcome.Held.class);

		Booking holdA1 = new Booking(UUID.randomUUID(), customerA, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seat2, 100_000)));
		assertThat(singleWriter.hold(holdA1, now)).isInstanceOf(HoldOutcome.Held.class);

		// Customer A requests seat1 (held by B) while Customer A already has holdA1 -> CustomerHasPending (B4)
		Booking holdA2 = new Booking(UUID.randomUUID(), customerA, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seat1, 100_000)));
		HoldOutcome outcome = singleWriter.hold(holdA2, now);
		assertThat(outcome).isInstanceOf(HoldOutcome.CustomerHasPending.class);
		assertThat(((HoldOutcome.CustomerHasPending) outcome).bookingId()).isEqualTo(holdA1.id());

		// After paying holdA1, Customer A no longer has a pending hold, so requesting seat1 now reports SeatsTaken
		assertThat(singleWriter.pay(customerA, holdA1.id(), now)).isInstanceOf(PayOutcome.Paid.class);
		Booking holdA3 = new Booking(UUID.randomUUID(), customerA, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seat1, 100_000)));
		HoldOutcome afterPay = singleWriter.hold(holdA3, now);
		assertThat(afterPay).isInstanceOf(HoldOutcome.SeatsTaken.class);
		assertThat(((HoldOutcome.SeatsTaken) afterPay).seatIds()).containsExactly(seat1);
	}

	@Test
	void idempotentPayWithKeyUpdatesModelAndKeyConflictLeavesSecondHoldIntact() {
		InMemorySeatInventory fake = new InMemorySeatInventory(new InMemoryShowtimes(new InMemoryAuditoriums()));
		SingleWriterSeatInventory singleWriter = new SingleWriterSeatInventory(fake);

		UUID showtimeId = UUID.randomUUID();
		UUID seat1 = UUID.randomUUID();
		UUID seat2 = UUID.randomUUID();
		UUID customerId = UUID.randomUUID();

		Booking first = new Booking(UUID.randomUUID(), customerId, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seat1, 100_000)));
		assertThat(singleWriter.hold(first, now)).isInstanceOf(HoldOutcome.Held.class);
		assertThat(singleWriter.pay(customerId, first.id(), now, "sw-key-1")).isInstanceOf(PayOutcome.Paid.class);
		assertThat(singleWriter.pay(customerId, first.id(), now, "sw-key-1")).isInstanceOf(PayOutcome.AlreadyPaid.class);
		assertThat(singleWriter.statuses(showtimeId, now)).containsEntry(seat1, SeatStatus.SOLD);

		Booking second = new Booking(UUID.randomUUID(), customerId, showtimeId, BookingStatus.PENDING, now,
			now.plus(10, ChronoUnit.MINUTES), List.of(new BookedSeat(seat2, 100_000)));
		assertThat(singleWriter.hold(second, now)).isInstanceOf(HoldOutcome.Held.class);
		assertThat(singleWriter.pay(customerId, second.id(), now, "sw-key-1"))
			.isEqualTo(new PayOutcome.IdempotencyKeyConflict());
		assertThat(singleWriter.statuses(showtimeId, now)).containsEntry(seat2, SeatStatus.HELD);
	}
}
