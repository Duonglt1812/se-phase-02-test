package vn.edu.uet.cinema.api.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import vn.edu.uet.cinema.business.ConflictException;
import vn.edu.uet.cinema.business.account.AccountService;
import vn.edu.uet.cinema.business.account.RefreshTokenService;
import vn.edu.uet.cinema.business.audit.AuditLogService;
import vn.edu.uet.cinema.business.auditorium.Seat;
import vn.edu.uet.cinema.business.auditorium.SeatType;
import vn.edu.uet.cinema.business.booking.BookingRepository;
import vn.edu.uet.cinema.business.booking.BookingService;
import vn.edu.uet.cinema.business.booking.SeatsTakenException;
import vn.edu.uet.cinema.business.showtime.Showtime;
import vn.edu.uet.cinema.business.showtime.ShowtimeService;
import vn.edu.uet.cinema.business.showtime.inventory.BookingStatus;
import vn.edu.uet.cinema.business.showtime.inventory.HoldOutcome;
import vn.edu.uet.cinema.business.showtime.inventory.SeatInventory;
import vn.edu.uet.cinema.config.BookingMetrics;
import vn.edu.uet.cinema.config.OpenApiConfig;
import vn.edu.uet.cinema.config.SecurityConfig;

/**
 * Verifies P20 stackless ConflictException behavior and exception-free 409 ProblemDetail responses + metrics on
 * {@code POST /api/bookings}.
 */
@SpringBootTest(classes = BookingConflictHotPathTest.TestApp.class, properties = {
	"app.jwt.secret=p20-booking-conflict-secret-at-least-32-bytes",
	"app.rate-limit.enabled=false",
	"app.swagger.enabled=false"
})
@AutoConfigureMockMvc
class BookingConflictHotPathTest {

	@Autowired MockMvc mvc;
	@Autowired JwtEncoder jwtEncoder;
	@Autowired SimpleMeterRegistry meterRegistry;
	@MockitoBean ShowtimeService showtimes;
	@MockitoBean BookingRepository bookingRepository;
	@MockitoBean SeatInventory inventory;

	@MockitoBean AccountService accounts;
	@MockitoBean RefreshTokenService refreshTokens;
	@MockitoBean AuditLogService auditLogs;

	@Test
	void conflictExceptionsSkipStackTraceCapture() {
		ConflictException conflict = new ConflictException("Seats are being booked by others right now, try again");
		SeatsTakenException taken = new SeatsTakenException(List.of(UUID.randomUUID()));

		assertThat(conflict.getStackTrace()).isEmpty();
		assertThat(taken.getStackTrace()).isEmpty();
	}

	@Test
	void postBookingsReturns201AndAllFiveRfc9457ConflictOutcomesWithMetricsWithoutThrowing() throws Exception {
		UUID customerId = UUID.randomUUID();
		UUID showtimeId = UUID.randomUUID();
		UUID auditoriumId = UUID.randomUUID();
		UUID seatId = UUID.randomUUID();
		Instant startsAt = Instant.now().plusSeconds(3600);
		Showtime showtime = new Showtime(showtimeId, UUID.randomUUID(), auditoriumId,
			startsAt, startsAt.plusSeconds(7200), 100_000L);
		when(showtimes.getScheduled(showtimeId)).thenReturn(showtime);
		when(showtimes.seatsById(auditoriumId)).thenReturn(Map.of(seatId, new Seat(seatId, "A", 1, SeatType.STANDARD)));

		String token = customerToken(customerId);
		String body = "{\"showtimeId\":\"" + showtimeId + "\",\"seatIds\":[\"" + seatId + "\"]}";

		// 1. Held -> 201 Created
		when(inventory.hold(any(), any())).thenAnswer(inv -> new HoldOutcome.Held(inv.getArgument(0)));
		mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + token)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.showtimeId").value(showtimeId.toString()))
			.andExpect(jsonPath("$.status").value(BookingStatus.PENDING.name()))
			.andExpect(jsonPath("$.totalPrice").value(100_000));

		// Clear hold from AntiHoarding isn't needed for distinct customer IDs below; issue fresh customer tokens.
		// 2. SeatsTaken -> 409 + seatIds + metrics
		UUID otherCustomer = UUID.randomUUID();
		String otherToken = customerToken(otherCustomer);
		when(inventory.hold(any(), any())).thenReturn(new HoldOutcome.SeatsTaken(List.of(seatId)));
		mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + otherToken)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(409))
			.andExpect(jsonPath("$.detail").value("Seat already taken: [" + seatId + "]"))
			.andExpect(jsonPath("$.seatIds").value(contains(seatId.toString())));

		// 3. CustomerHasPending -> 409 + metrics
		UUID pendingId = UUID.randomUUID();
		when(inventory.hold(any(), any())).thenReturn(new HoldOutcome.CustomerHasPending(pendingId));
		mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + otherToken)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Customer already has a Pending Booking " + pendingId));

		// 4. Busy -> 409 + metrics
		when(inventory.hold(any(), any())).thenReturn(new HoldOutcome.Busy());
		mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + otherToken)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Seats are being booked by others right now, try again"));

		// 5. ShowtimeCancelled -> 409 + metrics
		when(inventory.hold(any(), any())).thenReturn(new HoldOutcome.ShowtimeCancelled());
		mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + otherToken)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Showtime is Cancelled"));

		// 6. ShowtimeGone -> 409 + metrics
		when(inventory.hold(any(), any())).thenReturn(new HoldOutcome.ShowtimeGone());
		mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + otherToken)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Showtime no longer exists"));

		assertThat(conflictCount("seats_taken")).isEqualTo(1.0);
		assertThat(conflictCount("customer_has_pending")).isEqualTo(1.0);
		assertThat(conflictCount("busy")).isEqualTo(1.0);
		assertThat(conflictCount("showtime_cancelled")).isEqualTo(1.0);
		assertThat(conflictCount("showtime_gone")).isEqualTo(1.0);
	}

	private double conflictCount(String reason) {
		return meterRegistry.get(BookingMetrics.HTTP_CONFLICT_COUNTER).tag("reason", reason).counter().count();
	}

	private String customerToken(UUID customerId) {
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.subject(customerId.toString())
			.id(UUID.randomUUID().toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(900))
			.claim(SecurityConfig.ROLES_CLAIM, List.of("CUSTOMER"))
			.build();
		return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableAutoConfiguration(excludeName = {
		"org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
		"org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"})
	@ComponentScan(basePackages = "vn.edu.uet.cinema.api.booking")
	@Import({OpenApiConfig.class, SecurityConfig.class})
	static class TestApp {

		@Bean
		SimpleMeterRegistry meterRegistry() {
			return new SimpleMeterRegistry();
		}

		@Bean
		BookingMetrics bookingMetrics(SimpleMeterRegistry meterRegistry) {
			return new BookingMetrics(meterRegistry);
		}

		@Bean
		BookingService bookingService(ShowtimeService showtimes, BookingRepository bookings, SeatInventory inventory) {
			return new BookingService(showtimes, bookings, inventory);
		}
	}
}
