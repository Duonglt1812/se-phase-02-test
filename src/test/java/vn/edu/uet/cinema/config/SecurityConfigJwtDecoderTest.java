package vn.edu.uet.cinema.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import vn.edu.uet.cinema.business.account.InMemoryTokenBlacklist;

/**
 * Verifies that zero clock skew prevents logged-out tokens from being resurrected during [exp, exp + 60s] (S2).
 * Also verifies WSTG-ATHN / API2: JWT decoder rejects tampered, re-signed, differently-keyed, and unsigned tokens.
 */
class SecurityConfigJwtDecoderTest {

	@Test
	void loggedOutTokenCannotResurrectAtExpPlus30Seconds() {
		Instant issuedAt = Instant.parse("2026-11-26T10:00:00Z");
		Instant expiresAt = issuedAt.plus(Duration.ofMinutes(15));
		MutableClock clock = new MutableClock(issuedAt);

		SecurityConfig security = new SecurityConfig();
		SecretKey key = security.jwtKey("s2-clock-skew-test-secret-with-at-least-32-bytes");
		JwtEncoder encoder = security.jwtEncoder(key);
		InMemoryTokenBlacklist blacklist = new InMemoryTokenBlacklist(100, clock);
		JwtDecoder decoder = security.jwtDecoder(key, blacklist, clock);

		JwtClaimsSet claims = JwtClaimsSet.builder()
			.id(UUID.randomUUID().toString())
			.subject(UUID.randomUUID().toString())
			.issuedAt(issuedAt)
			.expiresAt(expiresAt)
			.claim(SecurityConfig.ROLES_CLAIM, List.of("CUSTOMER"))
			.build();
		String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();

		// 1. Valid before logout (and warms the decoder cache).
		Jwt decoded = decoder.decode(token);
		assertThat(decoded.getId()).isEqualTo(claims.getId());

		// 2. Logout blacklists the token; immediate rejection while unexpired.
		clock.set(issuedAt.plus(Duration.ofMinutes(1)));
		blacklist.revoke(SecurityConfig.tokenKey(decoded), decoded.getExpiresAt());
		assertThatThrownBy(() -> decoder.decode(token))
			.isInstanceOf(JwtException.class);

		// 3. At exp + 30s (within Nimbus's default 60s clock skew), blacklist entry is expired,
		//    yet the token MUST remain rejected rather than resurrecting.
		clock.set(expiresAt.plusSeconds(30));
		assertThat(blacklist.isRevoked(SecurityConfig.tokenKey(decoded), clock.instant())).isFalse();
		assertThatThrownBy(() -> decoder.decode(token))
			.isInstanceOf(JwtException.class);
	}

	@Test
	void boundedCacheEvictsWithoutClearingAllEntriesAndHonorsRevocation() {
		Instant issuedAt = Instant.parse("2026-11-26T10:00:00Z");
		Instant expiresAt = issuedAt.plus(Duration.ofMinutes(15));
		MutableClock clock = new MutableClock(issuedAt);

		SecurityConfig security = new SecurityConfig();
		SecretKey key = security.jwtKey("s5-jwt-cache-test-secret-with-at-least-32-bytes");
		JwtEncoder encoder = security.jwtEncoder(key);
		InMemoryTokenBlacklist blacklist = new InMemoryTokenBlacklist(100, clock);
		JwtDecoder decoder = security.jwtDecoder(key, blacklist, clock, 3, Duration.ofMinutes(5));

		String t1 = encodeToken(encoder, issuedAt, expiresAt);
		String t2 = encodeToken(encoder, issuedAt, expiresAt);
		String t3 = encodeToken(encoder, issuedAt, expiresAt);
		String t4 = encodeToken(encoder, issuedAt, expiresAt);

		Jwt j1 = decoder.decode(t1);
		Jwt j2 = decoder.decode(t2);
		Jwt j3 = decoder.decode(t3);
		// Touch t1 so t2 is least-recently-used before inserting t4.
		assertThat(decoder.decode(t1).getId()).isEqualTo(j1.getId());
		Jwt j4 = decoder.decode(t4);

		// Remaining entries stay decodable and S2 revocation remains enforced across cache eviction.
		assertThat(decoder.decode(t1).getId()).isEqualTo(j1.getId());
		assertThat(decoder.decode(t3).getId()).isEqualTo(j3.getId());
		assertThat(decoder.decode(t4).getId()).isEqualTo(j4.getId());

		blacklist.revoke(SecurityConfig.tokenKey(j2), expiresAt);
		blacklist.revoke(SecurityConfig.tokenKey(j4), expiresAt);
		assertThatThrownBy(() -> decoder.decode(t2)).isInstanceOf(JwtException.class);
		assertThatThrownBy(() -> decoder.decode(t4)).isInstanceOf(JwtException.class);

		// Advancing beyond TTL does not break valid unrevoked tokens (re-decoded via delegate).
		clock.set(issuedAt.plus(Duration.ofMinutes(6)));
		assertThat(decoder.decode(t1).getId()).isEqualTo(j1.getId());
		assertThat(decoder.decode(t3).getId()).isEqualTo(j3.getId());
	}

	@Test
	void fastBearerTokenResolverMatchesRfc6750Grammar() {
		BearerTokenResolver resolver = SecurityConfig.fastBearerTokenResolver();

		MockHttpServletRequest missing = new MockHttpServletRequest();
		assertThat(resolver.resolve(missing)).isNull();

		MockHttpServletRequest basic = new MockHttpServletRequest();
		basic.addHeader(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz");
		assertThat(resolver.resolve(basic)).isNull();

		MockHttpServletRequest valid = new MockHttpServletRequest();
		valid.addHeader(HttpHeaders.AUTHORIZATION, "bearer abc-DEF_123.~+/==");
		assertThat(resolver.resolve(valid)).isEqualTo("abc-DEF_123.~+/==");

		for (String bad : List.of("Bearer", "Bearer ", "Bearer   ", "Bearer bad token", "Bearer a=b")) {
			MockHttpServletRequest malformed = new MockHttpServletRequest();
			malformed.addHeader(HttpHeaders.AUTHORIZATION, bad);
			assertThatThrownBy(() -> resolver.resolve(malformed))
				.isInstanceOf(OAuth2AuthenticationException.class);
		}
	}

	@Test
	void cachedAuthenticationEnforcesImmediateRevocationAndExactExpiration() {
		Instant issuedAt = Instant.parse("2026-11-26T10:00:00Z");
		Instant expiresAt = issuedAt.plus(Duration.ofSeconds(30));
		MutableClock clock = new MutableClock(issuedAt);

		SecurityConfig security = new SecurityConfig();
		SecretKey key = security.jwtKey("p16-cached-auth-secret-with-at-least-32-bytes");
		JwtEncoder encoder = security.jwtEncoder(key);
		InMemoryTokenBlacklist blacklist = new InMemoryTokenBlacklist(100, clock);
		JwtDecoder decoder = security.jwtDecoder(key, blacklist, clock, 16, Duration.ofMinutes(5));
		AuthenticationManager authManager = SecurityConfig.cachedJwtAuthenticationManager(decoder);

		UUID userId = UUID.randomUUID();
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.id(UUID.randomUUID().toString())
			.subject(userId.toString())
			.issuedAt(issuedAt)
			.expiresAt(expiresAt)
			.claim(SecurityConfig.ROLES_CLAIM, List.of("CUSTOMER"))
			.build();
		String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();

		// Empty blacklist fast path caches immutable token with precomputed subjectId and authority.
		Authentication first = authManager.authenticate(new BearerTokenAuthenticationToken(token));
		Authentication second = authManager.authenticate(new BearerTokenAuthenticationToken(token));
		assertThat(first).isSameAs(second);
		assertThat(first).isInstanceOf(SecurityConfig.CachedJwtAuthenticationToken.class);
		assertThat(((SecurityConfig.CachedJwtAuthenticationToken) first).subjectId()).isEqualTo(userId);
		assertThat(first.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_CUSTOMER");
		((SecurityConfig.CachedJwtAuthenticationToken) first).setDetails("ignored");
		assertThat(first.getDetails()).isNull();

		// Transition from empty blacklist -> non-empty immediately rejects a cached valid token.
		Jwt decoded = decoder.decode(token);
		blacklist.revoke(SecurityConfig.tokenKey(decoded), expiresAt);
		assertThatThrownBy(() -> authManager.authenticate(new BearerTokenAuthenticationToken(token)))
			.isInstanceOf(InvalidBearerTokenException.class);

		// Separate token hits empty/non-empty exact-millisecond boundary without clock-skew resurrection.
		String secondToken = encodeToken(encoder, issuedAt, expiresAt);
		assertThat(authManager.authenticate(new BearerTokenAuthenticationToken(secondToken)).isAuthenticated()).isTrue();
		clock.set(expiresAt.minusMillis(1));
		assertThat(authManager.authenticate(new BearerTokenAuthenticationToken(secondToken)).isAuthenticated()).isTrue();
		clock.set(expiresAt.plusMillis(1));
		assertThatThrownBy(() -> decoder.decode(secondToken)).isInstanceOf(BadJwtException.class);
	}

	@Test
	void rejectsTamperedPayloadTamperedSignatureWrongKeyAndAlgNone() {
		Instant issuedAt = Instant.parse("2026-11-26T10:00:00Z");
		Instant expiresAt = issuedAt.plus(Duration.ofMinutes(15));
		Clock clock = Clock.fixed(issuedAt.plusSeconds(30), ZoneOffset.UTC);

		SecurityConfig security = new SecurityConfig();
		SecretKey key = security.jwtKey("wstg-athn-primary-secret-at-least-32-bytes");
		SecretKey wrongKey = security.jwtKey("wstg-athn-wrong-key-secret-least-32-bytes");
		JwtEncoder encoder = security.jwtEncoder(key);
		JwtEncoder wrongEncoder = security.jwtEncoder(wrongKey);
		InMemoryTokenBlacklist blacklist = new InMemoryTokenBlacklist(100, clock);
		JwtDecoder decoder = security.jwtDecoder(key, blacklist, clock);

		String validToken = encodeToken(encoder, issuedAt, expiresAt);
		String[] parts = validToken.split("\\.");
		assertThat(parts).hasSize(3);

		// 1. Tampered payload (escalate CUSTOMER -> ADMIN without re-signing).
		String escalatedPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
			("{\"sub\":\"" + UUID.randomUUID() + "\",\"roles\":[\"ADMIN\"],\"iat\":" + issuedAt.getEpochSecond()
				+ ",\"exp\":" + expiresAt.getEpochSecond() + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		String tamperedPayloadToken = parts[0] + "." + escalatedPayload + "." + parts[2];
		assertThatThrownBy(() -> decoder.decode(tamperedPayloadToken)).isInstanceOf(JwtException.class);

		// 2. Tampered signature (modify first char so actual HMAC bits change, not Base64Url trailing padding bits).
		String sig = parts[2];
		char first = sig.charAt(0);
		String tamperedSig = (first == 'A' ? 'B' : 'A') + sig.substring(1);
		String tamperedSigToken = parts[0] + "." + parts[1] + "." + tamperedSig;
		assertThatThrownBy(() -> decoder.decode(tamperedSigToken)).isInstanceOf(JwtException.class);

		// 3. Signed with a different secret key.
		String wrongKeyToken = encodeToken(wrongEncoder, issuedAt, expiresAt);
		assertThatThrownBy(() -> decoder.decode(wrongKeyToken)).isInstanceOf(JwtException.class);

		// 4. Unsigned alg=none token.
		String noneHeader = java.util.Base64.getUrlEncoder().withoutPadding()
			.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
		String algNoneToken = noneHeader + "." + parts[1] + ".";
		assertThatThrownBy(() -> decoder.decode(algNoneToken)).isInstanceOf(JwtException.class);
	}

	private static String encodeToken(JwtEncoder encoder, Instant issuedAt, Instant expiresAt) {
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.id(UUID.randomUUID().toString())
			.subject(UUID.randomUUID().toString())
			.issuedAt(issuedAt)
			.expiresAt(expiresAt)
			.claim(SecurityConfig.ROLES_CLAIM, List.of("CUSTOMER"))
			.build();
		return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();
	}

	private static final class MutableClock extends Clock {

		private Instant current;

		MutableClock(Instant current) {
			this.current = current;
		}

		void set(Instant instant) {
			this.current = instant;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return current;
		}
	}
}
