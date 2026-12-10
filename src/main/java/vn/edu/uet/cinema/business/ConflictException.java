package vn.edu.uet.cinema.business;

/** The request is well-formed but breaks a business rule given the current state. */
public class ConflictException extends RuntimeException {

	public ConflictException(String message) {
		super(message);
	}

	/** Expected business conflicts (HTTP 409) never inspect or log stack traces on the hot path. */
	@Override
	public Throwable fillInStackTrace() {
		return this;
	}
}
