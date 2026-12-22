package vn.edu.uet.cinema.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import vn.edu.uet.cinema.business.auditorium.Auditorium;

/**
 * WSTG-aligned Security Matrix End-to-End Test Suite.
 * Covers WSTG-ATHZ (API5 Full Route x Role Matrix & API3 Mass Assignment)
 * and WSTG-INPV (HTTP Method Tampering).
 */
class WstgSecurityMatrixE2ETest extends E2ETestBase {

	private static final String MOVIE_BODY =
		"{\"title\":\"Test Movie\",\"synopsis\":\"Synopsis\",\"durationMinutes\":120,"
			+ "\"genre\":\"Action\",\"ageRating\":\"P\",\"releaseDate\":\"2026-10-01\",\"posterUrl\":\"https://example.com/p.jpg\"}";
	private static final String CINEMA_BODY = "{\"name\":\"Test Cinema\",\"address\":\"Test St\"}";
	private static final String AUDITORIUM_BODY = "{\"name\":\"Test Hall\",\"rows\":2,\"seatsPerRow\":5}";
	private static final String ADMIN_ACCOUNT_BODY =
		"{\"email\":\"extra-admin@example.com\",\"password\":\"password123\",\"fullName\":\"Extra Admin\"}";

	@Test
	@DisplayName("WSTG-ATHZ API5: Full Route x Role Matrix across Anonymous, Customer, and Admin")
	void testFullRouteRoleMatrix() throws Exception {
		Auditorium hall = createAuditorium(2, 2);
		UUID showtimeId = createShowtime(hall, 100_000);
		UUID randomId = UUID.randomUUID();
		String showtimeBody = "{\"movieId\":\"%s\",\"auditoriumId\":\"%s\",\"startsAt\":\"2026-10-01T10:00:00Z\",\"basePrice\":100000}"
			.formatted(randomId, randomId);
		String customerToken = createCustomerToken();
		String adminToken = getAdminToken();

		// 0. Public endpoints -> 200 OK even when anonymous
		mvc.perform(get("/api/movies")).andExpect(status().isOk());
		mvc.perform(get("/api/cinemas")).andExpect(status().isOk());
		mvc.perform(get("/api/showtimes").param("date", "2026-10-01")).andExpect(status().isOk());
		mvc.perform(get("/api/showtimes/{id}", showtimeId)).andExpect(status().isOk());
		mvc.perform(get("/api/showtimes/{id}/seats", showtimeId)).andExpect(status().isOk());
		mvc.perform(get("/actuator/health")).andExpect(status().isOk());

		// 1. Anonymous -> 401 Unauthorized on every non-public route
		mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/me/password").contentType(MediaType.APPLICATION_JSON)
			.content("{\"currentPassword\":\"password123\",\"newPassword\":\"newpass123\"}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/api/auth/logout")).andExpect(status().isUnauthorized());

		mvc.perform(get("/api/bookings")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
			.content(bookingJson(showtimeId, hall.seats().get(0).id()))).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/bookings/{id}", randomId)).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/bookings/{id}/payment", randomId)).andExpect(status().isUnauthorized());
		mvc.perform(delete("/api/bookings/{id}", randomId)).andExpect(status().isUnauthorized());

		mvc.perform(post("/api/movies").contentType(MediaType.APPLICATION_JSON).content(MOVIE_BODY))
			.andExpect(status().isUnauthorized());
		mvc.perform(put("/api/movies/{id}", randomId).contentType(MediaType.APPLICATION_JSON).content(MOVIE_BODY))
			.andExpect(status().isUnauthorized());
		mvc.perform(delete("/api/movies/{id}", randomId)).andExpect(status().isUnauthorized());

		mvc.perform(post("/api/cinemas").contentType(MediaType.APPLICATION_JSON).content(CINEMA_BODY))
			.andExpect(status().isUnauthorized());
		mvc.perform(put("/api/cinemas/{id}", randomId).contentType(MediaType.APPLICATION_JSON).content(CINEMA_BODY))
			.andExpect(status().isUnauthorized());
		mvc.perform(delete("/api/cinemas/{id}", randomId)).andExpect(status().isUnauthorized());

		mvc.perform(post("/api/cinemas/{id}/auditoriums", randomId).contentType(MediaType.APPLICATION_JSON).content(AUDITORIUM_BODY))
			.andExpect(status().isUnauthorized());
		mvc.perform(delete("/api/auditoriums/{id}", randomId)).andExpect(status().isUnauthorized());

		mvc.perform(post("/api/showtimes").contentType(MediaType.APPLICATION_JSON).content(showtimeBody))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/api/showtimes/{id}/cancellation", showtimeId).contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\":\"EQUIPMENT_FAILURE\"}")).andExpect(status().isUnauthorized());
		mvc.perform(delete("/api/showtimes/{id}", showtimeId)).andExpect(status().isUnauthorized());

		mvc.perform(get("/api/admin/accounts")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/admin/accounts").contentType(MediaType.APPLICATION_JSON).content(ADMIN_ACCOUNT_BODY))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/admin/audit-logs")).andExpect(status().isUnauthorized());
		mvc.perform(get("/actuator")).andExpect(status().isUnauthorized());
		mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());

		// 2. Customer -> 200 OK on own routes, 403 Forbidden on every Admin & Actuator route
		mvc.perform(get("/api/me").header("Authorization", "Bearer " + customerToken)).andExpect(status().isOk());
		mvc.perform(get("/api/bookings").header("Authorization", "Bearer " + customerToken)).andExpect(status().isOk());

		mvc.perform(post("/api/movies").header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content(MOVIE_BODY)).andExpect(status().isForbidden());
		mvc.perform(put("/api/movies/{id}", randomId).header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content(MOVIE_BODY)).andExpect(status().isForbidden());
		mvc.perform(delete("/api/movies/{id}", randomId).header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());

		mvc.perform(post("/api/cinemas").header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content(CINEMA_BODY)).andExpect(status().isForbidden());
		mvc.perform(put("/api/cinemas/{id}", randomId).header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content(CINEMA_BODY)).andExpect(status().isForbidden());
		mvc.perform(delete("/api/cinemas/{id}", randomId).header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());

		mvc.perform(post("/api/cinemas/{id}/auditoriums", randomId).header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content(AUDITORIUM_BODY)).andExpect(status().isForbidden());
		mvc.perform(delete("/api/auditoriums/{id}", randomId).header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());

		mvc.perform(post("/api/showtimes").header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content(showtimeBody)).andExpect(status().isForbidden());
		mvc.perform(post("/api/showtimes/{id}/cancellation", showtimeId).header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"EQUIPMENT_FAILURE\"}"))
			.andExpect(status().isForbidden());
		mvc.perform(delete("/api/showtimes/{id}", showtimeId).header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());

		mvc.perform(get("/api/admin/accounts").header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());
		mvc.perform(post("/api/admin/accounts").header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content(ADMIN_ACCOUNT_BODY)).andExpect(status().isForbidden());
		mvc.perform(get("/api/admin/audit-logs").header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());
		mvc.perform(get("/actuator").header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());
		mvc.perform(get("/actuator/metrics").header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden());

		// 3. Admin -> 200 OK on Admin/Actuator routes, 403 Forbidden on every Customer-only /api/bookings/** route
		mvc.perform(get("/api/admin/accounts").header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk());
		mvc.perform(get("/api/admin/audit-logs").header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk());
		mvc.perform(get("/actuator").header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk());
		mvc.perform(get("/actuator/metrics").header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk());

		mvc.perform(get("/api/bookings").header("Authorization", "Bearer " + adminToken))
			.andExpect(status().isForbidden());
		mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + adminToken)
			.contentType(MediaType.APPLICATION_JSON).content(bookingJson(showtimeId, hall.seats().get(0).id())))
			.andExpect(status().isForbidden());
		mvc.perform(get("/api/bookings/{id}", randomId).header("Authorization", "Bearer " + adminToken))
			.andExpect(status().isForbidden());
		mvc.perform(post("/api/bookings/{id}/payment", randomId).header("Authorization", "Bearer " + adminToken))
			.andExpect(status().isForbidden());
		mvc.perform(delete("/api/bookings/{id}", randomId).header("Authorization", "Bearer " + adminToken))
			.andExpect(status().isForbidden());
	}

	@Test
	@DisplayName("WSTG-ATHZ API3: Mass Assignment - registering with ADMIN role cannot escalate privileges")
	void testMassAssignmentRoleInjection() throws Exception {
		String email = "massassign-" + UUID.randomUUID() + "@example.com";
		String password = "password123";
		String body = ("{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"Mass Assign\","
			+ "\"role\":\"ADMIN\",\"roles\":[\"ADMIN\"]}").formatted(email, password);

		int registerStatus = mvc.perform(post("/api/auth/register")
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andReturn().getResponse().getStatus();

		if (registerStatus == 400 || registerStatus == 422) {
			return;
		}
		assertThat(registerStatus).isEqualTo(201);

		String loginResponse = mvc.perform(post("/api/auth/login")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		String accessToken = JsonPath.read(loginResponse, "$.accessToken");

		mvc.perform(get("/api/me").header("Authorization", "Bearer " + accessToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.role").value("CUSTOMER"));

		mvc.perform(get("/api/admin/accounts").header("Authorization", "Bearer " + accessToken))
			.andExpect(status().isForbidden());
	}

	@Test
	@DisplayName("WSTG-INPV: HTTP Method Tampering returns 4xx, never 5xx")
	void testMethodTamperingReturnsClientErrorNotServerError() throws Exception {
		String customerToken = createCustomerToken();
		UUID randomId = UUID.randomUUID();

		mvc.perform(patch("/api/movies").contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Tampered\"}"))
			.andExpect(status().is4xxClientError());
		mvc.perform(patch("/api/movies/{id}", randomId).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Tampered\"}"))
			.andExpect(status().is4xxClientError());
		mvc.perform(patch("/api/bookings").header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().is4xxClientError());
		mvc.perform(patch("/api/bookings/{id}", randomId).header("Authorization", "Bearer " + customerToken)
			.contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().is4xxClientError());
	}

	@Test
	@DisplayName("WSTG-SESS API2: Concurrent refresh-token rotation allows at most one success and revokes replay family")
	void testConcurrentRefreshTokenRotationAllowsAtMostOneSuccessAndRevokesFamily() throws Exception {
		String email = "race-refresh-" + UUID.randomUUID() + "@example.com";
		String password = "password123";
		mvc.perform(post("/api/auth/register")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"Race User\"}".formatted(email, password)))
			.andExpect(status().isCreated());

		String loginJson = mvc.perform(post("/api/auth/login")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		String initialRefresh = JsonPath.read(loginJson, "$.refreshToken");

		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			Callable<MvcResult> refreshCall = () -> {
				ready.countDown();
				start.await();
				return mvc.perform(post("/api/auth/refresh")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"refreshToken\":\"%s\"}".formatted(initialRefresh)))
					.andReturn();
			};
			Future<MvcResult> f1 = pool.submit(refreshCall);
			Future<MvcResult> f2 = pool.submit(refreshCall);
			ready.await();
			start.countDown();

			List<Integer> statuses = List.of(f1.get().getResponse().getStatus(), f2.get().getResponse().getStatus());
			long okCount = statuses.stream().filter(s -> s == 200).count();
			long rejectedCount = statuses.stream().filter(s -> s == 401 || s == 409).count();

			assertThat(okCount).isLessThanOrEqualTo(1L);
			assertThat(okCount + rejectedCount).isEqualTo(2L);
		}

		// Replaying the initial refresh token afterwards must always fail with 401.
		mvc.perform(post("/api/auth/refresh")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"refreshToken\":\"%s\"}".formatted(initialRefresh)))
			.andExpect(status().isUnauthorized());
	}

	@Test
	@DisplayName("WSTG-CONF API8: CORS preflight must not reflect arbitrary untrusted origins or allow credentials")
	void testCorsPreflightDoesNotReflectArbitraryOrigin() throws Exception {
		String evilOrigin = "https://evil-attacker.example.com";
		for (String path : List.of("/api/movies", "/api/bookings", "/api/auth/login")) {
			MvcResult result = mvc.perform(options(path)
					.header("Origin", evilOrigin)
					.header("Access-Control-Request-Method", "POST")
					.header("Access-Control-Request-Headers", "Authorization, Content-Type"))
				.andReturn();

			assertThat(result.getResponse().getStatus()).isLessThan(500);
			String allowOrigin = result.getResponse().getHeader("Access-Control-Allow-Origin");
			String allowCreds = result.getResponse().getHeader("Access-Control-Allow-Credentials");
			assertThat(allowOrigin).isNotEqualTo(evilOrigin);
			assertThat(allowOrigin).isNotEqualTo("*");
			assertThat(allowCreds).isNotEqualToIgnoringCase("true");
		}
	}

	@Test
	@DisplayName("WSTG-INPV API8: SQLi, XSS, and Path Traversal negative probes are safely rejected without 5xx or stack traces")
	void testInjectionAndPathTraversalProbesAreRejectedSafely() throws Exception {
		String customerToken = createCustomerToken();
		List<String> sqliAndTraversalPaths = List.of(
			"/api/movies/1'%20OR%20'1'='1",
			"/api/showtimes/1;DROP%20TABLE%20booking;--",
			"/api/movies/..%2F..%2Fetc%2Fpasswd",
			"/actuator/..%2F..%2Fetc%2Fpasswd"
		);

		for (String path : sqliAndTraversalPaths) {
			MvcResult res = mvc.perform(get(path).header("Authorization", "Bearer " + customerToken)).andReturn();
			assertThat(res.getResponse().getStatus()).isBetween(400, 499);
			String body = res.getResponse().getContentAsString();
			assertThat(body).doesNotContain("PSQLException", "Hibernate", "Exception", "root:x:");
		}

		// XSS payload in JSON string must be served with application/json + nosniff (never text/html)
		String xssEmail = "xss-" + UUID.randomUUID() + "@example.com";
		MvcResult reg = mvc.perform(post("/api/auth/register")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"password123\",\"fullName\":\"<script>alert(1)</script>\"}".formatted(xssEmail)))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"))
			.andReturn();
		assertThat(reg.getResponse().getStatus()).isIn(201, 400);
		assertThat(reg.getResponse().getContentType()).doesNotContain("text/html");
	}

	@Test
	@DisplayName("WSTG-ATHZ API3: Mass Assignment on PUT /api/cinemas/{id} cannot overwrite immutable id or inject admin fields")
	void testMassAssignmentOnPutCinemaIgnoresUnknownFields() throws Exception {
		String adminToken = getAdminToken();
		String createBody = mvc.perform(post("/api/cinemas")
				.header("Authorization", "Bearer " + adminToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Original Cinema\",\"address\":\"100 Main St\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		String cinemaId = JsonPath.read(createBody, "$.id");

		UUID forgedId = UUID.fromString("00000000-0000-0000-0000-000000000001");
		MvcResult putRes = mvc.perform(put("/api/cinemas/{id}", cinemaId)
				.header("Authorization", "Bearer " + adminToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content(("{\"id\":\"%s\",\"name\":\"Updated Cinema\",\"address\":\"200 Main St\","
					+ "\"role\":\"ADMIN\",\"deleted\":true}").formatted(forgedId)))
			.andReturn();

		int status = putRes.getResponse().getStatus();
		assertThat(status).isIn(200, 400, 422);
		if (status == 200) {
			String returnedId = JsonPath.read(putRes.getResponse().getContentAsString(), "$.id");
			assertThat(returnedId).isEqualTo(cinemaId);
		}
	}
}
