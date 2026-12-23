package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.ToolingScope;
import com.holdmyspot.codexunleashed.tooling.VerifyOomProtection;
import com.holdmyspot.codexunleashed.tooling.VerifyOomProtection.JobProtection;
import com.holdmyspot.codexunleashed.tooling.WorkflowFiles.JobKey;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.testng.annotations.Test;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Verifies which workflow jobs the memory-protection check accepts and the failure it reports for each rejected one.
 */
public final class VerifyOomProtectionTest
{
	/**
	 * A step that runs the oom-guard action.
	 */
	private static final String GUARD = "      - uses: ./.github/actions/oom-guard\n";
	/**
	 * A step that sizes the build to the runner.
	 */
	private static final String SIZING =
		"      - run: bash \"$RUNNER_TEMP/oom-guard/fit-build-resources.sh\" apply test \"$GITHUB_WORKSPACE\"\n";
	/**
	 * A step that compiles outside the memory wrapper.
	 */
	private static final String BUILD = "      - run: cargo build\n";
	/**
	 * A step that compiles under the memory wrapper.
	 */
	private static final String WRAPPED_BUILD = "      - run: bash run-memory-limited.sh cargo build\n";
	/**
	 * A step that runs a repository script which runs tests.
	 */
	private static final String SCRIPT_TEST = "      - run: bash x/macos-nextest.sh run archive\n";

	/**
	 * Creates the tests.
	 */
	public VerifyOomProtectionTest()
	{
	}

	/**
	 * The outcome of one run of the command.
	 *
	 * @param status the exit status
	 * @param out    the standard output
	 * @param err    the diagnostics
	 */
	private record Result(int status, String out, String err)
	{
	}

	/**
	 * Returns a job with the given step lines, which start with six spaces and {@code -}.
	 *
	 * @param name  the job's name
	 * @param steps the step lines
	 * @return the job
	 */
	private static String job(String name, String steps)
	{
		return "  " + name + ":\n    runs-on: ubuntu-24.04\n    steps:\n" + steps;
	}

	/**
	 * Writes a fixture workflow into a fixture repository.
	 *
	 * @param repository the fixture repository
	 * @param name       the workflow's name, without its extension
	 * @param header     the workflow's trigger line
	 * @param jobs       the job texts
	 * @throws IOException if the file cannot be written
	 */
	private static void write(TestDirectory repository, String name, String header, String jobs) throws IOException
	{
		repository.write(".github/workflows/" + name + ".yml", "name: " + name + "\n" + header + "jobs:\n" + jobs);
	}

	/**
	 * Writes a fixture workflow that runs on a push.
	 *
	 * @param repository the fixture repository
	 * @param name       the workflow's name, without its extension
	 * @param jobs       the job texts
	 * @throws IOException if the file cannot be written
	 */
	private static void write(TestDirectory repository, String name, String jobs) throws IOException
	{
		write(repository, name, "on: push\n", jobs);
	}

	/**
	 * Verifies a fixture repository.
	 *
	 * @param repository the fixture repository
	 * @param heavyJobs  the classification of jobs that compile or test
	 * @return every job with its protection state
	 * @throws IOException if a workflow cannot be read
	 */
	private static List<JobProtection> verify(TestDirectory repository, Map<JobKey, String> heavyJobs)
		throws IOException
	{
		try (ToolingScope scope = new DefaultToolingScope())
		{
			return VerifyOomProtection.verify(scope, repository.getPath(),
				repository.getPath().resolve(".github/workflows"), heavyJobs);
		}
	}

	/**
	 * Returns every job's problems as {@code workflow job: problem} strings.
	 *
	 * @param repository the fixture repository
	 * @param heavyJobs  the classification of jobs that compile or test
	 * @return the problems
	 * @throws IOException if a workflow cannot be read
	 */
	private static List<String> problems(TestDirectory repository, Map<JobKey, String> heavyJobs) throws IOException
	{
		List<String> problems = new ArrayList<>();
		for (JobProtection job : verify(repository, heavyJobs))
		{
			String workflow = job.workflow().substring(job.workflow().lastIndexOf('/') + 1).replace(".yml", "");
			for (String problem : job.problems())
				problems.add(workflow + " " + job.name() + ": " + problem);
		}
		return problems;
	}

	/**
	 * Returns the problems of a fixture repository whose only workflow is {@code a} and whose only job is given.
	 *
	 * @param job       the job text
	 * @param heavyJobs the classification of jobs that compile or test
	 * @return the problems
	 * @throws IOException if the fixture cannot be written or read
	 */
	private static List<String> problemsOf(String job, Map<JobKey, String> heavyJobs) throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			write(repository, "a", job);
			return problems(repository, heavyJobs);
		}
	}

	/**
	 * Runs the command from a working directory.
	 *
	 * @param workingDirectory the directory the command starts in
	 * @param arguments        the command's arguments
	 * @return the outcome
	 * @throws IOException if the command cannot read an input
	 */
	private static Result run(Path workingDirectory, String... arguments) throws IOException
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		try (ToolingScope scope = new DefaultToolingScope();
			PrintStream outStream = new PrintStream(out, true, StandardCharsets.UTF_8);
			PrintStream errStream = new PrintStream(err, true, StandardCharsets.UTF_8))
		{
			int status = VerifyOomProtection.run(scope, arguments, workingDirectory, outStream, errStream);
			return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
		}
	}

	/**
	 * A job that runs the guard and nothing heavy needs no sizing.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void jobWithTheGuardPasses() throws IOException
	{
		requireThat(problemsOf(job("light", GUARD + "      - run: echo hello\n"), Map.of()), "problems").isEmpty();
	}

	/**
	 * A job with no guard step is reported by name.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void jobWithoutTheGuardFails() throws IOException
	{
		String unguarded = job("light", "      - run: echo hello\n");

		requireThat(problemsOf(unguarded, Map.of()), "problems").isEqualTo(List.of("a light: has no oom-guard step"));
	}

	/**
	 * A guard that follows a compile leaves the compile unprotected.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void guardAfterAHeavyStepFails() throws IOException
	{
		requireThat(problemsOf(job("build", BUILD + GUARD), Map.of(new JobKey("a.yml", "build"), "")), "problems").
			contains("a build: compiles or tests before the oom-guard step");
	}

	/**
	 * The guard may follow the checkout that fetches it.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void checkoutBeforeTheGuardIsAllowed() throws IOException
	{
		requireThat(problemsOf(job("light", "      - uses: actions/checkout@abc\n" + GUARD), Map.of()), "problems").
			isEmpty();
	}

	/**
	 * A job that compiles but is absent from the classification must be classified.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void unclassifiedHeavyJobFails() throws IOException
	{
		requireThat(problemsOf(job("build", GUARD + SIZING + "      - run: cargo nextest run\n"), Map.of()),
			"problems").isEqualTo(List.of("a build: compiles or tests but is not classified in HEAVY_JOBS"));
	}

	/**
	 * Printing a tool's version is not a compile.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void versionPrintIsNotHeavy() throws IOException
	{
		requireThat(problemsOf(job("light", GUARD + "      - run: cargo --version && cargo nextest --version\n"),
			Map.of()), "problems").isEmpty();
	}

	/**
	 * A classified job needs a sizing step.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void heavyJobWithoutSizingFails() throws IOException
	{
		requireThat(problemsOf(job("build", GUARD + WRAPPED_BUILD), Map.of(new JobKey("a.yml", "build"), "")),
			"problems").contains("a build: compiles or tests without a sizing step");
	}

	/**
	 * A classified job with no reason must run under the wrapper.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void heavyJobOutsideTheWrapperFails() throws IOException
	{
		requireThat(problemsOf(job("build", GUARD + SIZING + BUILD), Map.of(new JobKey("a.yml", "build"), "")),
			"problems").contains(
			"a build: compiles or tests outside run-memory-limited.sh and HEAVY_JOBS records no reason");
	}

	/**
	 * A job that sizes, then runs its compile under the wrapper, passes.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void wrappedAndSizedJobPasses() throws IOException
	{
		String wrapped = "      - run: bash \"$T/run-memory-limited.sh\" cargo build\n";

		requireThat(problemsOf(job("build", GUARD + SIZING + wrapped), Map.of(new JobKey("a.yml", "build"), "")),
			"problems").isEmpty();
	}

	/**
	 * A step that runs a repository script whose own commands use the wrapper is wrapped.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void wrapperInsideAScriptCounts() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			repository.write(".github/scripts/macos-nextest.sh",
				"#!/usr/bin/env bash\nbash \"$dir/run-memory-limited.sh\" cargo nextest run\n");
			write(repository, "a", job("test", GUARD + SIZING + SCRIPT_TEST));

			requireThat(problems(repository, Map.of(new JobKey("a.yml", "test"), "")), "problems").isEmpty();
		}
	}

	/**
	 * A script that mentions the wrapper only in a comment does not run its command under it.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void wrapperNamedOnlyInACommentDoesNotCount() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			repository.write(".github/scripts/macos-nextest.sh",
				"#!/usr/bin/env bash\n# run-memory-limited.sh is not used here\ncargo nextest run\n");
			write(repository, "a", job("test", GUARD + SIZING + SCRIPT_TEST));

			requireThat(problems(repository, Map.of(new JobKey("a.yml", "test"), "")), "problems").size().isEqualTo(1);
		}
	}

	/**
	 * A job whose reason is recorded may run outside the wrapper, and a stale reason fails.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void recordedReasonAcceptsAnUnwrappedJob() throws IOException
	{
		Map<JobKey, String> heavyJobs = Map.of(new JobKey("a.yml", "build"), "an upstream action runs Cargo");

		requireThat(problemsOf(job("build", GUARD + SIZING + BUILD), heavyJobs), "problems").isEmpty();
		requireThat(problemsOf(job("build", GUARD + SIZING + WRAPPED_BUILD), heavyJobs), "problems").isEqualTo(
			List.of("a build: runs under run-memory-limited.sh but HEAVY_JOBS records a reason it cannot"));
	}

	/**
	 * A classification entry for a job that no longer exists fails, so renames are not silent.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void classifiedJobThatIsMissingFails() throws IOException
	{
		requireThat(problemsOf(job("light", GUARD), Map.of(new JobKey("a.yml", "gone"), "")), "problems").
			isEqualTo(List.of("a gone: is classified in HEAVY_JOBS but no such job exists"));
	}

	/**
	 * A job that calls a local reusable workflow is protected when that workflow's jobs are.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void callToAProtectedLocalWorkflowPasses() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			write(repository, "callee", "on: workflow_call\n", job("light", GUARD));
			write(repository, "caller", "  call:\n    uses: ./.github/workflows/callee.yml\n");

			requireThat(problems(repository, Map.of()), "problems").isEmpty();
		}
	}

	/**
	 * A caller fails when its callee has an unprotected job, whichever workflow is read first.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void callToAnUnprotectedLocalWorkflowFails() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			write(repository, "callee", "on: workflow_call\n", job("light", "      - run: echo\n"));
			write(repository, "aaa", "  call:\n    uses: ./.github/workflows/callee.yml\n");

			requireThat(problems(repository, Map.of()), "problems").isEqualTo(List.of(
				"aaa call: calls ./.github/workflows/callee.yml, whose jobs are not all protected",
				"callee light: has no oom-guard step"));
		}
	}

	/**
	 * A workflow from another repository cannot be verified, so its caller fails.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void callToAnExternalWorkflowFails() throws IOException
	{
		requireThat(problemsOf("  call:\n    uses: other/repo/.github/workflows/x.yml@main\n", Map.of()), "problems").
			isEqualTo(List.of("a call: calls other/repo/.github/workflows/x.yml@main, which this repository cannot " +
				"verify"));
	}

	/**
	 * Workflows that call each other are reported instead of recursing without end.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void workflowsThatCallEachOtherFail() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			write(repository, "a", "  call:\n    uses: ./.github/workflows/b.yml\n");
			write(repository, "b", "  call:\n    uses: ./.github/workflows/a.yml\n");

			Result result = run(repository.getPath());

			requireThat(result.status(), "status").isEqualTo(1);
			requireThat(result.err(), "err").isEqualTo("::error::cannot read the workflows: " +
				".github/workflows/a.yml calls itself through .github/workflows/a.yml -> .github/workflows/b.yml" +
				System.lineSeparator());
		}
	}

	/**
	 * The table has a row per job, whatever its verdict.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void tableListsEachJob() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			write(repository, "a", job("light", GUARD) + job("bad", "      - run: echo\n"));

			List<String> lines = VerifyOomProtection.table(verify(repository, Map.of())).lines().toList();

			requireThat(lines, "lines").isEqualTo(List.of(
				"| Workflow | Job | Guard | Compiles or tests | Sizing | Memory-limited wrapper | Verdict |",
				"| --- | --- | --- | --- | --- | --- | --- |",
				"| a.yml | light | yes | no | not needed | not needed | ok |",
				"| a.yml | bad | NO | no | not needed | not needed | FAIL: has no oom-guard step |"));
		}
	}

	/**
	 * The check exits 0 on this repository's workflows and reports that it verified every job.
	 *
	 * @throws IOException if the command cannot read an input
	 */
	@Test
	public void everyRepositoryJobIsProtected() throws IOException
	{
		Result result = run(Path.of("").toAbsolutePath());

		requireThat(result.err(), "err").isEqualTo("");
		requireThat(result.status(), "status").isEqualTo(0);
		Matcher match = Pattern.compile("Verified ([1-9][0-9]*) of ([1-9][0-9]*) jobs in [0-9]+ workflows\\R").
			matcher(result.out());
		requireThat(match.matches(), "match").isTrue();
		requireThat(match.group(1), "verified").isEqualTo(match.group(2));
	}

	/**
	 * An unknown option, or an option without its value, is a usage error.
	 *
	 * @throws IOException if the command cannot read an input
	 */
	@Test
	public void unknownOptionIsAUsageError() throws IOException
	{
		for (String argument : List.of("--bogus", "--workflows"))
		{
			Result result = run(Path.of(""), "--table", argument);

			requireThat(result.status(), "status").isEqualTo(2);
			requireThat(result.err(), "err").contains("Usage: codex-tooling verify-oom-protection");
			requireThat(result.out(), "out").isEmpty();
		}
	}

	/**
	 * A workflows directory with an unprotected job exits 1 and names it in an {@code ::error::} line.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void failingWorkflowsExitOneWithAnErrorLine() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			repository.write(".github/workflows/a.yml",
				"on: push\njobs:\n  j:\n    runs-on: x\n    steps:\n      - run: echo\n");

			Result result = run(repository.getPath(), "--workflows", ".github/workflows");

			requireThat(result.status(), "status").isEqualTo(1);
			requireThat(result.err(), "err").contains("::error::a.yml job j has no oom-guard step");
		}
	}

	/**
	 * A workflow without jobs cannot be verified.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void workflowWithoutJobsFails() throws IOException
	{
		try (TestDirectory repository = new TestDirectory("oom-"))
		{
			repository.write(".github/workflows/a.yml", "on: push\n");

			Result result = run(repository.getPath());

			requireThat(result.status(), "status").isEqualTo(1);
			requireThat(result.err(), "err").isEqualTo(
				"::error::cannot read the workflows: a.yml has no jobs" + System.lineSeparator());
		}
	}

	/**
	 * A working directory outside every repository has no default directory, which must not pass as an empty check.
	 * The filesystem's root is such a directory wherever the test's temporary files are.
	 *
	 * @throws IOException if the command cannot read an input
	 */
	@Test
	public void missingDefaultDirectoryFails() throws IOException
	{
		Result result = run(Path.of("").toAbsolutePath().getRoot());

		requireThat(result.status(), "status").isEqualTo(1);
		requireThat(result.err(), "err").contains("::error::no .github/workflows directory");
	}
}
