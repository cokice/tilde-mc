package io.github.cokice.tilde;

/** An error that is reported to the HTTP caller as {@code {"ok": false, "error": {"code", "message"}}}. */
public class BridgeException extends RuntimeException {
	private final String code;
	private final int httpStatus;

	public BridgeException(final String code, final String message) {
		this(code, message, 400);
	}

	public BridgeException(final String code, final String message, final int httpStatus) {
		super(message);
		this.code = code;
		this.httpStatus = httpStatus;
	}

	public String code() {
		return this.code;
	}

	public int httpStatus() {
		return this.httpStatus;
	}
}
