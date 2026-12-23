package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.Main;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.testng.annotations.Test;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Verifies the summary of a Cargo timing report.
 */
public final class SummarizeCargoTimingTest
{
	/**
	 * Creates the tests.
	 */
	public SummarizeCargoTimingTest()
	{
	}

	/**
	 * The result of one command run.
	 *
	 * @param status the exit status
	 * @param out    the standard output lines
	 * @param err    the standard error text
	 */
	private record Result(int status, List<String> out, String err)
	{
	}

	/**
	 * Runs the command through the CLI entry point.
	 *
	 * @param arguments the arguments after the command name
	 * @return the result
	 */
	private static Result run(String... arguments)
	{
		List<String> command = new ArrayList<>();
		command.add("summarize-cargo-timing");
		command.addAll(List.of(arguments));
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int status;
		try (PrintStream outStream = new PrintStream(out, true, StandardCharsets.UTF_8);
			PrintStream errStream = new PrintStream(err, true, StandardCharsets.UTF_8))
		{
			status = Main.run(command.toArray(String[]::new), new ByteArrayInputStream(new byte[0]), outStream,
				errStream);
		}
		return new Result(status, out.toString(StandardCharsets.UTF_8).lines().toList(),
			err.toString(StandardCharsets.UTF_8));
	}

	/**
	 * Writes a timing report whose unit data is followed by more script, as Cargo writes it.
	 *
	 * @param directory the fixture
	 * @param units     the unit data as JSON
	 * @return the report
	 * @throws IOException if the report cannot be written
	 */
	private static Path report(TestDirectory directory, String units) throws IOException
	{
		directory.write("cargo-timing-1.html", """
			<html><script>
			const UNIT_DATA = %s;
			const CONCURRENCY_DATA = [{"t": 0.0}];
			</script></html>
			""".formatted(units));
		return directory.getPath().resolve("cargo-timing-1.html");
	}

	/**
	 * The header counts every unit and reports when the last one finished. The twelve slowest units follow, slowest
	 * first, and units of equal duration keep the report's order.
	 *
	 * @throws IOException if the fixture cannot be written
	 */
	@Test
	public void slowestUnitsAreListedFirst() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("cargo-timing-"))
		{
			StringJoiner units = new StringJoiner(",", "[", "]");
			for (int i = 1; i <= 13; i += 1)
			{
				units.add("""
					{"name": "unit%d", "version": "1.0.%d", "mode": "todo", "start": %d, "duration": %d}""".
					formatted(i, i, i, i));
			}
			units.add("""
				{"name": "tie", "version": "2.0.0", "start": 100.25, "duration": 13.0}""");
			Path report = report(directory, units.toString());

			Result result = run(report.toString());

			List<String> expected = new ArrayList<>();
			expected.add("cargo-timing units=14 wall=113s report=" + report);
			expected.add("cargo-timing unit=unit13 1.0.13 mode=todo start=13s duration=13s end=26s");
			expected.add("cargo-timing unit=tie 2.0.0 mode= start=100s duration=13s end=113s");
			for (int i = 12; i >= 3; i -= 1)
			{
				expected.add("cargo-timing unit=unit%d 1.0.%d mode=todo start=%ds duration=%ds end=%ds".formatted(i, i,
					i, i, 2 * i));
			}
			requireThat(result.out(), "out").isEqualTo(expected);
			requireThat(result.status(), "status").isEqualTo(0);
			requireThat(result.err(), "err").isEmpty();
		}
	}

	/**
	 * Times round to the nearest second, and a half second rounds to the even one.
	 *
	 * @throws IOException if the fixture cannot be written
	 */
	@Test
	public void halfSecondsRoundToEven() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("cargo-timing-"))
		{
			Path report = report(directory, """
				[{"name": "a", "version": "1", "mode": "todo", "start": 1.5, "duration": 2.5}]""");

			Result result = run(report.toString());

			requireThat(result.out(), "out").isEqualTo(List.of("cargo-timing units=1 wall=4s report=" + report,
				"cargo-timing unit=a 1 mode=todo start=2s duration=2s end=4s"));
		}
	}

	/**
	 * A report without units, which an exact cache hit writes, has only the header.
	 *
	 * @throws IOException if the fixture cannot be written
	 */
	@Test
	public void reportWithoutUnitsHasOnlyTheHeader() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("cargo-timing-"))
		{
			Path report = report(directory, "[]");

			Result result = run(report.toString());

			requireThat(result.out(), "out").isEqualTo(List.of("cargo-timing units=0 wall=0s report=" + report));
			requireThat(result.status(), "status").isEqualTo(0);
		}
	}

	/**
	 * A report that cannot be summarized fails the command and prints no summary, so the calling script can warn.
	 *
	 * @throws IOException if a fixture cannot be written
	 */
	@Test
	public void unreadableReportsFail() throws IOException
	{
		// Reports that are not Cargo timing reports, or whose unit data is not the expected list of units.
		List<String> reports = List.of("<html></html>\n", "const UNIT_DATA = ;\n", "const UNIT_DATA = [{\n",
			"const UNIT_DATA = {};\n", "const UNIT_DATA = [1];\n",
			"const UNIT_DATA = [{\"name\": \"a\", \"version\": \"1\", \"start\": 0}];\n",
			"const UNIT_DATA = [{\"name\": \"a\", \"version\": \"1\", \"start\": \"0\", \"duration\": 1}];\n");
		for (String text : reports)
		{
			try (TestDirectory directory = new TestDirectory("cargo-timing-"))
			{
				directory.write("cargo-timing-1.html", text);

				Result result = run(directory.getPath().resolve("cargo-timing-1.html").toString());

				requireThat(result.status(), "status").withContext(text, "report").isEqualTo(1);
				requireThat(result.out(), "out").withContext(text, "report").isEmpty();
				requireThat(result.err(), "err").withContext(text, "report").startsWith("ERROR: ");
			}
		}
	}

	/**
	 * A report that does not exist fails the command.
	 *
	 * @throws IOException if the fixture cannot be removed
	 */
	@Test
	public void missingReportFails() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("cargo-timing-"))
		{
			Result result = run(directory.getPath().resolve("cargo-timing-1.html").toString());

			requireThat(result.status(), "status").isEqualTo(1);
			requireThat(result.out(), "out").isEmpty();
		}
	}

	/**
	 * A wrong number of arguments is a usage error.
	 */
	@Test
	public void wrongArgumentCountIsAUsageError()
	{
		Result result = run();

		requireThat(result.status(), "status").isEqualTo(2);
		requireThat(result.err(), "err").contains("Usage: codex-tooling summarize-cargo-timing REPORT");
	}
}
