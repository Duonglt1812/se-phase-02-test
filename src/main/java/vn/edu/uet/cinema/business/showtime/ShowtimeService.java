package vn.edu.uet.cinema.business.showtime;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import vn.edu.uet.cinema.business.ConflictException;
import vn.edu.uet.cinema.business.NotFoundException;
import vn.edu.uet.cinema.business.audit.AuditAction;
import vn.edu.uet.cinema.business.audit.AuditDetails;
import vn.edu.uet.cinema.business.audit.AuditLog;
import vn.edu.uet.cinema.business.audit.AuditTargetType;
import vn.edu.uet.cinema.business.auditorium.AuditoriumService;
import vn.edu.uet.cinema.business.auditorium.Seat;
import vn.edu.uet.cinema.business.movie.MovieService;
import vn.edu.uet.cinema.business.showtime.inventory.CancelOutcome;
import vn.edu.uet.cinema.business.showtime.inventory.Cancellation;
import vn.edu.uet.cinema.business.showtime.inventory.CancellationReason;
import vn.edu.uet.cinema.business.showtime.inventory.DeleteOutcome;
import vn.edu.uet.cinema.business.showtime.inventory.SeatInventory;
import vn.edu.uet.cinema.business.showtime.inventory.SeatStatus;

public class ShowtimeService {

	private static final int MAX_NOTE_LENGTH = 200;
	private static final int MAX_LIST_CACHE_ENTRIES = 1024;
	private static final int MAX_PRICED_SEATS_CACHE_ENTRIES = 4096;
	private static final int MAX_SCHEDULED_CACHE_ENTRIES = 4096;
	private static final long SCHEDULED_CACHE_TTL_NANOS = 30_000_000_000L;

	private record ListKey(Instant fromInclusive, Instant toExclusive, UUID cinemaId, UUID movieId) {
	}

	private record CachedShowtime(Showtime showtime, long cachedAtNanos) {
	}

	private final MovieService movies;
	private final AuditoriumService auditoriums;
	private final ShowtimeRepository showtimes;
	private final SeatInventory inventory;
	private final Consumer<UUID> onShowtimeCancelled;
	private final Map<UUID, List<Seat>> layouts = new ConcurrentHashMap<>();
	private final Map<UUID, Map<UUID, Seat>> seatsByIdCache = new ConcurrentHashMap<>();
	private final Map<UUID, CachedShowtime> scheduledCache = new ConcurrentHashMap<>();
	private final AtomicLong scheduledEpoch = new AtomicLong();
	private final Map<UUID, List<PricedSeat>> pricedSeatsCache = new ConcurrentHashMap<>();
	private final Map<ListKey, List<Showtime>> listCache = new ConcurrentHashMap<>();
	private final AtomicLong listEpoch = new AtomicLong();

	public ShowtimeService(MovieService movies, AuditoriumService auditoriums, ShowtimeRepository showtimes,
		SeatInventory inventory) {
		this(movies, auditoriums, showtimes, inventory, showtimeId -> {});
	}

	public ShowtimeService(MovieService movies, AuditoriumService auditoriums, ShowtimeRepository showtimes,
		SeatInventory inventory, Consumer<UUID> onShowtimeCancelled) {
		this.movies = movies;
		this.auditoriums = auditoriums;
		this.showtimes = showtimes;
		this.inventory = inventory;
		this.onShowtimeCancelled = Objects.requireNonNull(onShowtimeCancelled, "onShowtimeCancelled must not be null");
	}

	public Showtime create(UUID movieId, UUID auditoriumId, Instant startsAt, long basePrice) {
		return create(null, movieId, auditoriumId, startsAt, basePrice, Instant.now());
	}

	public Showtime create(UUID actorId, UUID movieId, UUID auditoriumId, Instant startsAt, long basePrice,
		Instant now) {
		if (basePrice <= 0) {
			throw new InvalidShowtimeException("Base price must be positive");
		}
		if (basePrice > SeatPricing.MAX_BASE_PRICE) {
			throw new InvalidShowtimeException("Base price must be at most " + SeatPricing.MAX_BASE_PRICE);
		}
		int durationMinutes = movies.get(movieId).durationMinutes();
		auditoriums.get(auditoriumId);
		Instant endsAt;
		try {
			endsAt = startsAt.plusSeconds(((long) durationMinutes + 15) * 60);
		} catch (DateTimeException e) {
			throw new InvalidShowtimeException("Showtime start time is out of supported range");
		}
		if (showtimes.existsOverlapping(auditoriumId, startsAt, endsAt)) {
			throw new ConflictException("Auditorium has an overlapping Showtime");
		}
		Showtime showtime = new Showtime(UUID.randomUUID(), movieId, auditoriumId, startsAt, endsAt, basePrice);
		Showtime saved;
		if (actorId == null) {
			saved = showtimes.save(showtime);
		} else {
			Instant timestamp = now != null ? now : Instant.now();
			String details = AuditDetails.builder()
				.put("movieId", movieId)
				.put("auditoriumId", auditoriumId)
				.put("startsAt", startsAt)
				.put("endsAt", endsAt)
				.put("basePrice", basePrice)
				.toJson();
			AuditLog auditLog = AuditLog.of(actorId, AuditAction.SHOWTIME_CREATED, AuditTargetType.SHOWTIME,
				showtime.id(), details, timestamp);
			saved = showtimes.save(showtime, auditLog);
		}
		invalidateListCache();
		if (actorId != null && saved.status() == ShowtimeStatus.SCHEDULED) {
			cacheScheduled(saved, System.nanoTime());
		}
		return saved;
	}

	public Showtime get(UUID id) {
		long nowNanos = System.nanoTime();
		CachedShowtime cached = scheduledCache.get(id);
		if (cached != null) {
			if (nowNanos - cached.cachedAtNanos() < SCHEDULED_CACHE_TTL_NANOS) {
				return cached.showtime();
			}
			scheduledCache.remove(id, cached);
		}
		long epochBeforeRead = scheduledEpoch.get();
		Showtime showtime = showtimes.findById(id).orElseThrow(() -> new NotFoundException("Showtime not found"));
		// Skip caching if a cancel/delete happened during the DB read so stale SCHEDULED entries cannot poison the cache.
		if (showtime.status() == ShowtimeStatus.SCHEDULED && scheduledEpoch.get() == epochBeforeRead) {
			CachedShowtime entry = cacheScheduled(showtime, System.nanoTime());
			if (scheduledEpoch.get() != epochBeforeRead) {
				scheduledCache.remove(id, entry);
			}
		}
		return showtime;
	}

	/** A Showtime whose Seats can still be chosen: a Cancelled one is a conflict. */
	public Showtime getScheduled(UUID id) {
		Showtime showtime = get(id);
		if (showtime.status() == ShowtimeStatus.CANCELLED) {
			invalidateScheduledCache(id);
			throw new ConflictException("Showtime is Cancelled");
		}
		return showtime;
	}

	/** The Seats of the Showtime's Auditorium in layout order, each priced from its Seat Type, keyed by Seat id. */
	public Map<UUID, PricedSeat> pricedSeats(Showtime showtime) {
		List<PricedSeat> pricedList = pricedSeatList(showtime);
		Map<UUID, PricedSeat> priced = new LinkedHashMap<>(pricedList.size() * 2);
		for (PricedSeat ps : pricedList) {
			priced.put(ps.seat().id(), ps);
		}
		return priced;
	}

	/** The Seats of an Auditorium keyed by Seat id, cached without allocating per-request pricing wrappers. */
	public Map<UUID, Seat> seatsById(UUID auditoriumId) {
		Map<UUID, Seat> byId = seatsByIdCache.get(auditoriumId);
		if (byId != null) {
			return byId;
		}
		Map<UUID, Seat> computed = new LinkedHashMap<>();
		for (Seat seat : layout(auditoriumId)) {
			computed.put(seat.id(), seat);
		}
		Map<UUID, Seat> immutable = Collections.unmodifiableMap(computed);
		Map<UUID, Seat> existing = seatsByIdCache.putIfAbsent(auditoriumId, immutable);
		return existing != null ? existing : immutable;
	}

	/**
	 * An Auditorium's Seats, read once (ADR 0008). Auditoriums are not edited, and one with a Showtime cannot be
	 * deleted (ADR 0006), so the layout behind a Showtime is fixed on every instance. A change that lets an
	 * Auditorium's Seats change must evict it here.
	 */
	private List<Seat> layout(UUID auditoriumId) {
		// get() never locks; computeIfAbsent() can lock its bin even for a key that is already there.
		List<Seat> seats = layouts.get(auditoriumId);
		return seats != null ? seats : layouts.computeIfAbsent(auditoriumId, id -> auditoriums.get(id).seats());
	}

	private List<PricedSeat> pricedSeatList(Showtime showtime) {
		List<PricedSeat> cached = pricedSeatsCache.get(showtime.id());
		if (cached != null) {
			return cached;
		}
		List<Seat> seats = layout(showtime.auditoriumId());
		long basePrice = showtime.basePrice();
		List<PricedSeat> computed = new ArrayList<>(seats.size());
		for (Seat seat : seats) {
			computed.add(new PricedSeat(seat, SeatPricing.price(seat.type(), basePrice)));
		}
		List<PricedSeat> immutable = Collections.unmodifiableList(computed);
		if (pricedSeatsCache.size() >= MAX_PRICED_SEATS_CACHE_ENTRIES) {
			pricedSeatsCache.clear();
		}
		List<PricedSeat> existing = pricedSeatsCache.putIfAbsent(showtime.id(), immutable);
		return existing != null ? existing : immutable;
	}

	/** Every Seat of a Scheduled Showtime with its price and status at {@code now}. */
	public List<SeatMapEntry> seatMap(UUID id, Instant now) {
		Showtime showtime = getScheduled(id);
		Map<UUID, SeatStatus> statuses = inventory.statuses(id, now);
		List<PricedSeat> priced = pricedSeatList(showtime);
		List<SeatMapEntry> entries = new ArrayList<>(priced.size());
		for (PricedSeat ps : priced) {
			entries.add(new SeatMapEntry(ps, statuses.getOrDefault(ps.seat().id(), SeatStatus.AVAILABLE)));
		}
		return entries;
	}

	/** Returns cached immutable priced seats plus occupied statuses without allocating SeatMapEntry wrappers. */
	public SeatMapData seatMapData(UUID id, Instant now) {
		Showtime showtime = getScheduled(id);
		Map<UUID, SeatStatus> statuses = inventory.statuses(id, now);
		List<PricedSeat> priced = pricedSeatList(showtime);
		return new SeatMapData(showtime.id(), priced, statuses);
	}

	/** Monotonically increasing version bumped whenever showtime listing cache is invalidated. */
	public long listEpoch() {
		return listEpoch.get();
	}

	public List<Showtime> list(Instant fromInclusive, Instant toExclusive, UUID cinemaId, UUID movieId) {
		ListKey key = new ListKey(fromInclusive, toExclusive, cinemaId, movieId);
		List<Showtime> cached = listCache.get(key);
		if (cached != null) {
			return cached;
		}
		long epochBeforeRead = listEpoch.get();
		List<Showtime> loaded = List.copyOf(showtimes.findByStartsAtBetween(fromInclusive, toExclusive, cinemaId, movieId));
		// Skip caching if a write happened during the DB read so stale snapshots cannot survive invalidation.
		if (listEpoch.get() == epochBeforeRead) {
			if (listCache.size() >= MAX_LIST_CACHE_ENTRIES) {
				listCache.clear();
			}
			listCache.putIfAbsent(key, loaded);
			if (listEpoch.get() != epochBeforeRead) {
				listCache.remove(key, loaded);
			}
		}
		return loaded;
	}

	private void invalidateListCache() {
		listEpoch.incrementAndGet();
		listCache.clear();
	}

	private CachedShowtime cacheScheduled(Showtime showtime, long nowNanos) {
		if (scheduledCache.size() >= MAX_SCHEDULED_CACHE_ENTRIES) {
			scheduledCache.clear();
		}
		CachedShowtime entry = new CachedShowtime(showtime, nowNanos);
		CachedShowtime existing = scheduledCache.putIfAbsent(showtime.id(), entry);
		return existing != null ? existing : entry;
	}

	private void invalidateScheduledCache(UUID id) {
		scheduledEpoch.incrementAndGet();
		scheduledCache.remove(id);
		pricedSeatsCache.remove(id);
	}

	/** Its Pending Bookings are deleted and its Confirmed ones become Refunded. A blank note counts as no note. */
	public Showtime cancel(UUID id, CancellationReason reason, String note, Instant now) {
		return cancel(null, id, reason, note, now);
	}

	/** Cancels the Showtime and records an atomic audit entry when {@code actorId} is non-null (S4). */
	public Showtime cancel(UUID actorId, UUID id, CancellationReason reason, String note, Instant now) {
		if (note != null && note.length() > MAX_NOTE_LENGTH) {
			throw new InvalidShowtimeException("A cancellation note has at most " + MAX_NOTE_LENGTH + " characters");
		}
		String given = note == null || note.isBlank() ? null : note;
		if (reason == CancellationReason.OTHER && given == null) {
			throw new InvalidShowtimeException("A Cancellation Reason of Other needs a note");
		}
		Cancellation cancellation = new Cancellation(reason, given);
		CancelOutcome outcome = actorId == null
			? inventory.cancel(id, cancellation, now)
			: inventory.cancel(actorId, id, cancellation, now);
		invalidateScheduledCache(id);
		return switch (outcome) {
			case CancelOutcome.Cancelled cancelled -> {
				invalidateListCache();
				onShowtimeCancelled.accept(id);
				Showtime showtime = get(id);
				yield new Showtime(showtime.id(), showtime.movieId(),
					showtime.auditoriumId(), showtime.startsAt(), showtime.endsAt(), showtime.basePrice(),
					ShowtimeStatus.CANCELLED, cancellation);
			}
			case CancelOutcome.NotCancellable notCancellable ->
				throw new ConflictException("Showtime is already Cancelled or has ended");
			case CancelOutcome.NotFound notFound ->
				throw new NotFoundException("Showtime not found");
		};
	}

	public void delete(UUID id, Instant now) {
		delete(null, id, now);
	}

	public void delete(UUID actorId, UUID id, Instant now) {
		DeleteOutcome outcome = actorId == null
			? inventory.delete(id, now)
			: inventory.delete(actorId, id, now);
		switch (outcome) {
			case DeleteOutcome.Deleted deleted -> {
				invalidateScheduledCache(id);
				invalidateListCache();
			}
			case DeleteOutcome.HasBookings hasBookings -> throw new ConflictException("Showtime has Bookings");
			case DeleteOutcome.NotFound notFound -> {
				invalidateScheduledCache(id);
				throw new NotFoundException("Showtime not found");
			}
		}
	}
}
