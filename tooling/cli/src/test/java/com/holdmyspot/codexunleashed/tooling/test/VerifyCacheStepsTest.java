package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.ToolingScope;
import com.holdmyspot.codexunleashed.tooling.VerifyCacheSteps;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.testng.annotations.Test;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Verifies which workflow jobs the cache-step check accepts and the failure it reports for each rejected one.
 */
public final class VerifyCacheStepsTest
{
	/**
	 * The start of a job on a plain Linux runner, up to its list of steps.
	 */
	private static final String LINUX_JOB = """
		    runs-on: ubuntu-24.04
		    steps:
		""";
	/**
	 * A job whose literal matrix holds two entries on one runner, up to its list of steps.
	 */
	private static final String SHARED_RUNNER_JOB = """
		    runs-on: ${{ matrix.runner }}
		    strategy:
		      matrix:
		        include:
		          - runner: ubuntu-24.04
		            check: a
		          - runner: ubuntu-24.04
		            check: b
		    steps:
		      - uses: mlugg/setup-zig@v2
		""";
	/**
	 * A job whose literal matrix holds two bundles, up to its list of steps.
	 */
	private static final String BUNDLE_MATRIX_JOB = """
		    runs-on: ubuntu-24.04
		    strategy:
		      matrix:
		        include:
		          - bundle: a
		          - bundle: b
		    steps:
		      - uses: Swatinem/rust-cache@v2
		""";

	/**
	 * Creates the tests.
	 */
	public VerifyCacheStepsTest()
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
	 * Returns a workflow whose only job is the given block of lines, indented two spaces under {@code jobs:}.
	 *
	 * @param job the job's lines
	 * @return the workflow
	 */
	private static String workflow(String job)
	{
		return "on: push\njobs:\n  job:\n" + job;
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
			int status = VerifyCacheSteps.run(scope, arguments, workingDirectory, outStream, errStream);
			return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
		}
	}

	/**
	 * Checks a directory that holds one workflow.
	 *
	 * @param name the workflow's file name
	 * @param text the workflow
	 * @return the outcome
	 * @throws IOException if the fixture cannot be written or read
	 */
	private static Result check(String name, String text) throws IOException
	{
		try (TestDirectory directory = new TestDirectory("cache-steps-"))
		{
			directory.write(name, text);
			return run(directory.getPath(), "--workflows", directory.getPath().toString());
		}
	}

	/**
	 * Checks a directory that holds one workflow named {@code fixture.yml}.
	 *
	 * @param text the workflow
	 * @return the outcome
	 * @throws IOException if the fixture cannot be written or read
	 */
	private static Result check(String text) throws IOException
	{
		return check("fixture.yml", text);
	}

	/**
	 * Requires that the check accepted its workflows.
	 *
	 * @param result the outcome
	 */
	private static void requirePass(Result result)
	{
		requireThat(result.err(), "err").isEqualTo("");
		requireThat(result.status(), "status").isEqualTo(0);
	}

	/**
	 * Requires that the check rejected its workflows with a diagnostic.
	 *
	 * @param result   the outcome
	 * @param expected text the diagnostics must contain
	 */
	private static void requireFailure(Result result, String expected)
	{
		requireThat(result.err(), "err").contains("::error::").contains(expected);
		requireThat(result.status(), "status").isEqualTo(1);
	}

	/**
	 * A restore with a matching save passes.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void restoreWithAMatchingSavePasses() throws IOException
	{
		requirePass(check(workflow(LINUX_JOB + """
			      - run: bash .github/scripts/release-compiled-cache.sh restore a
			      - run: bash .github/scripts/release-compiled-cache.sh save a
			""")));
	}

	/**
	 * A restore without a save fails.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void restoreWithoutASaveFails() throws IOException
	{
		requireFailure(check(workflow(LINUX_JOB +
			"      - run: bash .github/scripts/release-compiled-cache.sh restore a\n")),
			"fixture.yml job job runs release-compiled-cache.sh restore but never save, and RESTORE_ONLY records no " +
				"reason");
	}

	/**
	 * The lint cache, called through a variable, needs a save.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void lintCacheCalledByVariableNeedsASave() throws IOException
	{
		requireFailure(check(workflow(LINUX_JOB + """
			      - run: |
			          cache=.github/scripts/lint-compiled-cache.sh
			          bash "$cache" restore a
			""")), "lint-compiled-cache.sh restore but never save");
	}

	/**
	 * The restore and save modes of the Cargo home action pair up.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void cargoHomeActionModesPair() throws IOException
	{
		requirePass(check(workflow(LINUX_JOB + """
			      - uses: ./.github/actions/cargo-home-cache
			        with:
			          mode: restore
			      - uses: ./.github/actions/cargo-home-cache
			        with:
			          mode: save
			""")));
	}

	/**
	 * The Cargo home action that only restores fails.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void cargoHomeActionRestoreAloneFails() throws IOException
	{
		requireFailure(check(workflow(LINUX_JOB + """
			      - uses: ./.github/actions/cargo-home-cache
			        with:
			          mode: restore
			""")), "ghcr-cargo-home-cache.sh restore but never save");
	}

	/**
	 * The final output cache pairs a restore with a publish.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void finalOutputCachePairsRestoreWithPublish() throws IOException
	{
		requirePass(check(workflow(LINUX_JOB + """
			      - run: bash package-final-output-cache.sh restore
			      - run: bash package-final-output-cache.sh publish
			""")));
	}

	/**
	 * A snapshot with Zig's cache inside the checkout fails without the exclusion.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void zigSnapshotWithoutExclusionFails() throws IOException
	{
		requireFailure(check(workflow(LINUX_JOB + """
			      - uses: mlugg/setup-zig@v2
			      - run: bash .github/scripts/release-compiled-cache.sh restore a
			      - run: bash .github/scripts/release-compiled-cache.sh save a
			""")), "never adds .zig-cache to info/exclude");
	}

	/**
	 * A snapshot with Zig's cache passes with the exclusion.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void zigSnapshotWithExclusionPasses() throws IOException
	{
		requirePass(check(workflow(LINUX_JOB + """
			      - uses: mlugg/setup-zig@v2
			      - run: printf '.zig-cache\\n' >> "$(git rev-parse --git-path info/exclude)"
			      - run: bash .github/scripts/release-compiled-cache.sh restore a
			      - run: bash .github/scripts/release-compiled-cache.sh save a
			""")));
	}

	/**
	 * A matrix whose jobs share an architecture needs a cache key that names the matrix entry.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void zigMatrixOfOneArchitectureNeedsKey() throws IOException
	{
		requireFailure(check(workflow(SHARED_RUNNER_JOB)), "without a cache-key naming the matrix entry");
	}

	/**
	 * A matrix cache key satisfies the Zig key rule.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void zigInAMatrixPassesWithAMatrixCacheKey() throws IOException
	{
		requirePass(check(workflow(SHARED_RUNNER_JOB + """
			        with:
			          cache-key: ${{ matrix.check }}
			""")));
	}

	/**
	 * A matrix of distinct runners needs no cache key.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void zigMatrixOfDistinctRunnersNeedsNoKey() throws IOException
	{
		requirePass(check(workflow("""
			    runs-on: ${{ matrix.runner }}
			    strategy:
			      matrix:
			        include:
			          - runner: ubuntu-24.04
			          - runner: ubuntu-24.04-arm
			    steps:
			      - uses: mlugg/setup-zig@v2
			""")));
	}

	/**
	 * A dynamic matrix needs a matrix cache key.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void zigInADynamicMatrixNeedsAMatrixCacheKey() throws IOException
	{
		requireFailure(check(workflow("""
			    runs-on: ubuntu-24.04
			    strategy:
			      matrix: ${{ fromJSON(needs.plan.outputs.matrix) }}
			    steps:
			      - uses: mlugg/setup-zig@v2
			""")), "without a cache-key naming the matrix entry");
	}

	/**
	 * A rust-cache step in a matrix job needs {@code save-if}.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void rustCacheInAMatrixNeedsSaveIf() throws IOException
	{
		requireFailure(check(workflow(BUNDLE_MATRIX_JOB)), "rust-cache in a matrix without save-if");
	}

	/**
	 * A rust-cache step with {@code save-if} passes.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void rustCacheInAMatrixPassesWithSaveIf() throws IOException
	{
		requirePass(check(workflow(BUNDLE_MATRIX_JOB + """
			        with:
			          save-if: ${{ matrix.bundle == 'a' }}
			""")));
	}

	/**
	 * A cache path inside the checkout fails.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void cachePathInsideTheCheckoutFails() throws IOException
	{
		requireFailure(check(workflow(LINUX_JOB + """
			      - uses: actions/cache@v4
			        with:
			          path: target
			          key: k
			""")), "caches target, a path that may lie inside the checkout");
	}

	/**
	 * Cache paths outside the checkout pass.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void cachePathOutsideTheCheckoutPasses() throws IOException
	{
		requirePass(check(workflow(LINUX_JOB + """
			      - uses: actions/cache@v4
			        with:
			          path: |
			            ~/.cache/x
			            ${{ runner.temp }}/y
			          key: k
			""")));
	}

	/**
	 * An exemption for a job that no longer restores a cache fails.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void staleRestoreOnlyExemptionFails() throws IOException
	{
		requireFailure(check("upstream-auto-release.yml", workflow(LINUX_JOB + "      - run: true\n")),
			"RESTORE_ONLY lists upstream-auto-release.yml job voice-intel, which no longer restores a cache");
	}

	/**
	 * A workflow that is not YAML fails.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void unreadableWorkflowFails() throws IOException
	{
		Result result = check("on: [unclosed\n");

		requireFailure(result, "fixture.yml cannot be read");
		requireThat(result.out(), "out").isEqualTo("Checked 0 jobs in 1 workflows" + System.lineSeparator());
	}

	/**
	 * A job that a YAML alias repeats is checked like the job the alias names.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void aliasedJobIsCheckedLikeItsAnchor() throws IOException
	{
		Result result = check("""
			on: push
			jobs:
			  first: &shared
			    runs-on: ubuntu-24.04
			    steps:
			      - run: bash release-compiled-cache.sh restore a
			  second: *shared
			""");

		requireFailure(result, "fixture.yml job second runs release-compiled-cache.sh restore but never save");
	}

	/**
	 * An alias that cannot be resolved fails instead of hiding the node it stands for.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void unresolvedAliasFails() throws IOException
	{
		requireFailure(check("on: push\njobs:\n  job: *missing\n"), "fixture.yml cannot be read");
	}

	/**
	 * An unknown option is a usage error.
	 *
	 * @throws IOException if the command cannot read an input
	 */
	@Test
	public void usageErrorExitsTwo() throws IOException
	{
		Result result = run(Path.of(""), "--bogus");

		requireThat(result.status(), "status").isEqualTo(2);
		requireThat(result.err(), "err").contains("Usage: codex-tooling verify-cache-steps [--workflows DIR]");
	}

	/**
	 * This repository's workflows pass, found from a directory inside the repository.
	 *
	 * @throws IOException if the command cannot read an input
	 */
	@Test
	public void thisRepositorysWorkflowsPass() throws IOException
	{
		Result result = run(Path.of("").toAbsolutePath());

		requirePass(result);
		requireThat(result.out(), "out").matches("Checked [1-9][0-9]* jobs in [1-9][0-9]* workflows\\R");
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
		requireFailure(run(Path.of("").toAbsolutePath().getRoot()), "no .github/workflows directory");
	}
}
