package vn.edu.uet.cinema.config;

import static org.springframework.http.HttpMethod.GET;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.BearerTokenErrors;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.security.web.header.HeaderWriter;
import vn.edu.uet.cinema.business.account.InMemoryTokenBlacklist;
import vn.edu.uet.cinema.business.account.PasswordHasher;
import vn.edu.uet.cinema.business.account.TokenBlacklist;

/**
 * The only place that decides who may call what. Controllers never check authentication themselves:
 * Spring Security's filter chain validates the bearer JWT and applies these rules before any controller runs.
 */
@Configuration
public class SecurityConfig {

	/** Token claim holding the Account's roles, mapped to {@code ROLE_*} authorities. */
	public static final String ROLES_CLAIM = "roles";

	/** Token claim linking an access JWT to its refresh token family so logout without a body revokes the session. */
	public static final String FAMILY_ID_CLAIM = "familyId";

	static final int DEFAULT_JWT_CACHE_MAX_ENTRIES = 4096;
	static final Duration DEFAULT_JWT_CACHE_TTL = Duration.ofMinutes(15);
	static final String DEFAULT_CONTENT_SECURITY_POLICY = "default-src 'self'; frame-ancestors 'none'";
	static final String SWAGGER_UI_CONTENT_SECURITY_POLICY =
		"default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'";
	static final String PERMISSIONS_POLICY = "camera=(), microphone=(), geolocation=()";
	static final long HSTS_MAX_AGE_SECONDS = Duration.ofDays(365).toSeconds();
	static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

	private static final String[] CATALOGUE = {"/api/cinemas/**", "/api/auditoriums/**", "/api/movies/**",
		"/api/showtimes/**"};
	private static final String[] SWAGGER_UI_PATHS = {"/swagger-ui.html", "/swagger-ui/**"};
	private static final String[] API_DOCS_PATHS = {"/v3/api-docs/**", "/v3/api-docs.yaml"};

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, RateLimitingFilter rateLimitingFilter,
		JwtDecoder jwtDecoder,
		@Value("${app.swagger.enabled:true}") boolean swaggerEnabled,
		@Value("${springdoc.swagger-ui.enabled:true}") boolean swaggerUiEnabled,
		@Value("${springdoc.api-docs.enabled:true}") boolean apiDocsEnabled) throws Exception {
		AuthenticationEntryPoint unauthorized = problemJson(new BearerTokenAuthenticationEntryPoint());
		AccessDeniedHandler forbiddenDelegate = problemJson(new BearerTokenAccessDeniedHandler());
		AccessDeniedHandler forbidden = (request, response, ex) -> {
			if (SecurityContextHolder.getContext().getAuthentication() == null) {
				unauthorized.commence(request, response,
					new InsufficientAuthenticationException("Full authentication is required to access this resource", ex));
			} else {
				forbiddenDelegate.handle(request, response, ex);
			}
		};
		boolean swaggerUiActive = swaggerEnabled && swaggerUiEnabled;
		http
			.csrf(csrf -> csrf.disable())
			.logout(logout -> logout.disable())
			.requestCache(cache -> cache.disable())
			.anonymous(anonymous -> anonymous.disable())
			.securityContext(sc -> sc.securityContextRepository(new NullSecurityContextRepository()))
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.headers(headers -> headers
				.defaultsDisabled()
				.addHeaderWriter(securityHeadersWriter(swaggerUiActive)))
			.authorizeHttpRequests(auth -> {
				auth.requestMatchers(GET, "/api/me").authenticated()
					.requestMatchers(GET, "/api/showtimes/**").permitAll()
					.requestMatchers("/api/bookings/**").hasRole("CUSTOMER")
					.requestMatchers("/api/auth/register", "/api/auth/login", "/api/auth/refresh", "/error",
						"/actuator/health").permitAll();
				if (swaggerUiActive) {
					auth.requestMatchers(SWAGGER_UI_PATHS).permitAll();
				} else {
					auth.requestMatchers(SWAGGER_UI_PATHS).denyAll();
				}
				if (swaggerEnabled && apiDocsEnabled) {
					auth.requestMatchers(API_DOCS_PATHS).permitAll();
				} else {
					auth.requestMatchers(API_DOCS_PATHS).denyAll();
				}
				auth.requestMatchers(GET, CATALOGUE).permitAll()
					.requestMatchers(CATALOGUE).hasRole("ADMIN")
					.requestMatchers("/api/admin/**").hasRole("ADMIN")
					.requestMatchers("/actuator", "/actuator/**").hasRole("ADMIN")
					.anyRequest().authenticated();
			})
			.exceptionHandling(ex -> ex.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
			.oauth2ResourceServer(oauth -> oauth
				.bearerTokenResolver(fastBearerTokenResolver())
				.jwt(jwt -> jwt.authenticationManager(cachedJwtAuthenticationManager(jwtDecoder)))
				.authenticationEntryPoint(unauthorized)
				.accessDeniedHandler(forbidden));
		if (rateLimitingFilter.isEnabled()) {
			http.addFilterAfter(rateLimitingFilter, BearerTokenAuthenticationFilter.class);
		}
		return http.build();
	}

	/**
	 * Writes all S6 browser-defense and fallback cache headers in one pass to avoid per-request iteration across ten
	 * separate Spring Security {@link HeaderWriter} wrappers and matcher allocations.
	 */
	private static HeaderWriter securityHeadersWriter(boolean swaggerUiActive) {
		String hstsHeaderValue = "max-age=" + HSTS_MAX_AGE_SECONDS + " ; includeSubDomains";
		return (request, response) -> {
			response.setHeader("X-Content-Type-Options", "nosniff");
			response.setHeader("X-Frame-Options", "DENY");
			response.setHeader("X-XSS-Protection", "0");
			response.setHeader("Strict-Transport-Security", hstsHeaderValue);
			response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
			response.setHeader("Permissions-Policy", PERMISSIONS_POLICY);
			response.setHeader("Cross-Origin-Embedder-Policy", "require-corp");
			response.setHeader("Cross-Origin-Opener-Policy", "same-origin");
			response.setHeader("Cross-Origin-Resource-Policy", "same-origin");
			response.setHeader("Content-Security-Policy",
				swaggerUiActive && isSwaggerUiPath(request)
					? SWAGGER_UI_CONTENT_SECURITY_POLICY
					: DEFAULT_CONTENT_SECURITY_POLICY);
			if (!response.containsHeader(HttpHeaders.CACHE_CONTROL)
				&& !response.containsHeader(HttpHeaders.PRAGMA)
				&& !response.containsHeader(HttpHeaders.EXPIRES)) {
				response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, max-age=0, must-revalidate");
				response.setHeader(HttpHeaders.PRAGMA, "no-cache");
				response.setHeader(HttpHeaders.EXPIRES, "0");
			}
		};
	}

	private static boolean isSwaggerUiPath(HttpServletRequest request) {
		String uri = request.getRequestURI();
		if (uri == null) {
			return false;
		}
		String contextPath = request.getContextPath();
		if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
			uri = uri.substring(contextPath.length());
		}
		return "/swagger-ui.html".equals(uri) || "/swagger-ui".equals(uri) || uri.startsWith("/swagger-ui/");
	}

	@Bean
	RateLimitingFilter rateLimitingFilter(
		@Value("${app.rate-limit.enabled:true}") boolean enabled,
		@Value("${app.rate-limit.auth.capacity:60}") long authCapacity,
		@Value("${app.rate-limit.auth.refill-tokens:60}") long authRefillTokens,
		@Value("${app.rate-limit.auth.refill-duration-seconds:60}") long authDurationSeconds,
		@Value("${app.rate-limit.login.account.capacity:5}") long loginAccountCapacity,
		@Value("${app.rate-limit.login.account.refill-tokens:5}") long loginAccountRefillTokens,
		@Value("${app.rate-limit.login.account.refill-duration-seconds:60}") long loginAccountDurationSeconds,
		@Value("${app.rate-limit.api.capacity:3000}") long apiCapacity,
		@Value("${app.rate-limit.api.refill-tokens:3000}") long apiRefillTokens,
		@Value("${app.rate-limit.api.refill-duration-seconds:60}") long apiDurationSeconds,
		@Value("${app.rate-limit.max-buckets:20000}") int maxBuckets,
		@Value("${app.rate-limit.bucket-ttl-seconds:600}") long bucketTtlSeconds) {
		return new RateLimitingFilter(enabled, authCapacity, authRefillTokens, authDurationSeconds,
			loginAccountCapacity, loginAccountRefillTokens, loginAccountDurationSeconds,
			apiCapacity, apiRefillTokens, apiDurationSeconds, maxBuckets, bucketTtlSeconds);
	}

	@Bean
	FilterRegistrationBean<RateLimitingFilter> rateLimitingFilterRegistration(RateLimitingFilter filter) {
		FilterRegistrationBean<RateLimitingFilter> registration = new FilterRegistrationBean<>(filter);
		registration.setEnabled(false);
		return registration;
	}

	/** Allows QUERY alongside standard HTTP methods so Spring MVC returns 405 Method Not Allowed with Allow, while keeping TRACE/TRACK/CONNECT blocked. */
	@Bean
	HttpFirewall httpFirewall() {
		StrictHttpFirewall firewall = new StrictHttpFirewall();
		firewall.setAllowedHttpMethods(java.util.Set.of("DELETE", "GET", "HEAD", "OPTIONS", "PATCH", "POST", "PUT", "QUERY"));
		return firewall;
	}

	@Bean
	SecretKey jwtKey(@Value("${app.jwt.secret}") String secret) {
		byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
		if (bytes.length < 32) {
			throw new IllegalStateException("JWT_SECRET must be at least 32 bytes for HS256");
		}
		return new SecretKeySpec(bytes, "HmacSHA256");
	}

	@Bean
	JwtEncoder jwtEncoder(SecretKey jwtKey) {
		return new NimbusJwtEncoder(new ImmutableSecret<>(jwtKey));
	}

	@Bean
	TokenBlacklist tokenBlacklist() {
		return new InMemoryTokenBlacklist();
	}

	@Bean
	JwtDecoder jwtDecoder(SecretKey jwtKey, TokenBlacklist tokenBlacklist,
		@Value("${app.jwt.decoder-cache-max-entries:4096}") int maxCacheEntries,
		@Value("${app.jwt.decoder-cache-ttl:15m}") Duration cacheTtl) {
		return jwtDecoder(jwtKey, tokenBlacklist, Clock.systemUTC(), maxCacheEntries, cacheTtl);
	}

	JwtDecoder jwtDecoder(SecretKey jwtKey, TokenBlacklist tokenBlacklist, Clock clock) {
		return jwtDecoder(jwtKey, tokenBlacklist, clock, DEFAULT_JWT_CACHE_MAX_ENTRIES, DEFAULT_JWT_CACHE_TTL);
	}

	JwtDecoder jwtDecoder(SecretKey jwtKey, TokenBlacklist tokenBlacklist, Clock clock,
		int maxCacheEntries, Duration cacheTtl) {
		NimbusJwtDecoder delegate = NimbusJwtDecoder.withSecretKey(jwtKey).macAlgorithm(MacAlgorithm.HS256).build();
		// Disable Nimbus's default 60s clock skew so a logged-out JWT cannot be resurrected during [exp, exp + 60s].
		JwtTimestampValidator timestampValidator = new JwtTimestampValidator(Duration.ZERO);
		timestampValidator.setClock(clock);
		delegate.setJwtValidator(timestampValidator);
		return new CachedJwtDecoder(delegate, tokenBlacklist, clock, maxCacheEntries, cacheTtl);
	}

	static BearerTokenResolver fastBearerTokenResolver() {
		return new FastBearerTokenResolver();
	}

	public static UUID subjectId(Jwt jwt) {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication instanceof CachedJwtAuthenticationToken cached
			&& cached.getToken() == jwt
			&& cached.subjectId() != null) {
			return cached.subjectId();
		}
		return UUID.fromString(jwt.getSubject());
	}

	public static String tokenKey(Jwt jwt) {
		String id = jwt.getId();
		return id != null && !id.isBlank() ? id : jwt.getTokenValue();
	}

	@Bean
	PasswordHasher passwordHasher() {
		BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();
		return new PasswordHasher() {
			@Override
			public String hash(String rawPassword) {
				if (!isWithinBcryptByteLimit(rawPassword)) {
					throw new IllegalArgumentException("Password exceeds BCrypt 72-byte limit");
				}
				return bcrypt.encode(rawPassword);
			}

			@Override
			public boolean matches(String rawPassword, String hash) {
				boolean withinLimit = isWithinBcryptByteLimit(rawPassword);
				// Always run BCrypt once so >72-byte inputs stay constant-time with normal invalid credentials.
				boolean matched = bcrypt.matches(withinLimit ? rawPassword : "", hash);
				return withinLimit && matched;
			}
		};
	}

	private static boolean isWithinBcryptByteLimit(String rawPassword) {
		return rawPassword != null
			&& rawPassword.length() <= BCRYPT_MAX_PASSWORD_BYTES
			&& rawPassword.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_PASSWORD_BYTES;
	}

	/** Lets the bearer defaults set the status and WWW-Authenticate header, then adds an RFC 9457 body. */
	private static AuthenticationEntryPoint problemJson(AuthenticationEntryPoint delegate) {
		return (request, response, e) -> {
			delegate.commence(request, response, e);
			writeProblem(response);
		};
	}

	private static AccessDeniedHandler problemJson(AccessDeniedHandler delegate) {
		return (request, response, e) -> {
			delegate.handle(request, response, e);
			writeProblem(response);
		};
	}

	private static void writeProblem(HttpServletResponse response) throws IOException {
		HttpStatus status = HttpStatus.valueOf(response.getStatus());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"%s\",\"status\":%d}"
			.formatted(status.getReasonPhrase(), status.value()));
	}

	static AuthenticationManager cachedJwtAuthenticationManager(JwtDecoder jwtDecoder) {
		if (jwtDecoder instanceof CachedJwtDecoder cachedDecoder) {
			return authentication -> {
				if (!(authentication instanceof BearerTokenAuthenticationToken bearer)) {
					return null;
				}
				try {
					return cachedDecoder.authenticate(bearer.getToken());
				} catch (BadJwtException failed) {
					throw new InvalidBearerTokenException(failed.getMessage(), failed);
				} catch (JwtException failed) {
					throw new AuthenticationServiceException(failed.getMessage(), failed);
				}
			};
		}
		JwtAuthenticationProvider provider = new JwtAuthenticationProvider(jwtDecoder);
		provider.setJwtAuthenticationConverter(rolesClaimConverter());
		return provider::authenticate;
	}

	/** Maps the token's roles claim to {@code ROLE_*} authorities used by {@code hasRole}. */
	private static JwtAuthenticationConverter rolesClaimConverter() {
		JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
		authorities.setAuthoritiesClaimName(ROLES_CLAIM);
		authorities.setAuthorityPrefix("ROLE_");
		JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
		converter.setJwtGrantedAuthoritiesConverter(authorities);
		return converter;
	}

	/** Single owner for cached JWT verification, blacklist revocation, authorities, and subject UUID parsing. */
	static final class CachedJwtDecoder implements JwtDecoder {

		private static final Collection<GrantedAuthority> CUSTOMER_AUTHORITIES =
			List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
		private static final Collection<GrantedAuthority> ADMIN_AUTHORITIES =
			List.of(new SimpleGrantedAuthority("ROLE_ADMIN"));

		private final JwtDecoder delegate;
		private final TokenBlacklist tokenBlacklist;
		private final Clock clock;
		private final BoundedLruCache<String, CachedJwt> cache;
		private final JwtGrantedAuthoritiesConverter fallbackAuthoritiesConverter;

		CachedJwtDecoder(JwtDecoder delegate, TokenBlacklist tokenBlacklist, Clock clock,
			int maxCacheEntries, Duration cacheTtl) {
			this.delegate = delegate;
			this.tokenBlacklist = tokenBlacklist;
			this.clock = clock;
			this.cache = new BoundedLruCache<>(maxCacheEntries, cacheTtl.toMillis(), clock::millis);
			this.fallbackAuthoritiesConverter = new JwtGrantedAuthoritiesConverter();
			this.fallbackAuthoritiesConverter.setAuthoritiesClaimName(ROLES_CLAIM);
			this.fallbackAuthoritiesConverter.setAuthorityPrefix("ROLE_");
		}

		@Override
		public Jwt decode(String token) throws JwtException {
			return resolveCached(token).jwt();
		}

		CachedJwtAuthenticationToken authenticate(String token) throws JwtException {
			return resolveCached(token).authentication();
		}

		private CachedJwt resolveCached(String token) {
			CachedJwt cached = cache.get(token);
			if (cached != null) {
				if (tokenBlacklist.isEmpty()) {
					long nowMillis = clock.millis();
					if (cached.expiresAtMillis() > nowMillis) {
						return cached;
					}
					if (cached.expiresAtMillis() == nowMillis && cached.expiresAt().isAfter(clock.instant())) {
						return cached;
					}
					cache.remove(token, cached);
				} else {
					Instant now = clock.instant();
					if (tokenBlacklist.isRevoked(cached.tokenKey(), now)) {
						cache.remove(token, cached);
						throw new BadJwtException("Token has been revoked");
					}
					Instant expiresAt = cached.expiresAt();
					if (expiresAt == null || expiresAt.isAfter(now)) {
						return cached;
					}
					cache.remove(token, cached);
				}
			}
			Jwt decoded = delegate.decode(token);
			Instant checkNow = clock.instant();
			String key = tokenKey(decoded);
			if (tokenBlacklist.isRevoked(key, checkNow)) {
				throw new BadJwtException("Token has been revoked");
			}
			Instant expiresAt = decoded.getExpiresAt();
			long expiresAtMillis = expiresAt != null ? expiresAt.toEpochMilli() : Long.MAX_VALUE;
			Collection<GrantedAuthority> authorities = extractAuthorities(decoded);
			UUID subjectId = parseSubjectUuid(decoded.getSubject());
			CachedJwtAuthenticationToken authentication = new CachedJwtAuthenticationToken(decoded, authorities, subjectId);
			CachedJwt entry = new CachedJwt(decoded, key, expiresAt, expiresAtMillis, authentication);
			if (expiresAt == null || expiresAt.isAfter(checkNow)) {
				cache.putIfAbsent(token, entry);
			}
			return entry;
		}

		private Collection<GrantedAuthority> extractAuthorities(Jwt jwt) {
			Object claim = jwt.getClaim(ROLES_CLAIM);
			if (claim instanceof List<?> list && list.size() == 1 && list.get(0) instanceof String role) {
				if ("CUSTOMER".equals(role)) {
					return CUSTOMER_AUTHORITIES;
				}
				if ("ADMIN".equals(role)) {
					return ADMIN_AUTHORITIES;
				}
			}
			return fallbackAuthoritiesConverter.convert(jwt);
		}

		private static UUID parseSubjectUuid(String subject) {
			if (subject == null || subject.length() != 36) {
				return null;
			}
			try {
				return UUID.fromString(subject);
			} catch (IllegalArgumentException ignored) {
				return null;
			}
		}
	}

	private record CachedJwt(Jwt jwt, String tokenKey, Instant expiresAt, long expiresAtMillis,
		CachedJwtAuthenticationToken authentication) {
	}

	static final class CachedJwtAuthenticationToken extends JwtAuthenticationToken {

		private final UUID subjectId;

		CachedJwtAuthenticationToken(Jwt jwt, Collection<GrantedAuthority> authorities, UUID subjectId) {
			super(jwt, authorities);
			this.subjectId = subjectId;
		}

		@Override
		public void setDetails(Object details) {
			// Immutable authentication token shared safely across concurrent cache hits.
		}

		UUID subjectId() {
			return subjectId;
		}
	}

	/** Zero-regex replacement for DefaultBearerTokenResolver matching RFC 6750 Authorization header grammar. */
	static final class FastBearerTokenResolver implements BearerTokenResolver {

		private static final String BEARER_PREFIX = "Bearer";
		private static final boolean[] TOKEN_CHARS = new boolean[128];

		static {
			for (char c = 'a'; c <= 'z'; c++) {
				TOKEN_CHARS[c] = true;
			}
			for (char c = 'A'; c <= 'Z'; c++) {
				TOKEN_CHARS[c] = true;
			}
			for (char c = '0'; c <= '9'; c++) {
				TOKEN_CHARS[c] = true;
			}
			for (char c : new char[] {'-', '.', '_', '~', '+', '/'}) {
				TOKEN_CHARS[c] = true;
			}
		}

		@Override
		public String resolve(HttpServletRequest request) {
			String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
			if (authorization == null
				|| !authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
				return null;
			}
			int len = authorization.length();
			if (len <= 7 || authorization.charAt(6) != ' ') {
				throw new OAuth2AuthenticationException(BearerTokenErrors.invalidToken("Bearer token is malformed"));
			}
			int i = 7;
			int bodyChars = 0;
			while (i < len) {
				char c = authorization.charAt(i);
				if (c >= 128 || !TOKEN_CHARS[c]) {
					break;
				}
				bodyChars++;
				i++;
			}
			if (bodyChars == 0) {
				throw new OAuth2AuthenticationException(BearerTokenErrors.invalidToken("Bearer token is malformed"));
			}
			while (i < len) {
				if (authorization.charAt(i) != '=') {
					throw new OAuth2AuthenticationException(BearerTokenErrors.invalidToken("Bearer token is malformed"));
				}
				i++;
			}
			return authorization.substring(7);
		}
	}
}
