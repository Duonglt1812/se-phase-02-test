package vn.edu.uet.cinema.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import vn.edu.uet.cinema.business.account.Account;
import vn.edu.uet.cinema.business.account.AccountRepository;
import vn.edu.uet.cinema.business.account.AccountService;
import vn.edu.uet.cinema.business.account.PasswordHasher;
import vn.edu.uet.cinema.business.account.RefreshTokenService;
import vn.edu.uet.cinema.business.account.Role;

/**
 * Verifies the optimized /api/me hot path preserves strict security headers, revocation, trace headers, and JSON contract
 * without needing Docker/Testcontainers.
 */
@SpringBootTest(classes = AccountMeHotPathTest.TestApp.class, properties = {
	"app.jwt.secret=p16-hotpath-test-secret-with-at-least-32-bytes",
	"app.rate-limit.enabled=false",
	"app.swagger.enabled=false",
	"management.tracing.sampling.probability=1.0"
})
@AutoConfigureMockMvc
class AccountMeHotPathTest {

	@Autowired MockMvc mvc;
	@Autowired JwtEncoder jwtEncoder;
	@MockitoBean AccountRepository accountRepository;
	@MockitoBean RefreshTokenService refreshTokenService;

	@Test
	void cachesAccountAndSerializedResponseWhilePreservingSecurityAndTraceHeaders() throws Exception {
		UUID userId = UUID.randomUUID();
		Account account = new Account(userId, "hotpath-" + userId + "@example.com", "hashed", "Hot Path User", Role.CUSTOMER);
		when(accountRepository.findById(userId)).thenReturn(Optional.of(account));
		String token = issueToken(userId, Role.CUSTOMER);

		for (int i = 0; i < 2; i++) {
			MvcResult result = mvc.perform(get("/api/me").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Type", MediaType.APPLICATION_JSON_VALUE))
				.andExpect(header().string("X-Content-Type-Options", "nosniff"))
				.andExpect(header().string("X-Frame-Options", "DENY"))
				.andExpect(header().string("X-XSS-Protection", "0"))
				.andExpect(header().string("Strict-Transport-Security", "max-age=31536000 ; includeSubDomains"))
				.andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
				.andExpect(header().string("Permissions-Policy", "camera=(), microphone=(), geolocation=()"))
				.andExpect(header().string("Cross-Origin-Embedder-Policy", "require-corp"))
				.andExpect(header().string("Cross-Origin-Opener-Policy", "same-origin"))
				.andExpect(header().string("Cross-Origin-Resource-Policy", "same-origin"))
				.andExpect(header().string("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'"))
				.andExpect(header().string("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate"))
				.andExpect(jsonPath("$.id").value(userId.toString()))
				.andExpect(jsonPath("$.email").value(account.email()))
				.andExpect(jsonPath("$.fullName").value("Hot Path User"))
				.andExpect(jsonPath("$.role").value("CUSTOMER"))
				.andExpect(jsonPath("$.passwordHash").doesNotExist())
				.andReturn();

			assertThat(result.getResponse().getHeader(TraceResponseHeaderFilter.TRACE_ID_HEADER))
				.isNotBlank().matches("[0-9a-f]{16,32}");
			assertThat(result.getResponse().getHeader(TraceResponseHeaderFilter.SPAN_ID_HEADER))
				.isNotBlank().matches("[0-9a-f]{16}");
		}

		// Both calls must share the in-memory AccountService cache without a second repository lookup.
		verify(accountRepository, times(1)).findById(userId);

		// Unsupported Accept media type returns 406 Not Acceptable.
		mvc.perform(get("/api/me").header("Authorization", "Bearer " + token)
				.accept(MediaType.APPLICATION_XML))
			.andExpect(status().isNotAcceptable());

		// Logging out revokes the previously cached JWT immediately.
		mvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
			.andExpect(status().isNoContent());

		MvcResult revoked = mvc.perform(get("/api/me").header("Authorization", "Bearer " + token))
			.andExpect(status().isUnauthorized())
			.andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
			.andExpect(header().exists("WWW-Authenticate"))
			.andReturn();
		assertThat(revoked.getResponse().getHeader("WWW-Authenticate")).contains("Bearer");
		assertThat((Number) JsonPath.read(revoked.getResponse().getContentAsString(), "$.status")).isEqualTo(401);
	}

	@Test
	void returns404ForMissingAccountAnd403ForAdminEndpoint() throws Exception {
		UUID missingId = UUID.randomUUID();
		when(accountRepository.findById(missingId)).thenReturn(Optional.empty());
		String customerToken = issueToken(missingId, Role.CUSTOMER);

		mvc.perform(get("/api/me").header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isNotFound())
			.andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE));

		mvc.perform(get("/api/admin/audit-logs").header("Authorization", "Bearer " + customerToken))
			.andExpect(status().isForbidden())
			.andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE));

		mvc.perform(get("/api/me").header("Authorization", "Bearer bad token"))
			.andExpect(status().isUnauthorized())
			.andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"));
	}

	@Test
	void deniedDocsEndpointsReturn401WhenUnauthenticatedAnd403WhenAuthenticated() throws Exception {
		for (String path : List.of("/swagger-ui.html", "/v3/api-docs")) {
			mvc.perform(get(path))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
				.andExpect(header().exists("WWW-Authenticate"));
		}

		String customerToken = issueToken(UUID.randomUUID(), Role.CUSTOMER);
		for (String path : List.of("/swagger-ui.html", "/v3/api-docs")) {
			mvc.perform(get(path).header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isForbidden())
				.andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE));
		}
	}

	private String issueToken(UUID userId, Role role) {
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.id(UUID.randomUUID().toString())
			.subject(userId.toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(300))
			.claim(SecurityConfig.ROLES_CLAIM, List.of(role.name()))
			.claim(SecurityConfig.FAMILY_ID_CLAIM, UUID.randomUUID().toString())
			.build();
		return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableAutoConfiguration(excludeName = {
		"org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
		"org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
		"org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"
	})
	@ComponentScan(basePackages = "vn.edu.uet.cinema.api.account")
	@ComponentScan(basePackages = "vn.edu.uet.cinema.api", useDefaultFilters = false,
		includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
			pattern = "vn\\.edu\\.uet\\.cinema\\.api\\.ApiExceptionHandler"))
	@Import({ObservabilityConfig.class, SecurityConfig.class})
	static class TestApp {

		@Bean
		AccountService accountService(AccountRepository accountRepository, PasswordHasher passwordHasher) {
			return new AccountService(accountRepository, passwordHasher);
		}
	}
}
