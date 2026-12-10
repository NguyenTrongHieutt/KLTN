package vn.vibefix.shared;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * A request refused by an abuse limit (AD-34): {@code 429 RATE_LIMITED} with {@code Retry-After},
 * in whole seconds rounded up and at least 1.
 */
public class RateLimitedException extends ApiException {

	private final Duration retryAfter;

	public RateLimitedException(Duration retryAfter) {
		this(retryAfter, null);
	}

	/** @param reason the module's reason, for a limit the SPA explains in its own words */
	public RateLimitedException(Duration retryAfter, @Nullable Enum<?> reason) {
		super(ErrorCode.RATE_LIMITED, reason);
		this.retryAfter = Objects.requireNonNull(retryAfter, "retryAfter");
	}

	/** With the values the reason's sentence names, as {@link ApiException#details()}. */
	public RateLimitedException(Duration retryAfter, Enum<?> reason, Map<String, Object> details) {
		super(ErrorCode.RATE_LIMITED, reason, details);
		this.retryAfter = Objects.requireNonNull(retryAfter, "retryAfter");
	}

	public Duration retryAfter() {
		return this.retryAfter;
	}

	/** The {@code Retry-After} value: whole seconds, rounded up, at least 1. */
	public long retryAfterSeconds() {
		long seconds = this.retryAfter.toSeconds() + (this.retryAfter.toNanosPart() > 0 ? 1 : 0);
		return Math.max(1, seconds);
	}

}
