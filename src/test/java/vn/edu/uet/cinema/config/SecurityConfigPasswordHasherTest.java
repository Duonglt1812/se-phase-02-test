package vn.edu.uet.cinema.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import vn.edu.uet.cinema.business.account.PasswordHasher;

class SecurityConfigPasswordHasherTest {

	private final PasswordHasher hasher = new SecurityConfig().passwordHasher();

	@Test
	void rejectsPasswordsExceeding72AsciiBytesEvenWithMatchingPrefix() {
		String exact72 = "a".repeat(72);
		String hash = hasher.hash(exact72);

		assertThat(hasher.matches(exact72, hash)).isTrue();
		assertThat(hasher.matches(exact72 + "x", hash)).isFalse();
		assertThat(hasher.matches(exact72 + "wrong-suffix", hash)).isFalse();
		assertThat(hasher.matches(null, hash)).isFalse();
		assertThatThrownBy(() -> hasher.hash(exact72 + "x"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void rejectsPasswordsExceeding72Utf8BytesEvenWhenCharCountIsUnder72() {
		String exact72Utf8 = "é".repeat(36); // 36 chars = 72 UTF-8 bytes
		String hash = hasher.hash(exact72Utf8);

		assertThat(hasher.matches(exact72Utf8, hash)).isTrue();
		assertThat(hasher.matches(exact72Utf8 + "a", hash)).isFalse(); // 37 chars = 73 UTF-8 bytes
		assertThatThrownBy(() -> hasher.hash(exact72Utf8 + "a"))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
