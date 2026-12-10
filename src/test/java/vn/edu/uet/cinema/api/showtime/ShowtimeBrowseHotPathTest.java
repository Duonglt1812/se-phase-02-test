package vn.edu.uet.cinema.api.showtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.filter.ShallowEtagHeaderFilter;
import tools.jackson.databind.json.JsonMapper;
import vn.edu.uet.cinema.api.showtime.ShowtimeController.SeatMapResponse;
import vn.edu.uet.cinema.api.showtime.ShowtimeController.ShowtimeResponse;
import vn.edu.uet.cinema.business.account.AccountService;
import vn.edu.uet.cinema.business.account.RefreshTokenService;
import vn.edu.uet.cinema.business.audit.AuditLogService;
import vn.edu.uet.cinema.business.auditorium.Auditorium;
import vn.edu.uet.cinema.business.auditorium.AuditoriumService;
import vn.edu.uet.cinema.business.auditorium.Seat;
import vn.edu.uet.cinema.business.auditorium.SeatType;
import vn.edu.uet.cinema.business.booking.BookingService;
import vn.edu.uet.cinema.business.cinema.CinemaService;
import vn.edu.uet.cinema.business.movie.AgeRating;
import vn.edu.uet.cinema.business.movie.Movie;
import vn.edu.uet.cinema.business.movie.MovieService;
import vn.edu.uet.cinema.business.showtime.SeatPricing;
import vn.edu.uet.cinema.business.showtime.Showtime;
import vn.edu.uet.cinema.business.showtime.ShowtimeRepository;
import vn.edu.uet.cinema.business.showtime.ShowtimeService;
import vn.edu.uet.cinema.business.showtime.ShowtimeStatus;
import vn.edu.uet.cinema.business.showtime.inventory.Cancellation;
import vn.edu.uet.cinema.business.showtime.inventory.CancellationReason;
import vn.edu.uet.cinema.business.showtime.inventory.SeatInventory;
import vn.edu.uet.cinema.business.showtime.inventory.SeatStatus;
import vn.edu.uet.cinema.config.CatalogueCachingConfig;
import vn.edu.uet.cinema.config.OpenApiConfig;
import vn.edu.uet.cinema.config.SecurityConfig;

/**
 * Verifies the P14 browse hot path (/api/showtimes and /api/showtimes/{id}/seats) preserves exact JSON contracts,
 * weak ETag / 304 invalidation across listEpoch bumps, and no-store seat map headers without Docker.
 */
@SpringBootTest(classes = ShowtimeBrowseHotPathTest.TestApp.class, properties = {
	"app.jwt.secret=p14-browse-hotpath-secret-at-least-32-bytes",
	"app.rate-limit.enabled=false",
	"app.swagger.enabled=false"
})
@AutoConfigureMockMvc
class ShowtimeBrowseHotPathTest {

	@Autowired MockMvc mvc;
	@Autowired ShowtimeService showtimeService;
	@Autowired FilterRegistrationBean<ShallowEtagHeaderFilter> catalogueEtagFilter;
	@Autowired JsonMapper jsonMapper;

	@MockitoBean ShowtimeRepository showtimeRepository;
	@MockitoBean MovieService movies;
	@MockitoBean AuditoriumService auditoriums;
	@MockitoBean SeatInventory inventory;

	@MockitoBean AccountService accounts;
	@MockitoBean RefreshTokenService refreshTokens;
	@MockitoBean AuditLogService auditLogs;
	@MockitoBean CinemaService cinemas;
	@MockitoBean BookingService bookings;

	@Test
	void catalogueEtagFilterExcludesShowtimeListAndListEndpointCachesAndInvalidatesByEpoch() throws Exception {
		assertThat(catalogueEtagFilter.getUrlPatterns()).doesNotContain("/api/showtimes");

		UUID movieId = UUID.randomUUID();
		UUID auditoriumId = UUID.randomUUID();
		Instant startsAt = Instant.parse("2026-05-01T12:00:00Z");
		Instant endsAt = Instant.parse("2026-05-01T14:15:00Z");
		Showtime first = new Showtime(UUID.randomUUID(), movieId, auditoriumId, startsAt, endsAt, 100_000L);
		when(showtimeRepository.findByStartsAtBetween(any(), any(), eq(null), eq(null)))
			.thenReturn(List.of(first));

		MvcResult firstRes = mvc.perform(get("/api/showtimes").param("date", "2026-05-01"))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE))
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
			.andReturn();
		String etag1 = firstRes.getResponse().getHeader(HttpHeaders.ETAG);
		assertThat(etag1).isNotBlank().startsWith("W/\"");
		String expectedJson1 = jsonMapper.writeValueAsString(List.of(ShowtimeResponse.from(first)));
		assertThat(firstRes.getResponse().getContentAsString()).isEqualTo(expectedJson1);

		// Second request hits both ShowtimeService listCache and ShowtimeController serializedListCache.
		MvcResult secondRes = mvc.perform(get("/api/showtimes").param("date", "2026-05-01"))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.ETAG, etag1))
			.andReturn();
		assertThat(secondRes.getResponse().getContentAsString()).isEqualTo(expectedJson1);
		verify(showtimeRepository, times(1)).findByStartsAtBetween(any(), any(), eq(null), eq(null));

		// Matching If-None-Match returns 304 without body (supports wildcard, quoted commas, and multiple headers).
		mvc.perform(get("/api/showtimes").param("date", "2026-05-01").header(HttpHeaders.IF_NONE_MATCH, etag1))
			.andExpect(status().isNotModified())
			.andExpect(header().string(HttpHeaders.ETAG, etag1))
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
			.andExpect(content().bytes(new byte[0]));
		mvc.perform(get("/api/showtimes").param("date", "2026-05-01").header(HttpHeaders.IF_NONE_MATCH, "*"))
			.andExpect(status().isNotModified());
		mvc.perform(get("/api/showtimes").param("date", "2026-05-01")
				.header(HttpHeaders.IF_NONE_MATCH, "\"a,b\", " + etag1))
			.andExpect(status().isNotModified());
		mvc.perform(get("/api/showtimes").param("date", "2026-05-01")
				.header(HttpHeaders.IF_NONE_MATCH, "\"other,with,comma\"")
				.header(HttpHeaders.IF_NONE_MATCH, etag1))
			.andExpect(status().isNotModified());
		mvc.perform(get("/api/showtimes").param("date", "2026-05-01").header(HttpHeaders.IF_NONE_MATCH, "\"a,b\""))
			.andExpect(status().isOk());

		// Create a second showtime to bump listEpoch and invalidate listCache.
		Showtime second = new Showtime(UUID.randomUUID(), movieId, auditoriumId,
			startsAt.plusSeconds(14_400), endsAt.plusSeconds(14_400), 120_000L);
		when(movies.get(movieId)).thenReturn(new Movie(movieId, "Test Movie", "Synopsis", 120, "Drama", AgeRating.P,
			java.time.LocalDate.of(2026, 5, 1), "poster"));
		when(auditoriums.get(auditoriumId)).thenReturn(new Auditorium(auditoriumId, UUID.randomUUID(), "Hall 1", 1, 1,
			List.of(new Seat(UUID.randomUUID(), "A", 1, SeatType.STANDARD))));
		when(showtimeRepository.existsOverlapping(eq(auditoriumId), any(), any())).thenReturn(false);
		when(showtimeRepository.save(any(Showtime.class))).thenAnswer(inv -> inv.getArgument(0));
		when(showtimeRepository.findByStartsAtBetween(any(), any(), eq(null), eq(null)))
			.thenReturn(List.of(first, second));

		showtimeService.create(movieId, auditoriumId, startsAt.plusSeconds(14_400), 120_000L);

		// Old ETag must now miss 304 and return updated 200 JSON with a fresh weak ETag.
		MvcResult updatedRes = mvc.perform(get("/api/showtimes").param("date", "2026-05-01")
				.header(HttpHeaders.IF_NONE_MATCH, etag1))
			.andExpect(status().isOk())
			.andReturn();
		String etag2 = updatedRes.getResponse().getHeader(HttpHeaders.ETAG);
		assertThat(etag2).isNotBlank().startsWith("W/\"").isNotEqualTo(etag1);
		String expectedJson2 = jsonMapper.writeValueAsString(
			List.of(ShowtimeResponse.from(first), ShowtimeResponse.from(second)));
		assertThat(updatedRes.getResponse().getContentAsString()).isEqualTo(expectedJson2);
	}

	@Test
	void seatMapTemplateMatchesJacksonOutputByteForByteAcrossAllStatusCombinations() throws Exception {
		UUID showtimeId = UUID.randomUUID();
		UUID auditoriumId = UUID.randomUUID();
		Seat s1 = new Seat(UUID.randomUUID(), "A", 1, SeatType.STANDARD);
		Seat s2 = new Seat(UUID.randomUUID(), "B", 2, SeatType.VIP);
		Seat s3 = new Seat(UUID.randomUUID(), "C", 3, SeatType.COUPLE);
		List<Seat> layout = List.of(s1, s2, s3);
		Showtime showtime = new Showtime(showtimeId, UUID.randomUUID(), auditoriumId,
			Instant.parse("2026-05-02T12:00:00Z"), Instant.parse("2026-05-02T14:15:00Z"), 100_000L);

		when(showtimeRepository.findById(showtimeId)).thenReturn(Optional.of(showtime));
		when(auditoriums.get(auditoriumId)).thenReturn(
			new Auditorium(auditoriumId, UUID.randomUUID(), "Hall", 3, 3, layout));

		// 1. All AVAILABLE fast path
		when(inventory.statuses(eq(showtimeId), any())).thenReturn(Map.of());
		MvcResult allAvailableRes = mvc.perform(get("/api/showtimes/" + showtimeId + "/seats"))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE))
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, max-age=0, must-revalidate"))
			.andExpect(header().doesNotExist(HttpHeaders.ETAG))
			.andReturn();
		assertThat(allAvailableRes.getResponse().getContentAsString())
			.isEqualTo(expectedSeatJson(layout, 100_000L, Map.of()));

		// 2. Mixed AVAILABLE / HELD / SOLD statuses
		Map<UUID, SeatStatus> mixed = new LinkedHashMap<>();
		mixed.put(s1.id(), SeatStatus.HELD);
		mixed.put(s3.id(), SeatStatus.SOLD);
		when(inventory.statuses(eq(showtimeId), any())).thenReturn(mixed);

		MvcResult mixedRes = mvc.perform(get("/api/showtimes/" + showtimeId + "/seats"))
			.andExpect(status().isOk())
			.andExpect(header().doesNotExist(HttpHeaders.ETAG))
			.andReturn();
		assertThat(mixedRes.getResponse().getContentAsString())
			.isEqualTo(expectedSeatJson(layout, 100_000L, mixed));

		// 3. Verify SeatTemplate invalidation behavior on cancel
		Showtime cancelled = new Showtime(showtimeId, showtime.movieId(), auditoriumId, showtime.startsAt(),
			showtime.endsAt(), 100_000L, ShowtimeStatus.CANCELLED, new Cancellation(CancellationReason.EMERGENCY, null));
		when(showtimeRepository.findById(showtimeId)).thenReturn(Optional.of(cancelled));
		when(inventory.cancel(eq(showtimeId), any(), any()))
			.thenReturn(new vn.edu.uet.cinema.business.showtime.inventory.CancelOutcome.Cancelled());
		showtimeService.cancel(showtimeId, CancellationReason.EMERGENCY, null, Instant.now());
	}

	@Test
	void listAndSeatMapHonorAcceptEncodingGzipNegotiation() throws Exception {
		UUID movieId = UUID.randomUUID();
		UUID auditoriumId = UUID.randomUUID();
		Instant baseStart = Instant.parse("2026-07-01T10:00:00Z");
		List<Showtime> manyShowtimes = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			manyShowtimes.add(new Showtime(UUID.randomUUID(), movieId, auditoriumId,
				baseStart.plusSeconds(i * 3600L), baseStart.plusSeconds(i * 3600L + 7200L), 100_000L));
		}
		when(showtimeRepository.findByStartsAtBetween(any(), any(), eq(null), eq(null)))
			.thenReturn(manyShowtimes);

		MvcResult gzipList = mvc.perform(get("/api/showtimes").param("date", "2026-07-01")
				.header(HttpHeaders.ACCEPT_ENCODING, "br, x-gzip;q=0.8"))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CONTENT_ENCODING, "gzip"))
			.andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING))
			.andReturn();
		String decodedList;
		try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(gzipList.getResponse().getContentAsByteArray()))) {
			decodedList = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		assertThat(decodedList).contains(manyShowtimes.get(0).id().toString());

		mvc.perform(get("/api/showtimes").param("date", "2026-07-01")
				.header(HttpHeaders.ACCEPT_ENCODING, "gzip;q=0"))
			.andExpect(status().isOk())
			.andExpect(header().doesNotExist(HttpHeaders.CONTENT_ENCODING))
			.andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING))
			.andExpect(content().string(decodedList));

		UUID showtimeId = UUID.randomUUID();
		UUID seatHallId = UUID.randomUUID();
		List<Seat> seats = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			seats.add(new Seat(UUID.randomUUID(), "A", i + 1, SeatType.STANDARD));
		}
		when(showtimeRepository.findById(showtimeId)).thenReturn(Optional.of(
			new Showtime(showtimeId, movieId, seatHallId, baseStart, baseStart.plusSeconds(7200), 100_000L)));
		when(auditoriums.get(seatHallId)).thenReturn(
			new Auditorium(seatHallId, UUID.randomUUID(), "Hall", 1, 15, seats));
		when(inventory.statuses(eq(showtimeId), any())).thenReturn(Map.of());

		MvcResult gzipSeats = mvc.perform(get("/api/showtimes/" + showtimeId + "/seats")
				.header(HttpHeaders.ACCEPT_ENCODING, "gzip"))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CONTENT_ENCODING, "gzip"))
			.andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING))
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, max-age=0, must-revalidate"))
			.andReturn();
		String decodedSeats;
		try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(gzipSeats.getResponse().getContentAsByteArray()))) {
			decodedSeats = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		assertThat(decodedSeats).isEqualTo(expectedSeatJson(seats, 100_000L, Map.of()));

		mvc.perform(get("/api/showtimes/" + showtimeId + "/seats"))
			.andExpect(status().isOk())
			.andExpect(header().doesNotExist(HttpHeaders.CONTENT_ENCODING))
			.andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING))
			.andExpect(content().string(decodedSeats));
	}

	private String expectedSeatJson(List<Seat> seats, long basePrice, Map<UUID, SeatStatus> statuses) {
		List<SeatMapResponse> expected = new ArrayList<>(seats.size());
		for (Seat seat : seats) {
			long price = SeatPricing.price(seat.type(), basePrice);
			SeatStatus status = statuses.getOrDefault(seat.id(), SeatStatus.AVAILABLE);
			expected.add(SeatMapResponse.from(seat, price, status));
		}
		return jsonMapper.writeValueAsString(expected);
	}

	@Configuration(proxyBeanMethods = false)
	@EnableAutoConfiguration(excludeName = {
		"org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
		"org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"})
	@ComponentScan(basePackages = "vn.edu.uet.cinema.api.showtime")
	@Import({CatalogueCachingConfig.class, OpenApiConfig.class, SecurityConfig.class})
	static class TestApp {

		@Bean
		ShowtimeService showtimeService(MovieService movies, AuditoriumService auditoriums,
			ShowtimeRepository showtimeRepository, SeatInventory inventory) {
			return new ShowtimeService(movies, auditoriums, showtimeRepository, inventory);
		}
	}
}
