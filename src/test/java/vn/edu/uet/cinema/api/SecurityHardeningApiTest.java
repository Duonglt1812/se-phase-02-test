package vn.edu.uet.cinema.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.edu.uet.cinema.TestcontainersConfiguration;
import vn.edu.uet.cinema.business.auditorium.Auditorium;
import vn.edu.uet.cinema.business.auditorium.AuditoriumService;
import vn.edu.uet.cinema.business.cinema.CinemaService;
import vn.edu.uet.cinema.business.movie.AgeRating;
import vn.edu.uet.cinema.business.movie.MovieService;
import vn.edu.uet.cinema.business.showtime.ShowtimeService;

@SpringBootTest(properties = {
	"app.rate-limit.enabled=true",
	"app.rate-limit.auth.capacity=3",
	"app.rate-limit.auth.refill-tokens=3",
	"app.rate-limit.auth.refill-duration-seconds=60",
	"app.rate-limit.login.account.capacity=2",
	"app.rate-limit.login.account.refill-tokens=2",
	"app.rate-limit.login.account.refill-duration-seconds=60",
	"app.anti-hoarding.enabled=true",
	"app.anti-hoarding.max-active-holds-per-ip=1"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SecurityHardeningApiTest {

	@Autowired MockMvc mvc;
	@Autowired CinemaService cinemas;
	@Autowired AuditoriumService auditoriums;
	@Autowired MovieService movies;
	@Autowired ShowtimeService showtimes;

	@Test
	void xffSpoofingCannotBypassAuthRateLimit() throws Exception {
		String clientIp = "10.50.0.1";
		for (int i = 0; i < 3; i++) {
			mvc.perform(post("/api/auth/login")
					.with(remoteAddr(clientIp))
					.header("X-Forwarded-For", "198.51.100." + (i + 1))
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"xff-%d-%s@example.com\",\"password\":\"wrong-pw\"}"
						.formatted(i, UUID.randomUUID())))
				.andExpect(status().isUnauthorized());
		}

		String retryAfter = mvc.perform(post("/api/auth/login")
				.with(remoteAddr(clientIp))
				.header("X-Forwarded-For", "203.0.113.99")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"xff-final-%s@example.com\",\"password\":\"wrong-pw\"}"
					.formatted(UUID.randomUUID())))
			.andExpect(status().isTooManyRequests())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(header().exists("Retry-After"))
			.andReturn().getResponse().getHeader("Retry-After");

		assertThat(Long.parseLong(retryAfter)).isGreaterThanOrEqualTo(1L);
	}

	@Test
	void loginEnforcesPerAccountLimitAcrossDistinctRemoteIps() throws Exception {
		String email = "victim-" + UUID.randomUUID() + "@example.com";
		mvc.perform(post("/api/auth/register")
				.with(remoteAddr("10.50.1.1"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"password123\",\"fullName\":\"Victim\"}".formatted(email)))
			.andExpect(status().isCreated());

		// 1st login attempt succeeds and proves the JSON request body is preserved for AccountController.
		mvc.perform(post("/api/auth/login")
				.with(remoteAddr("10.50.1.2"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"password123\"}".formatted(email)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.accessToken").isNotEmpty());

		// 2nd login attempt from another IP consumes the remaining per-account token.
		mvc.perform(post("/api/auth/login")
				.with(remoteAddr("10.50.1.3"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"wrong-pw\"}".formatted(email.toUpperCase())))
			.andExpect(status().isUnauthorized());

		// 3rd login attempt from a third IP targeting the same normalized email is throttled with 429.
		String retryAfter = mvc.perform(post("/api/auth/login")
				.with(remoteAddr("10.50.1.4"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"  %s  \",\"password\":\"password123\"}".formatted(email)))
			.andExpect(status().isTooManyRequests())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(header().exists("Retry-After"))
			.andReturn().getResponse().getHeader("Retry-After");

		assertThat(Long.parseLong(retryAfter)).isGreaterThanOrEqualTo(1L);
	}

	@Test
	void percentEncodedAuthPathsCannotBypassRateLimit() throws Exception {
		String email = "encoded-" + UUID.randomUUID() + "@example.com";
		String body = "{\"email\":\"%s\",\"password\":\"wrong-pw\"}".formatted(email);
		List<String> encodedLoginPaths = List.of("/%61pi/auth/login", "/api/%61uth/login", "/api/auth/%6cogin");

		// First 2 attempts on encoded paths consume login:acct capacity (2), from distinct IPs.
		mvc.perform(post(URI.create(encodedLoginPaths.get(0)))
				.with(remoteAddr("10.50.4.1"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isUnauthorized());

		mvc.perform(post(URI.create(encodedLoginPaths.get(1)))
				.with(remoteAddr("10.50.4.2"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isUnauthorized());

		// All encoded variants targeting the same account or exhausting auth IP bucket must return 429.
		for (int i = 0; i < encodedLoginPaths.size(); i++) {
			mvc.perform(post(URI.create(encodedLoginPaths.get(i)))
					.with(remoteAddr("10.50.4." + (10 + i)))
					.contentType(MediaType.APPLICATION_JSON)
					.content(body))
				.andExpect(status().isTooManyRequests())
				.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(header().exists("Retry-After"));
		}

		// Also verify per-IP auth limit on encoded paths using distinct emails.
		String floodIp = "10.50.4.99";
		for (int i = 0; i < 3; i++) {
			mvc.perform(post(URI.create(encodedLoginPaths.get(i)))
					.with(remoteAddr(floodIp))
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"ip-encoded-%d-%s@example.com\",\"password\":\"wrong-pw\"}"
						.formatted(i, UUID.randomUUID())))
				.andExpect(status().isUnauthorized());
		}

		mvc.perform(post(URI.create("/%61pi/auth/login"))
				.with(remoteAddr(floodIp))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"ip-encoded-final-%s@example.com\",\"password\":\"wrong-pw\"}"
					.formatted(UUID.randomUUID())))
			.andExpect(status().isTooManyRequests())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(header().exists("Retry-After"));
	}

	@Test
	void oversizedLoginBodyIsRejectedFailClosedBeforeController() throws Exception {
		String email = "oversized-" + UUID.randomUUID() + "@example.com";
		mvc.perform(post("/api/auth/register")
				.with(remoteAddr("10.50.5.1"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"password123\",\"fullName\":\"Oversized\"}".formatted(email)))
			.andExpect(status().isCreated());

		String paddedBody = " ".repeat(16_385) + "{\"email\":\"%s\",\"password\":\"password123\"}".formatted(email);
		mvc.perform(post("/api/auth/login")
				.with(remoteAddr("10.50.5.2"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(paddedBody))
			.andExpect(status().isContentTooLarge())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(413));
	}

	@Test
	void passwordChangeEndpointUsesCredentialRateLimitBucket() throws Exception {
		String token = registerAndLogin("10.50.6.1");

		for (int i = 0; i < 2; i++) {
			mvc.perform(post("/api/me/password")
					.with(remoteAddr("10.50.6." + (10 + i)))
					.header("Authorization", "Bearer " + token)
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"currentPassword\":\"wrong-pw\",\"newPassword\":\"newCorrectHorse123\"}"))
				.andExpect(status().isUnauthorized());
		}

		mvc.perform(post("/api/me/password")
				.with(remoteAddr("10.50.6.99"))
				.header("Authorization", "Bearer " + token)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"currentPassword\":\"wrong-pw\",\"newPassword\":\"newCorrectHorse123\"}"))
			.andExpect(status().isTooManyRequests())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(header().exists("Retry-After"));

		mvc.perform(get("/api/me")
				.with(remoteAddr("10.50.6.99"))
				.header("Authorization", "Bearer " + token))
			.andExpect(status().isOk());
	}

	@Test
	void loginAndPasswordChangeRejectPasswordsOver72BytesWithMatchingPrefix() throws Exception {
		String email = "bcrypt72-" + UUID.randomUUID() + "@example.com";
		String password72 = "a".repeat(72);
		String overlongSamePrefix = password72 + "wrong";

		mvc.perform(post("/api/auth/register")
				.with(remoteAddr("10.50.7.1"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"Bcrypt72\"}"
					.formatted(email, password72)))
			.andExpect(status().isCreated());

		mvc.perform(post("/api/auth/login")
				.with(remoteAddr("10.50.7.2"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, overlongSamePrefix)))
			.andExpect(status().isUnauthorized());

		String loginBody = mvc.perform(post("/api/auth/login")
				.with(remoteAddr("10.50.7.3"))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password72)))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		String accessToken = JsonPath.read(loginBody, "$.accessToken");

		mvc.perform(post("/api/me/password")
				.with(remoteAddr("10.50.7.4"))
				.header("Authorization", "Bearer " + accessToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"currentPassword\":\"%s\",\"newPassword\":\"newCorrectHorse123\"}"
					.formatted(overlongSamePrefix)))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void xffSpoofingCannotBypassAntiHoardingPerIpHoldCap() throws Exception {
		UUID cinemaId = cinemas.create("S5 Cinema " + UUID.randomUUID(), "Address").id();
		Auditorium hall = auditoriums.create(cinemaId, "Hall", 1, 3, List.of(), List.of());
		UUID movieId = movies.create("S5 Film", "Synopsis", 90, "Drama", AgeRating.P,
			LocalDate.parse("2026-09-01"), "poster").id();
		UUID showtimeId = showtimes.create(movieId, hall.id(), Instant.now().plus(1, ChronoUnit.DAYS), 100_000).id();

		String customer1 = registerAndLogin("10.50.2.1");
		String customer2 = registerAndLogin("10.50.2.2");

		mvc.perform(post("/api/bookings")
				.with(remoteAddr("10.50.3.1"))
				.header("X-Forwarded-For", "198.51.100.10")
				.header("Authorization", "Bearer " + customer1)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"showtimeId\":\"%s\",\"seatIds\":[\"%s\"]}"
					.formatted(showtimeId, hall.seats().get(0).id())))
			.andExpect(status().isCreated());

		mvc.perform(post("/api/bookings")
				.with(remoteAddr("10.50.3.1"))
				.header("X-Forwarded-For", "198.51.100.11")
				.header("Authorization", "Bearer " + customer2)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"showtimeId\":\"%s\",\"seatIds\":[\"%s\"]}"
					.formatted(showtimeId, hall.seats().get(1).id())))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail", containsString("maximum concurrent active holds")));
	}

	private String registerAndLogin(String clientIp) throws Exception {
		String email = "s5-" + UUID.randomUUID() + "@example.com";
		mvc.perform(post("/api/auth/register")
				.with(remoteAddr(clientIp))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"password123\",\"fullName\":\"Customer\"}".formatted(email)))
			.andExpect(status().isCreated());
		String body = mvc.perform(post("/api/auth/login")
				.with(remoteAddr(clientIp))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"password123\"}".formatted(email)))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.accessToken");
	}

	private static RequestPostProcessor remoteAddr(String ip) {
		return request -> {
			request.setRemoteAddr(ip);
			return request;
		};
	}
}
