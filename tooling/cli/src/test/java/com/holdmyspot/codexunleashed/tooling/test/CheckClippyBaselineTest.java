package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.CheckClippyBaseline;
import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.testng.annotations.Test;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/** Verifies legacy exit classification, diagnostic normalization and report output. */
public final class CheckClippyBaselineTest
{
	/** Creates the tests. */
	public CheckClippyBaselineTest()
	{
	}

	/** A successful Bazel run writes the short report without opening absent inputs. */
	@Test
	public void successfulBazelRunSkipsMissingLogAndBaseline() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("clippy-pass-"))
		{
			Result result = run(directory, "absent.log", "0", "missing", "pass.txt");
			requireThat(result.status(), "passStatus").isEqualTo(0);
			requireThat(Files.readString(directory.getPath().resolve("pass.txt")), "passReport").isEqualTo("result=pass\n");
			requireThat(result.out(), "passStdout").isEmpty();
		}
	}

	/** A baseline-only Clippy action failure is accepted with the legacy report and stdout. */
	@Test
	public void acceptsBaselineOnlyClippyFailure() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("clippy-accepted-"))
		{
			String finding = "src/lib.rs:7: unused variable: `x`";
			directory.write("log", clippyLog("codex-rs/src/lib.rs", 7, "unused variable: `x`"));
			directory.write("baseline.json", "{\"accepted\":[\"" + finding + "\"]}");
			Result result = run(directory, "log", "1", "baseline.json", "report.txt");
			requireThat(result.status(), "acceptedStatus").isEqualTo(0);
			requireThat(result.out(), "acceptedStdout").isEqualTo("bazel_exit=1\nfailed_clippy_actions=1\naccepted=" +
				finding + "\nresult=accepted-upstream\n");
			requireThat(Files.readString(directory.getPath().resolve("report.txt")), "acceptedReport").isEqualTo(result.out());
		}
	}

	/** ANSI coloring, Windows separators and repeated diagnostics normalize to one sorted finding. */
	@Test
	public void normalizesAndDeduplicatesFindings() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("clippy-normalized-"))
		{
			String finding = "src/lib.rs:7: unused variable: `x`";
			String one = "\u001b[31merror: unused variable: `x`\u001b[0m\n --> codex-rs\\src\\lib.rs:7:2\n";
			directory.write("log", "ERROR: Clippy //crate:lint failed\n" + one + one);
			directory.write("baseline.json", "{\"accepted\":[\"" + finding + "\"]}");
			Result result = run(directory, "log", "1", "baseline.json", "report.txt");
			requireThat(result.status(), "normalizedStatus").isEqualTo(0);
			requireThat(result.out(), "oneDeduplicatedFinding").isEqualTo("bazel_exit=1\nfailed_clippy_actions=1\naccepted=" +
				"src/lib.rs:7: unused variable: `x`\nresult=accepted-upstream\n");
		}
	}

	/** Report sorting follows Python code point order when diagnostics contain supplementary characters. */
	@Test
	public void sortsUnicodeFindingsByCodePoint() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("clippy-unicode-order-"))
		{
			String privateUse = new String(Character.toChars(0xE000));
			String supplementary = new String(Character.toChars(0x10000));
			String first = "src/lib.rs:7: unused variable: " + privateUse;
			String second = "src/lib.rs:7: unused variable: " + supplementary;
			directory.write("log", "ERROR: Clippy //crate:lint failed\n" +
				clippyLog("src/lib.rs", 7, "unused variable: " + supplementary) +
				clippyLog("src/lib.rs", 7, "unused variable: " + privateUse));
			directory.write("baseline.json", "{\"accepted\":[\"" + second + "\",\"" + first + "\"]}");
			Result result = run(directory, "log", "1", "baseline.json", "report.txt");
			requireThat(result.status(), "unicodeStatus").isEqualTo(0);
			requireThat(result.out(), "codePointOrder").isEqualTo("bazel_exit=1\nfailed_clippy_actions=1\naccepted=" +
				first + "\naccepted=" + second + "\nresult=accepted-upstream\n");
		}
	}

	/** Missing or unexpected baseline entries and unrelated Bazel errors fail closed. */
	@Test
	public void rejectsMissingUnexpectedBaselineAndOtherBazelErrors() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("clippy-rejected-"))
		{
			directory.write("log", clippyLog("src/lib.rs", 7, "unused variable: `x`"));
			Result missing = run(directory, "log", "1", "missing", "missing.txt");
			requireThat(missing.status(), "missingBaselineStatus").isEqualTo(1);
			requireThat(missing.out(), "missingBaselineFinding").contains("unexpected=src/lib.rs:7: unused variable: `x`");

			directory.write("baseline.json", "{\"accepted\":[]}");
			Result unexpected = run(directory, "log", "1", "baseline.json", "unexpected.txt");
			requireThat(unexpected.status(), "unexpectedStatus").isEqualTo(1);
			requireThat(unexpected.out(), "unexpectedFinding").contains("result=fail");

			directory.write("log", "ERROR: Clippy //crate:lint failed\nERROR: repository is unavailable\n");
			Result otherError = run(directory, "log", "1", "baseline.json", "other.txt");
			requireThat(otherError.status(), "otherBazelErrorStatus").isEqualTo(1);
			requireThat(otherError.out(), "otherBazelErrorSeparated").contains("bazel_error=ERROR: repository is unavailable");
		}
	}

	/** Empty findings, missing Clippy actions and non-one Bazel failures are never accepted. */
	@Test
	public void requiresFindingsActionAndExitOne() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("clippy-conditions-"))
		{
			directory.write("baseline.json", "{\"accepted\":[]}");
			directory.write("log", "ERROR: Clippy //crate:lint failed\n");
			Result noFinding = run(directory, "log", "1", "baseline.json", "no-finding.txt");
			requireThat(noFinding.status(), "noFindingStatus").isEqualTo(1);
			requireThat(noFinding.out(), "noFindingResult").contains("result=fail");

			directory.write("log", clippyLog("src/lib.rs", 7, "unused variable: `x`"));
			Result noAction = run(directory, "log", "1", "baseline.json", "no-action.txt");
			requireThat(noAction.status(), "noActionStatus").isEqualTo(1);

			Result otherExit = run(directory, "log", "2", "baseline.json", "other-exit.txt");
			requireThat(otherExit.status(), "nonOneExitStatus").isEqualTo(2);
			requireThat(otherExit.out(), "nonOneExitNotAccepted").contains("result=fail");
		}
	}

	private static String clippyLog(String path, int line, String message)
	{
		return "ERROR: Clippy //crate:lint failed\nerror: " + message + "\n --> " + path + ":" + line + ":2\n";
	}

	private static Result run(TestDirectory directory, String log, String code, String baseline, String report)
		throws IOException
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int status;
		try (DefaultToolingScope scope = new DefaultToolingScope();
			PrintStream output = new PrintStream(out, true, StandardCharsets.UTF_8);
			PrintStream errors = new PrintStream(err, true, StandardCharsets.UTF_8))
		{
			status = CheckClippyBaseline.run(scope, new String[]{directory.getPath().resolve(log).toString(), code,
				baseline.equals("missing") ? baseline : directory.getPath().resolve(baseline).toString(),
				directory.getPath().resolve(report).toString()}, output, errors);
		}
		return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
	}

	private record Result(int status, String out, String err)
	{
	}
}
