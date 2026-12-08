package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Retries the ORAS commands that a registry refused for a reason that passes, so that a rate limit or a server error
 * costs a pause instead of the cache transfer. Every command that {@link CargoCacheParts} issues, a pull, a push and a
 * manifest read alike, is safe to repeat: {@code oras cp} copies only what its destination still lacks and a manifest
 * push replaces itself.
 * <p>
 * A failed command is retried, up to {@value #MAX_ATTEMPTS} attempts in all, only when its stderr reports a rate limit
 * ({@code 429}, {@code toomanyrequests}), a server error ({@code 5xx}, or the {@code unknown: unknown error} that
 * GHCR answers a push with) or a broken connection. Any other failure, such as a missing reference, a denied token or
 * a full disk, is returned at once. Each pause is the larger of the
 * registry's {@code retry-after} and an exponential backoff from {@link #BASE_DELAY}, which grows with the attempt and
 * carries up to half again as much random jitter so that parallel jobs do not retry together. A pause never exceeds
 * {@link #MAX_DELAY}; a registry that asks to wait longer than {@link #MAX_RETRY_AFTER} is not waited for.
 * <p>
 * <b>Thread safety</b>: This class is thread-safe if its delegate and pause are.
 */
public final class RetryingOras implements CargoCacheParts.Oras
{
	/** Attempts per command, counting the first. */
	public static final int MAX_ATTEMPTS = 5;
	/** Backoff before the second attempt; each later attempt doubles it. */
	public static final Duration BASE_DELAY = Duration.ofSeconds(5);
	/** Longest pause between two attempts. */
	public static final Duration MAX_DELAY = Duration.ofSeconds(60);
	/** Longest {@code retry-after} that is waited for; a registry that asks for more is given up on. */
	public static final Duration MAX_RETRY_AFTER = Duration.ofMinutes(2);
	/** Diagnostics of a refusal that passes: a rate limit, a server error or a connection that broke. */
	private static final Pattern TRANSIENT = Pattern.compile("(?i)toomanyrequests|too many requests|\\b429\\b|" +
		"rate limit|retry-after|internal server error|bad gateway|service unavailable|gateway time-?out|" +
		"status code 5[0-9]{2}|status: 5[0-9]{2}|http 5[0-9]{2}|stream error|protocol_error|internal_error|goaway|" +
		"connection reset|connection refused|broken pipe|unexpected eof|i/o timeout|timed out|timeout|" +
		"temporarily unavailable|unknown: unknown error");
	/** The registry's {@code retry-after}, as a Go duration ({@code 11.6ms}) or a count of seconds. */
	private static final Pattern RETRY_AFTER = Pattern.compile("(?i)retry-after:\\s*([0-9][0-9a-z.µμ]*)");
	/** One component of a Go duration. */
	private static final Pattern DURATION_PART = Pattern.compile(
		"([0-9]+(?:\\.[0-9]+)?)(ns|us|µs|μs|ms|s|m|h)");
	/** Executes the commands. */
	private final CargoCacheParts.Oras delegate;
	/** Waits between attempts. */
	private final Pause pause;
	/** Receives a line for each retry. */
	private final PrintStream err;

	/**
	 * Waits between two attempts.
	 */
	@FunctionalInterface
	public interface Pause
	{
		/**
		 * Waits.
		 *
		 * @param duration how long to wait
		 * @throws InterruptedException if the wait is interrupted
		 */
		void sleep(Duration duration) throws InterruptedException;
	}

	/**
	 * Creates a retrying ORAS.
	 *
	 * @param delegate executes each attempt
	 * @param pause    waits between attempts
	 * @param err      borrowed diagnostics, which receive a line for each retry
	 * @throws NullPointerException if any argument is null
	 */
	public RetryingOras(CargoCacheParts.Oras delegate, Pause pause, PrintStream err)
	{
		requireThat(delegate, "delegate").isNotNull();
		requireThat(pause, "pause").isNotNull();
		requireThat(err, "err").isNotNull();
		this.delegate = delegate;
		this.pause = pause;
		this.err = err;
	}

	@Override
	public CargoCacheParts.Result run(List<String> arguments) throws IOException
	{
		for (int attempt = 1; ; ++attempt)
		{
			CargoCacheParts.Result result = delegate.run(arguments);
			if (result.status() == 0 || attempt == MAX_ATTEMPTS || !TRANSIENT.matcher(result.error()).find())
				return result;
			Optional<Duration> retryAfter = retryAfter(result.error());
			if (retryAfter.isPresent() && retryAfter.get().compareTo(MAX_RETRY_AFTER) > 0)
				return result;
			Duration delay = delay(attempt, retryAfter.orElse(Duration.ZERO));
			err.println("ORAS " + arguments.getFirst() + " attempt " + attempt + " of " + MAX_ATTEMPTS +
				" was refused for a transient reason (status " + result.status() + "); retrying in " +
				delay.toMillis() + " ms.");
			try
			{
				pause.sleep(delay);
			}
			catch (InterruptedException interrupted)
			{
				Thread.currentThread().interrupt();
				throw new IOException("Interrupted while waiting to retry ORAS", interrupted);
			}
		}
	}

	/**
	 * Returns the pause before the attempt after the given one.
	 *
	 * @param attempt    the attempt that failed, counted from one
	 * @param retryAfter the registry's requested wait, or zero
	 * @return the pause, between the larger of the backoff and {@code retryAfter} and {@link #MAX_DELAY}
	 */
	private static Duration delay(int attempt, Duration retryAfter)
	{
		Duration backoff = BASE_DELAY.multipliedBy(1L << (attempt - 1));
		Duration jitter = Duration.ofMillis(ThreadLocalRandom.current().nextLong(backoff.toMillis() / 2 + 1));
		Duration delay = backoff.plus(jitter);
		if (retryAfter.compareTo(delay) > 0)
			delay = retryAfter;
		if (delay.compareTo(MAX_DELAY) > 0)
			return MAX_DELAY;
		return delay;
	}

	/**
	 * Reads the wait that a registry asked for.
	 *
	 * @param diagnostic the failed command's stderr
	 * @return the wait, or empty if the registry named none or named one that is not a Go duration or a count of
	 *         seconds
	 */
	public static Optional<Duration> retryAfter(String diagnostic)
	{
		Matcher header = RETRY_AFTER.matcher(diagnostic);
		if (!header.find())
			return Optional.empty();
		String value = header.group(1);
		if (value.matches("[0-9]+"))
			return Optional.of(Duration.ofSeconds(Long.parseLong(value)));
		Matcher part = DURATION_PART.matcher(value);
		BigDecimal nanoseconds = BigDecimal.ZERO;
		int end = 0;
		while (part.find() && part.start() == end)
		{
			long unit = switch (part.group(2))
			{
				case "ns" -> 1L;
				case "us", "\u00b5s", "\u03bcs" -> 1_000L;
				case "ms" -> 1_000_000L;
				case "s" -> 1_000_000_000L;
				case "m" -> 60_000_000_000L;
				default -> 3_600_000_000_000L;
			};
			nanoseconds = nanoseconds.add(new BigDecimal(part.group(1)).multiply(BigDecimal.valueOf(unit)));
			end = part.end();
		}
		if (end == 0 || end != value.length())
			return Optional.empty();
		return Optional.of(Duration.ofNanos(nanoseconds.longValue()));
	}
}
