package vn.edu.uet.cinema.persistence.booking;

import static vn.edu.uet.cinema.persistence.ConstraintViolations.hasConstraint;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.SqlTypeValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;
import vn.edu.uet.cinema.business.showtime.inventory.BookedSeat;
import vn.edu.uet.cinema.business.showtime.inventory.Booking;
import vn.edu.uet.cinema.business.showtime.inventory.HoldOutcome;
import vn.edu.uet.cinema.config.BookingMetrics;

/**
 * Baseline strategy (ADR 0004): Pure database constraint enforcement via
 * {@code uq_booked_seat_showtime_seat UNIQUE(showtime_id, seat_id)}.
 * Executes via {@link JdbcClient} when available to insert booking and seats in one CTE round trip
 * without Hibernate session tracking or {@code HHH100503} batch warnings on rollback.
 */
class UniqueClaim implements Claim {

	private static final String LOCK_SHOWTIME_SQL = "select status from showtime where id = ? for share";

	private static final String FAST_HOLD_CTE_SQL = """
		with st as (
			select status from showtime where id = ? for share
		),
		ins_booking as (
			insert into booking (id, customer_id, showtime_id, status, created_at, expires_at)
			select ?, ?, ?, ?, ?, ?
			from st
			where st.status <> 'CANCELLED'
			returning id
		),
		ins_seats as (
			insert into booked_seat (booking_id, showtime_id, seat_id, price)
			select b.id, ?, s.seat_id, s.price
			from ins_booking b
			cross join unnest(cast(? as uuid[]), cast(? as bigint[])) as s(seat_id, price)
		)
		select status from st
		""";

	private static final String DELETE_LAPSED_HOLDS_SQL = """
		with doomed as (
			select id from booking
			where customer_id = ? and status = 'PENDING' and expires_at <= ?
			union
			select b.id from booked_seat s
			join booking b on b.id = s.booking_id
			where s.showtime_id = ? and s.seat_id = any (?)
			  and b.status = 'PENDING' and b.expires_at <= ?
		)
		delete from booking where id in (select id from doomed)
		""";

	private static final String INSERT_BOOKING_AND_SEATS_SQL = """
		with ins_booking as (
			insert into booking (id, customer_id, showtime_id, status, created_at, expires_at)
			values (?, ?, ?, ?, ?, ?)
			returning id
		)
		insert into booked_seat (booking_id, showtime_id, seat_id, price)
		select b.id, ?, s.seat_id, s.price
		from ins_booking b
		cross join unnest(cast(? as uuid[]), cast(? as bigint[])) as s(seat_id, price)
		""";

	private static final String FIND_PENDING_CONFLICT_SQL = """
		select b.id, (b.expires_at > ?) as live
		from booking b
		where b.customer_id = ? and b.status = 'PENDING'
		limit 1
		""";

	private static final String FIND_SEATS_CONFLICT_SQL = """
		select s.seat_id,
		       (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > ?)) as live
		from booked_seat s
		join booking b on b.id = s.booking_id
		where s.showtime_id = ? and s.seat_id = any (?)
		""";

	private static final String PRE_CHECK_SQL = """
		select 'SHOWTIME' as kind, cast(null as uuid) as ref_id, status as info
		from showtime
		where id = ?
		union all
		select 'PENDING' as kind, id as ref_id, cast(null as varchar) as info
		from booking
		where customer_id = ? and status = 'PENDING' and expires_at > ?
		union all
		select 'SEAT' as kind, s.seat_id as ref_id, cast(null as varchar) as info
		from booked_seat s
		join booking b on b.id = s.booking_id
		where s.showtime_id = ? and s.seat_id = any (?)
		  and (b.status in ('CONFIRMED', 'REFUNDED') or (b.status = 'PENDING' and b.expires_at > ?))
		""";

	static final long DEFAULT_CONTENTION_WINDOW_NANOS = 3_000_000_000L;
	private static final int MAX_HOT_SHOWTIMES = 4096;

	private final BookingEntityRepository jpa;
	private final TransactionOperations transaction;
	private final BookingMetrics metrics;
	private final String strategy;
	private final JdbcClient jdbc;
	private final LongSupplier nanoTimeSource;
	private final long contentionWindowNanos;
	private final ConcurrentHashMap<UUID, Long> hotShowtimes = new ConcurrentHashMap<>();

	UniqueClaim(BookingEntityRepository jpa, TransactionOperations transaction) {
		this(jpa, transaction, BookingMetrics.noop(), "unique", null);
	}

	UniqueClaim(BookingEntityRepository jpa, TransactionOperations transaction, BookingMetrics metrics, String strategy) {
		this(jpa, transaction, metrics, strategy, null);
	}

	UniqueClaim(BookingEntityRepository jpa, TransactionOperations transaction, BookingMetrics metrics, String strategy,
		JdbcClient jdbc) {
		this(jpa, transaction, metrics, strategy, jdbc, System::nanoTime, DEFAULT_CONTENTION_WINDOW_NANOS);
	}

	UniqueClaim(BookingEntityRepository jpa, TransactionOperations transaction, BookingMetrics metrics, String strategy,
		JdbcClient jdbc, LongSupplier nanoTimeSource, long contentionWindowNanos) {
		this.jpa = jpa;
		this.transaction = transaction;
		this.metrics = metrics != null ? metrics : BookingMetrics.noop();
		this.strategy = strategy;
		this.jdbc = jdbc;
		this.nanoTimeSource = Objects.requireNonNull(nanoTimeSource, "nanoTimeSource must not be null");
		this.contentionWindowNanos = contentionWindowNanos;
	}

	@Override
	public HoldOutcome hold(Booking booking, Instant now) {
		List<BookedSeat> inputSeats = booking.seats();
		int seatCount = inputSeats.size();
		List<UUID> requestedSeatIds = new ArrayList<>(seatCount);
		List<BookedSeat> sortedSeats = new ArrayList<>(inputSeats);
		if (seatCount > 1) {
			sortedSeats.sort(Comparator.comparing(BookedSeat::seatId));
		}
		if (jdbc == null) {
			for (int i = 0; i < seatCount; i++) {
				requestedSeatIds.add(inputSeats.get(i).seatId());
			}
			return holdWithJpa(booking, now, requestedSeatIds);
		}
		UUID[] seatIdArray = new UUID[seatCount];
		Long[] priceArray = new Long[seatCount];
		for (int i = 0; i < seatCount; i++) {
			requestedSeatIds.add(inputSeats.get(i).seatId());
			BookedSeat sorted = sortedSeats.get(i);
			seatIdArray[i] = sorted.seatId();
			priceArray[i] = sorted.price();
		}
		Instant createdAt = booking.createdAt().truncatedTo(ChronoUnit.MICROS);
		Instant expiresAt = booking.expiresAt().truncatedTo(ChronoUnit.MICROS);
		OffsetDateTime nowOffset = OffsetDateTime.ofInstant(now.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
		OffsetDateTime createdOffset = OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC);
		OffsetDateTime expiresOffset = OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC);

		if (isHotShowtime(booking.showtimeId())) {
			HoldOutcome preChecked = preCheckJdbc(booking, requestedSeatIds, seatIdArray, nowOffset);
			if (preChecked != null) {
				return preChecked;
			}
		}

		return holdWithJdbcFastPath(booking, sortedSeats, requestedSeatIds, seatIdArray, priceArray,
			createdAt, expiresAt, nowOffset, createdOffset, expiresOffset);
	}

	private HoldOutcome holdWithJdbcFastPath(Booking booking, List<BookedSeat> sortedSeats, List<UUID> requestedSeatIds,
		UUID[] seatIdArray, Long[] priceArray, Instant createdAt, Instant expiresAt, OffsetDateTime nowOffset,
		OffsetDateTime createdOffset, OffsetDateTime expiresOffset) {
		long[] bodyEnd = {-1L};
		boolean[] rollbackOnly = {false};
		try {
			HoldOutcome outcome = transaction.execute(status -> {
				String showtimeStatus = metrics.timeLockQuery("showtime_share", "hold", "persist_booking", strategy,
					() -> jdbc.sql(FAST_HOLD_CTE_SQL)
						.param(1, booking.showtimeId())
						.param(2, booking.id())
						.param(3, booking.customerId())
						.param(4, booking.showtimeId())
						.param(5, booking.status().name())
						.param(6, createdOffset)
						.param(7, expiresOffset)
						.param(8, booking.showtimeId())
						.param(9, sqlArray("uuid", seatIdArray))
						.param(10, sqlArray("bigint", priceArray))
						.query(String.class)
						.optional()
						.orElse(null));
				if (showtimeStatus == null) {
					status.setRollbackOnly();
					rollbackOnly[0] = true;
					return new HoldOutcome.ShowtimeGone();
				}
				if ("CANCELLED".equals(showtimeStatus)) {
					status.setRollbackOnly();
					rollbackOnly[0] = true;
					return new HoldOutcome.ShowtimeCancelled();
				}
				bodyEnd[0] = System.nanoTime();
				return new HoldOutcome.Held(new Booking(booking.id(), booking.customerId(), booking.showtimeId(),
					booking.status(), createdAt, expiresAt, sortedSeats));
			});
			if (bodyEnd[0] > 0 && !rollbackOnly[0]) {
				hotShowtimes.remove(booking.showtimeId());
				metrics.recordCommit("hold", strategy, System.nanoTime() - bodyEnd[0]);
			}
			return outcome;
		} catch (DataIntegrityViolationException e) {
			return resolveJdbcConflict(e, booking, sortedSeats, requestedSeatIds, seatIdArray, priceArray,
				createdAt, expiresAt, nowOffset, createdOffset, expiresOffset, true);
		}
	}

	private HoldOutcome holdWithJdbcFallbackCleanup(Booking booking, List<BookedSeat> sortedSeats,
		List<UUID> requestedSeatIds, UUID[] seatIdArray, Long[] priceArray, Instant createdAt, Instant expiresAt,
		OffsetDateTime nowOffset, OffsetDateTime createdOffset, OffsetDateTime expiresOffset) {
		long[] bodyEnd = {-1L};
		boolean[] rollbackOnly = {false};
		try {
			HoldOutcome outcome = transaction.execute(status -> {
				String showtimeStatus = metrics.timeLockQuery("showtime_share", "hold", "lock_showtime", strategy,
					() -> jdbc.sql(LOCK_SHOWTIME_SQL)
						.param(booking.showtimeId())
						.query(String.class)
						.optional()
						.orElse(null));
				if (showtimeStatus == null) {
					status.setRollbackOnly();
					rollbackOnly[0] = true;
					return new HoldOutcome.ShowtimeGone();
				}
				if ("CANCELLED".equals(showtimeStatus)) {
					status.setRollbackOnly();
					rollbackOnly[0] = true;
					return new HoldOutcome.ShowtimeCancelled();
				}
				metrics.timeDbQuery("hold", "delete_lapsed_holds", strategy, () ->
					jdbc.sql(DELETE_LAPSED_HOLDS_SQL)
						.param(1, booking.customerId())
						.param(2, nowOffset)
						.param(3, booking.showtimeId())
						.param(4, sqlArray("uuid", seatIdArray))
						.param(5, nowOffset)
						.update());
				Booking saved = metrics.timeDbQuery("hold", "persist_booking", strategy, () -> {
					jdbc.sql(INSERT_BOOKING_AND_SEATS_SQL)
						.param(1, booking.id())
						.param(2, booking.customerId())
						.param(3, booking.showtimeId())
						.param(4, booking.status().name())
						.param(5, createdOffset)
						.param(6, expiresOffset)
						.param(7, booking.showtimeId())
						.param(8, sqlArray("uuid", seatIdArray))
						.param(9, sqlArray("bigint", priceArray))
						.update();
					return new Booking(booking.id(), booking.customerId(), booking.showtimeId(), booking.status(),
						createdAt, expiresAt, sortedSeats);
				});
				bodyEnd[0] = System.nanoTime();
				return new HoldOutcome.Held(saved);
			});
			if (bodyEnd[0] > 0 && !rollbackOnly[0]) {
				hotShowtimes.remove(booking.showtimeId());
				metrics.recordCommit("hold", strategy, System.nanoTime() - bodyEnd[0]);
			}
			return outcome;
		} catch (DataIntegrityViolationException e) {
			return resolveJdbcConflict(e, booking, sortedSeats, requestedSeatIds, seatIdArray, priceArray,
				createdAt, expiresAt, nowOffset, createdOffset, expiresOffset, false);
		}
	}

	private HoldOutcome resolveJdbcConflict(DataIntegrityViolationException e, Booking booking,
		List<BookedSeat> sortedSeats, List<UUID> requestedSeatIds, UUID[] seatIdArray, Long[] priceArray,
		Instant createdAt, Instant expiresAt, OffsetDateTime nowOffset, OffsetDateTime createdOffset,
		OffsetDateTime expiresOffset, boolean allowFallback) {
		if (hasConstraint(e, "uq_booking_customer_pending")) {
			PendingConflict conflict = metrics.timeDbQuery("hold", "conflict_lookup", strategy, () ->
				jdbc.sql(FIND_PENDING_CONFLICT_SQL)
					.param(1, nowOffset)
					.param(2, booking.customerId())
					.query((rs, rowNum) -> new PendingConflict(rs.getObject("id", UUID.class), rs.getBoolean("live")))
					.optional()
					.orElse(null));
			if (conflict == null) {
				// Customer concurrently abandoned their own hold before the lookup ran.
				return new HoldOutcome.Busy();
			}
			if (!conflict.live()) {
				if (allowFallback) {
					return holdWithJdbcFallbackCleanup(booking, sortedSeats, requestedSeatIds, seatIdArray, priceArray,
						createdAt, expiresAt, nowOffset, createdOffset, expiresOffset);
				}
				return new HoldOutcome.Busy();
			}
			markHotShowtime(booking.showtimeId());
			return new HoldOutcome.CustomerHasPending(conflict.bookingId());
		}
		if (hasConstraint(e, "uq_booked_seat_showtime_seat")) {
			SeatConflict conflict = metrics.timeDbQuery("hold", "conflict_lookup", strategy, () ->
				jdbc.sql(FIND_SEATS_CONFLICT_SQL)
					.param(1, nowOffset)
					.param(2, booking.showtimeId())
					.param(3, sqlArray("uuid", seatIdArray))
					.query(rs -> {
						Set<UUID> liveSeats = null;
						boolean hasLapsed = false;
						while (rs.next()) {
							UUID seatId = rs.getObject("seat_id", UUID.class);
							if (rs.getBoolean("live")) {
								if (liveSeats == null) {
									liveSeats = new HashSet<>();
								}
								liveSeats.add(seatId);
							} else {
								hasLapsed = true;
							}
						}
						return new SeatConflict(liveSeats != null ? liveSeats : Set.of(), hasLapsed);
					}));
			if (!conflict.liveSeats().isEmpty()) {
				markHotShowtime(booking.showtimeId());
				return new HoldOutcome.SeatsTaken(
					requestedSeatIds.stream().filter(conflict.liveSeats()::contains).toList());
			}
			if (conflict.hasLapsed()) {
				if (allowFallback) {
					return holdWithJdbcFallbackCleanup(booking, sortedSeats, requestedSeatIds, seatIdArray, priceArray,
						createdAt, expiresAt, nowOffset, createdOffset, expiresOffset);
				}
				return new HoldOutcome.Busy();
			}
			// Winner abandoned before conflict lookup ran; no lapsed hold exists, so skip fallback write tx.
			return new HoldOutcome.SeatsTaken(List.of());
		}
		if (hasConstraint(e, "fk_booking_showtime")) {
			return new HoldOutcome.ShowtimeGone();
		}
		throw e;
	}

	private HoldOutcome preCheckJdbc(Booking booking, List<UUID> requestedSeatIds, UUID[] seatIdArray,
		OffsetDateTime nowOffset) {
		PreCheckResult result = metrics.timeDbQuery("hold", "pre_check", strategy, () ->
			jdbc.sql(PRE_CHECK_SQL)
				.param(1, booking.showtimeId())
				.param(2, booking.customerId())
				.param(3, nowOffset)
				.param(4, booking.showtimeId())
				.param(5, sqlArray("uuid", seatIdArray))
				.param(6, nowOffset)
				.query(rs -> {
					String showtimeStatus = null;
					UUID pendingId = null;
					Set<UUID> takenSeats = null;
					while (rs.next()) {
						String kind = rs.getString("kind");
						if ("SHOWTIME".equals(kind)) {
							showtimeStatus = rs.getString("info");
						} else if ("PENDING".equals(kind)) {
							pendingId = rs.getObject("ref_id", UUID.class);
						} else if ("SEAT".equals(kind)) {
							if (takenSeats == null) {
								takenSeats = new HashSet<>();
							}
							takenSeats.add(rs.getObject("ref_id", UUID.class));
						}
					}
					return new PreCheckResult(showtimeStatus, pendingId, takenSeats != null ? takenSeats : Set.of());
				}));
		if (result.showtimeStatus() == null) {
			hotShowtimes.remove(booking.showtimeId());
			return new HoldOutcome.ShowtimeGone();
		}
		if ("CANCELLED".equals(result.showtimeStatus())) {
			hotShowtimes.remove(booking.showtimeId());
			return new HoldOutcome.ShowtimeCancelled();
		}
		if (result.pendingId() != null) {
			return new HoldOutcome.CustomerHasPending(result.pendingId());
		}
		if (!result.takenSeats().isEmpty()) {
			return new HoldOutcome.SeatsTaken(
				requestedSeatIds.stream().filter(result.takenSeats()::contains).toList());
		}
		return null;
	}

	boolean isHotShowtime(UUID showtimeId) {
		Long untilNanos = hotShowtimes.get(showtimeId);
		if (untilNanos == null) {
			return false;
		}
		if (nanoTimeSource.getAsLong() - untilNanos < 0) {
			return true;
		}
		hotShowtimes.remove(showtimeId, untilNanos);
		return false;
	}

	private void markHotShowtime(UUID showtimeId) {
		if (hotShowtimes.size() >= MAX_HOT_SHOWTIMES) {
			hotShowtimes.clear();
		}
		hotShowtimes.put(showtimeId, nanoTimeSource.getAsLong() + contentionWindowNanos);
	}

	private record PendingConflict(UUID bookingId, boolean live) {
	}

	private record SeatConflict(Set<UUID> liveSeats, boolean hasLapsed) {
	}

	private record PreCheckResult(String showtimeStatus, UUID pendingId, Set<UUID> takenSeats) {
	}

	private HoldOutcome holdWithJpa(Booking booking, Instant now, List<UUID> requestedSeatIds) {
		long[] bodyEnd = {-1L};
		boolean[] rollbackOnly = {false};
		try {
			HoldOutcome outcome = transaction.execute(status -> {
				String showtimeStatus = metrics.timeLockQuery("showtime_share", "hold", "lock_showtime", strategy,
					() -> jpa.lockShowtimeStatus(booking.showtimeId()));
				if ("CANCELLED".equals(showtimeStatus)) {
					status.setRollbackOnly();
					rollbackOnly[0] = true;
					return new HoldOutcome.ShowtimeCancelled();
				}
				metrics.timeDbQuery("hold", "delete_lapsed_holds", strategy, () ->
					jpa.deleteLapsedHolds(booking.customerId(), booking.showtimeId(), requestedSeatIds, now));
				Booking saved = metrics.timeDbQuery("hold", "persist_booking", strategy, () ->
					jpa.saveAndFlush(BookingEntity.from(booking)).toBooking());
				bodyEnd[0] = System.nanoTime();
				return new HoldOutcome.Held(saved);
			});
			if (bodyEnd[0] > 0 && !rollbackOnly[0]) {
				metrics.recordCommit("hold", strategy, System.nanoTime() - bodyEnd[0]);
			}
			return outcome;
		} catch (DataIntegrityViolationException e) {
			if (hasConstraint(e, "uq_booking_customer_pending")) {
				UUID pendingId = metrics.timeDbQuery("hold", "conflict_lookup", strategy, () ->
					jpa.findLivePending(booking.customerId(), now).map(BookingEntity::getId).orElse(null));
				return new HoldOutcome.CustomerHasPending(pendingId);
			}
			if (hasConstraint(e, "uq_booked_seat_showtime_seat")) {
				Set<UUID> taken = Set.copyOf(metrics.timeDbQuery("hold", "conflict_lookup", strategy, () ->
					jpa.findTakenSeats(booking.showtimeId(), requestedSeatIds, now)));
				return new HoldOutcome.SeatsTaken(requestedSeatIds.stream().filter(taken::contains).toList());
			}
			if (hasConstraint(e, "fk_booking_showtime")) {
				return new HoldOutcome.ShowtimeGone();
			}
			throw e;
		}
	}

	private static SqlTypeValue sqlArray(String pgType, Object[] values) {
		return (ps, paramIndex, sqlType, typeName) ->
			ps.setArray(paramIndex, ps.getConnection().createArrayOf(pgType, values));
	}
}
