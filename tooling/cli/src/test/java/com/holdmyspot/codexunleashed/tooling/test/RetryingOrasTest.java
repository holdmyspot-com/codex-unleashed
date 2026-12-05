package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.CargoCacheParts;
import com.holdmyspot.codexunleashed.tooling.RetryingOras;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/** Verifies which ORAS failures are retried, how long each retry waits and when the retrying stops. */
public final class RetryingOrasTest
{
	/** The refusal that failed run 46950277721's Windows build, as ORAS prints it. */
	private static final String RATE_LIMIT = "Error from destination registry for " +
		"\"ghcr.io/holdmyspot-com/cargo-cache-main-new@sha256:04a5\": toomanyrequests: retry-after: " +
		"11.609017ms, allowed: 2000/minute\n";

	/**
	 * Answers each command from a script of results, then repeats its last result, and records the pauses.
	 */
	private static final class Script implements CargoCacheParts.Oras
	{
		/** The results, in the order that the commands receive them. */
		private final List<CargoCacheParts.Result> results;
		/** Every pause that the retrying asked for. */
		private final List<Duration> pauses = new ArrayList<>();
		/** Commands received. */
		private int commands;
		/** Diagnostics that the retrying printed. */
		private final ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
		/** Borrowed diagnostic stream. */
		private final PrintStream err = new PrintStream(diagnostics, true, StandardCharsets.UTF_8);

		/**
		 * Creates a script.
		 *
		 * @param results the results, of which the last repeats
		 */
		private Script(CargoCacheParts.Result... results)
		{
			this.results = List.of(results);
		}

		@Override
		public CargoCacheParts.Result run(List<String> arguments)
		{
			CargoCacheParts.Result result = results.get(Math.min(commands, results.size() - 1));
			++commands;
			return result;
		}

		/**
		 * Wraps this script in the retrying under test, with a pause that records instead of waiting.
		 *
		 * @return the retrying
		 */
		private RetryingOras retrying()
		{
			return new RetryingOras(this, pauses::add, err);
		}
	}

	/**
	 * Builds a failed result.
	 *
	 * @param status the command's exit status
	 * @param error  the command's stderr
	 * @return the result
	 */
	private static CargoCacheParts.Result failure(int status, String error)
	{
		return new CargoCacheParts.Result(status, "", error);
	}

	/**
	 * Builds a successful result.
	 *
	 * @return the result
	 */
	private static CargoCacheParts.Result success()
	{
		return new CargoCacheParts.Result(0, "done\n", "");
	}

	/**
	 * Supplies the failures that pass: a rate limit, each server error and a broken connection.
	 *
	 * @return one diagnostic per row
	 */
	@DataProvider
	public Object[][] transientFailures()
	{
		return new Object[][]
			{
				{RATE_LIMIT},
				{"Error response from registry: 429 Too Many Requests\n"},
				{"unexpected status code 502 Bad Gateway\n"},
				{"response status code 503: Service Unavailable\n"},
				{"response status code 500: Internal Server Error\n"},
				{"stream error: stream ID 7; PROTOCOL_ERROR; received from peer\n"},
				{"read tcp 10.1.0.4:443: connection reset by peer\n"},
				{"net/http: TLS handshake timeout\n"},
				{"Error from destination registry for \"ghcr.io/example/cache@sha256:04a5\": unknown: unknown error\n"}
			};
	}

	/**
	 * Supplies the failures that no wait cures.
	 *
	 * @return one diagnostic per row
	 */
	@DataProvider
	public Object[][] permanentFailures()
	{
		return new Object[][]
			{
				{"unauthorized: authentication required\n"},
				{"denied: permission_denied: write_package\n"},
				{"MANIFEST_UNKNOWN: manifest unknown\n"},
				{"write blobs/sha256/04a5: no space left on device\n"},
				{""}
			};
	}

	/**
	 * A command that the registry refused for a passing reason runs again and its eventual result is returned.
	 *
	 * @param diagnostic the refusal
	 * @throws IOException if the script fails
	 */
	@Test(dataProvider = "transientFailures")
	public void retriesTransientFailure(String diagnostic) throws IOException
	{
		Script script = new Script(failure(1, diagnostic), success());
		CargoCacheParts.Result result = script.retrying().run(List.of("cp", "source", "destination"));
		requireThat(result.status(), "status").isEqualTo(0);
		requireThat(script.commands, "commands").isEqualTo(2);
		requireThat(script.pauses.size(), "pauses").isEqualTo(1);
		requireThat(script.diagnostics.toString(StandardCharsets.UTF_8), "retryLine").
			contains("ORAS cp attempt 1 of 5");
	}

	/**
	 * A failure that no wait cures is returned at once.
	 *
	 * @param diagnostic the refusal
	 * @throws IOException if the script fails
	 */
	@Test(dataProvider = "permanentFailures")
	public void returnsPermanentFailureAtOnce(String diagnostic) throws IOException
	{
		Script script = new Script(failure(23, diagnostic), success());
		CargoCacheParts.Result result = script.retrying().run(List.of("manifest", "fetch", "reference"));
		requireThat(result.status(), "status").isEqualTo(23);
		requireThat(script.commands, "commands").isEqualTo(1);
		requireThat(script.pauses, "pauses").isEmpty();
	}

	/**
	 * A registry that never recovers is asked five times, with waits that at least double, before its last refusal is
	 * returned.
	 *
	 * @throws IOException if the script fails
	 */
	@Test
	public void givesUpAfterBoundedAttempts() throws IOException
	{
		Script script = new Script(failure(1, RATE_LIMIT));
		CargoCacheParts.Result result = script.retrying().run(List.of("cp", "source", "destination"));
		requireThat(result.status(), "status").isEqualTo(1);
		requireThat(result.error(), "error").isEqualTo(RATE_LIMIT);
		requireThat(script.commands, "commands").isEqualTo(RetryingOras.MAX_ATTEMPTS);
		requireThat(script.pauses.size(), "pauses").isEqualTo(RetryingOras.MAX_ATTEMPTS - 1);
		for (int attempt = 1; attempt < RetryingOras.MAX_ATTEMPTS; ++attempt)
		{
			Duration backoff = RetryingOras.BASE_DELAY.multipliedBy(1L << (attempt - 1));
			Duration pause = script.pauses.get(attempt - 1);
			Duration ceiling = backoff.plus(backoff.dividedBy(2));
			if (ceiling.compareTo(RetryingOras.MAX_DELAY) > 0)
				ceiling = RetryingOras.MAX_DELAY;
			if (backoff.compareTo(RetryingOras.MAX_DELAY) > 0)
				backoff = RetryingOras.MAX_DELAY;
			requireThat(pause, "pause" + attempt).isGreaterThanOrEqualTo(backoff).isLessThanOrEqualTo(ceiling);
		}
	}

	/**
	 * A registry's own {@code retry-after} sets the wait when it exceeds the backoff, and a shorter one leaves the
	 * backoff.
	 *
	 * @throws IOException if the script fails
	 */
	@Test
	public void honoursRetryAfter() throws IOException
	{
		Script longer = new Script(failure(1, "toomanyrequests: retry-after: 30s, allowed: 2000/minute\n"), success());
		longer.retrying().run(List.of("cp"));
		requireThat(longer.pauses, "longer").isEqualTo(List.of(Duration.ofSeconds(30)));

		Script shorter = new Script(failure(1, RATE_LIMIT), success());
		shorter.retrying().run(List.of("cp"));
		requireThat(shorter.pauses.getFirst(), "shorter").isGreaterThanOrEqualTo(RetryingOras.BASE_DELAY);
	}

	/**
	 * A wait is never longer than the cap, and a registry that asks for more than the longest wait is not waited
	 * for.
	 *
	 * @throws IOException if the script fails
	 */
	@Test
	public void boundsEveryWait() throws IOException
	{
		Script capped = new Script(failure(1, "toomanyrequests: retry-after: 100s\n"), success());
		capped.retrying().run(List.of("cp"));
		requireThat(capped.pauses, "capped").isEqualTo(List.of(RetryingOras.MAX_DELAY));

		Script refused = new Script(failure(1, "toomanyrequests: retry-after: 10m\n"), success());
		requireThat(refused.retrying().run(List.of("cp")).status(), "status").isEqualTo(1);
		requireThat(refused.commands, "commands").isEqualTo(1);
		requireThat(refused.pauses, "pauses").isEmpty();
	}

	/**
	 * An interrupted wait ends the retrying with an exception and keeps the thread's interrupt.
	 */
	@Test
	public void interruptionEndsRetrying()
	{
		Script script = new Script(failure(1, RATE_LIMIT));
		RetryingOras retrying = new RetryingOras(script, duration ->
		{
			throw new InterruptedException();
		}, script.err);
		try
		{
			retrying.run(List.of("cp"));
			throw new AssertionError("Expected the interrupted wait to fail");
		}
		catch (IOException expected)
		{
			requireThat(expected.getMessage(), "message").contains("Interrupted");
			requireThat(Thread.interrupted(), "interruptKept").isTrue();
		}
	}

	/**
	 * Reads Go durations and counts of seconds, and nothing else.
	 */
	@Test
	public void readsRetryAfter()
	{
		requireThat(RetryingOras.retryAfter(RATE_LIMIT), "goMilliseconds").
			isEqualTo(Optional.of(Duration.ofNanos(11_609_017L)));
		requireThat(RetryingOras.retryAfter("Retry-After: 30\n"), "seconds").
			isEqualTo(Optional.of(Duration.ofSeconds(30)));
		requireThat(RetryingOras.retryAfter("retry-after: 1m30s, allowed"), "compound").
			isEqualTo(Optional.of(Duration.ofSeconds(90)));
		requireThat(RetryingOras.retryAfter("retry-after: 250µs"), "microseconds").
			isEqualTo(Optional.of(Duration.ofNanos(250_000L)));
		requireThat(RetryingOras.retryAfter("Retry-After: Wed, 21 Oct 2026 07:28:00 GMT"), "httpDate").
			isEqualTo(Optional.empty());
		requireThat(RetryingOras.retryAfter("retry-after: 12parsecs"), "unknownUnit").isEqualTo(Optional.empty());
		requireThat(RetryingOras.retryAfter("toomanyrequests"), "absent").isEqualTo(Optional.empty());
	}
}
