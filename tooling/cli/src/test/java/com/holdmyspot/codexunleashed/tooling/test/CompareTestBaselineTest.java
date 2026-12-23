package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.CompareTestBaseline;
import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.TestReports;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.stream.Stream;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/** Verifies deterministic baseline matching and the report comparison protocol. */
public final class CompareTestBaselineTest
{
	/** Creates a test instance. */
	public CompareTestBaselineTest()
	{
		super();
	}

	/**
	 * Separates new, fixed, unchanged and not-run failures while normalizing generated case numbers.
	 *
	 * @throws IOException if a fixture report cannot be written
	 */
	@Test public void comparesAllFourSections() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path xml = fixture.write("<testsuites><testsuite>" +
				"<testcase name='direct::test_case_1_direct' classname='bin'><failure type='failure'/></testcase>" +
				"<testcase name='new' classname='bin'><error type='exec'/></testcase>" +
				"<testcase name='fixed' classname='bin'/><testcase name='skipped' classname='bin'><skipped/>" +
				"</testcase></testsuite></testsuites>");
			TestReports.Report report = TestReports.collect(List.of(xml), TestReports.Runner.NEXTEST);
			CompareTestBaseline.Sections sections = CompareTestBaseline.compare(
				Set.of("bin direct::direct", "bin fixed", "bin missing"), report, Set.of());
			requireThat(sections.newFailures(), "new").isEqualTo(List.of("bin new"));
			requireThat(sections.fixed(), "fixed").isEqualTo(List.of("bin fixed"));
			requireThat(sections.unchanged(), "unchanged").isEqualTo(List.of("bin direct::test_case_1_direct"));
			requireThat(sections.notRun(), "notRun").isEqualTo(List.of("bin missing"));
		}
	}

	/**
	 * A baseline-failing Bazel case of a target that ran is fixed unless it fails now; only cases of targets that did not run are not run.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void bazelPassingCaseCountsAsFixedButAbsentCaseDoesNot() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path root = Files.createDirectories(fixture.root.resolve("bazel-testlogs/pkg/app/runner"));
			Files.writeString(root.resolve("test.xml"), "<testsuites><testsuite><testcase name='t'/></testsuite></testsuites>");
			Files.writeString(root.resolve("test.log"), "test suite::passes ... ok\n");
			TestReports.Report report = TestReports.collect(List.of(fixture.root.resolve("bazel-testlogs")),
				TestReports.Runner.BAZEL);
			CompareTestBaseline.Sections sections = CompareTestBaseline.compare(
				Set.of("//pkg/app:runner suite::passes", "//pkg/app:runner suite::absent",
					"//pkg/gone:runner suite::absent"), report, Set.of());
			requireThat(sections.fixed(), "fixed").isEqualTo(List.of("//pkg/app:runner suite::absent",
				"//pkg/app:runner suite::passes"));
			requireThat(sections.notRun(), "notRun").isEqualTo(List.of("//pkg/gone:runner suite::absent"));
			requireThat(report.executed().size(), "targetCount").isEqualTo(1);
		}
	}

	/**
	 * Shard results merge into one comparison against the union of the shard baselines, so a target that moved
	 * between shards is neither new nor not run, and write-baseline output stays readable by the merged reader.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void mergedShardResultsCompareAgainstUnionOfShardBaselines() throws IOException
	{
		try (Fixture fixture = new Fixture(); var scope = new DefaultToolingScope())
		{
			ByteArrayOutputStream output = new ByteArrayOutputStream();
			ByteArrayOutputStream errors = new ByteArrayOutputStream();
			PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
			PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8);
			Path baselines = fixture.root.resolve("baselines");
			// Baseline run: target //p:a fails in shard 1, //p:b passes in shard 2.
			Path logs1 = Files.createDirectories(fixture.root.resolve("b1/bazel-testlogs/p/a"));
			Files.writeString(logs1.resolve("test.xml"), "<testsuites><testcase name='t'><failure type='x'/></testcase></testsuites>");
			Path logs2 = Files.createDirectories(fixture.root.resolve("b2/bazel-testlogs/p/b"));
			Files.writeString(logs2.resolve("test.xml"), "<testsuites><testcase name='t'/></testsuites>");
			CompareTestBaseline.run(scope, new String[]{"--platform", "g-shard1", "--runner", "bazel", "--upstream-commit",
				"c", "--baseline-dir", baselines.toString(), "--write-baseline", fixture.root.resolve("b1").toString()},
				null, out, err);
			CompareTestBaseline.run(scope, new String[]{"--platform", "g-shard2", "--runner", "bazel", "--upstream-commit",
				"c", "--baseline-dir", baselines.toString(), "--write-baseline", fixture.root.resolve("b2").toString()},
				null, out, err);
			// Patched run with a different assignment: //p:a is now in shard 2 and still fails.
			Path r1 = Files.createDirectories(fixture.root.resolve("p1/bazel-testlogs/p/b"));
			Files.writeString(r1.resolve("test.xml"), "<testsuites><testcase name='t'/></testsuites>");
			Path r2 = Files.createDirectories(fixture.root.resolve("p2/bazel-testlogs/p/a"));
			Files.writeString(r2.resolve("test.xml"), "<testsuites><testcase name='t'><failure type='x'/></testcase></testsuites>");
			for (String shard : List.of("1", "2"))
				requireThat(CompareTestBaseline.run(scope, new String[]{"--runner", "bazel", "--write-results",
					fixture.root.resolve("results/shard-" + shard + "/results.json").toString(),
					fixture.root.resolve("p" + shard).toString()}, null, out, err), "shard" + shard).isEqualTo(0);
			int status = CompareTestBaseline.run(scope, new String[]{"--runner", "bazel", "--upstream-commit", "c",
				"--baseline-dir", baselines.toString(), "--baseline-prefix", "g-shard", "--merge-results",
				fixture.root.resolve("results").toString()}, null, out, err);
			requireThat(status, "mergedStatus").isEqualTo(0);
			String text = output.toString(StandardCharsets.UTF_8);
			requireThat(text, "text").contains("[new (fail the run)] 0").contains("[unchanged baseline failures] 1").
				contains("[in the baseline but not run] 0").contains("Executed tests: 2 in this run, 2 in the baseline.");
		}
	}

	/**
	 * rstest case numbers normalize on both sides, a still-failing baseline case is unchanged rather than not run, and
	 * a differently named case stays new.
	 */
	@Test public void normalizesRstestCasesOnBothSidesAndKeepsStillFailingCasesOutOfNotRun()
	{
		TestReports.Report report = new TestReports.Report(List.of(Path.of("results.json")),
			Set.of("//a:t", "//b:t"), Set.of("//a:t x::test_case_2_same",
				"//a:t x::test_case_1_other"), Set.of(), List.of(), Set.of("//b:t y::test_case_4_ok"), Set.of());
		CompareTestBaseline.Sections sections = CompareTestBaseline.compare(
			Set.of("//a:t x::same", "//b:t y::ok", "//c:t z::never"), report, Set.of());
		requireThat(sections.newFailures(), "new").isEqualTo(List.of("//a:t x::test_case_1_other"));
		requireThat(sections.unchanged(), "unchanged").isEqualTo(List.of("//a:t x::test_case_2_same"));
		requireThat(sections.fixed(), "fixed").isEqualTo(List.of("//b:t y::ok"));
		requireThat(sections.notRun(), "notRun").isEqualTo(List.of("//c:t z::never"));
	}

	/**
	 * Related failures are known without adding them to the primary baseline's not-run section.
	 *
	 * @throws IOException if a fixture report cannot be written
	 */
	@Test public void relatedFailuresDoNotBecomeNewOrNotRun() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path xml = fixture.write("<testsuites><testcase name='b' classname='bin'><failure/></testcase>" +
				"</testsuites>");
			TestReports.Report report = TestReports.collect(List.of(xml), TestReports.Runner.NEXTEST);
			CompareTestBaseline.Sections sections = CompareTestBaseline.compare(Set.of("bin a"), report,
				Set.of("bin b", "bin c"));
			requireThat(sections.newFailures(), "relatedKnown").isEmpty();
			requireThat(sections.unchanged(), "relatedUnchanged").isEqualTo(List.of("bin b"));
			requireThat(sections.notRun(), "primaryOnlyNotRun").isEqualTo(List.of("bin a"));
		}
	}

	/** Drops case number prefixes and leading underscores at every generated segment. */
	@Test public void normalizesEveryCaseSegment()
	{
		requireThat(CompareTestBaseline.matchingKey("bin::test_case_7__direct::test_case_3__child"),
			"normalized").isEqualTo("bin::direct::child");
	}

	/**
	 * Retains the exact baseline schema, key order, indentation, sorted arrays and final newline.
	 *
	 * @throws IOException if fixture or baseline IO fails
	 */
	@Test public void writesCanonicalBaselineBytes() throws IOException
	{
		try (Fixture fixture = new Fixture(); var scope = new DefaultToolingScope())
		{
			Path xml = fixture.write("<testsuites><testcase name='z' classname='bin'><failure type='test failure'/>" +
				"</testcase><testcase name='a' classname='bin'><failure type='test timeout'/>" +
				"</testcase></testsuites>");
			TestReports.Report report = TestReports.collect(List.of(xml), TestReports.Runner.NEXTEST);
			Path target = fixture.root.resolve("out/baseline.json");
			CompareTestBaseline.writeBaseline(scope, target, "commit", "linux", "nextest", report);
			String expected = """
				{
				  "failed": [
				    "bin z"
				  ],
				  "platform": "linux",
				  "runner": "nextest",
				  "tests_executed": 2,
				  "timed_out": [
				    "bin a"
				  ],
				  "upstream_commit": "commit"
				}
				""";
			requireThat(Files.readString(target), "goldenBaseline").isEqualTo(expected);
		}
	}

	/**
	 * Preserves write/compare command statuses and appends the same fenced comparison sections.
	 *
	 * @throws IOException if fixture or summary IO fails
	 */
	@Test public void commandComparesAndWritesExplicitSummary() throws IOException
	{
		try (Fixture fixture = new Fixture(); var scope = new DefaultToolingScope())
		{
			Path original = fixture.write("original.xml", "<testsuites><testcase name='old' classname='bin'>" +
				"<failure type='test failure'/></testcase></testsuites>");
			Path patched = fixture.write("patched.xml", "<testsuites><testcase name='old' classname='bin'/>" +
				"<testcase name='new' classname='bin'><failure/></testcase></testsuites>");
			Path baselines = fixture.root.resolve("baselines");
			ByteArrayOutputStream output = new ByteArrayOutputStream();
			try (PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
				PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8))
			{
				int status = CompareTestBaseline.run(scope, new String[]{"--platform", "linux", "--upstream-commit", "commit",
					"--baseline-dir", baselines.toString(), "--write-baseline", original.toString()}, null, out, err);
				requireThat(status, "writeStatus").isEqualTo(0);
			}
			Path summary = fixture.root.resolve("summary.md");
			try (PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
				PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8))
			{
				int status = CompareTestBaseline.run(scope, new String[]{"--platform", "linux", "--upstream-commit", "commit",
					"--baseline-dir", baselines.toString(), patched.toString()}, summary, out, err);
				requireThat(status, "newFailureStatus").isEqualTo(1);
			}
			requireThat(output.toString(StandardCharsets.UTF_8), "sections").contains(
				"[new (fail the run)] 1" + System.lineSeparator() + "    bin new");
			requireThat(Files.readString(summary), "summarySections").isEqualTo(
				"### Test baseline comparison\n\n```\n" +
				"Scanned 1 report file(s): 2 test(s) executed, 1 failing or timed out.\n" +
				"[new (fail the run)] 1\n" +
				"    bin new\n" +
				"[fixed relative to the baseline] 1\n" +
				"    bin old\n" +
				"[unchanged baseline failures] 0\n" +
				"[in the baseline but not run] 0\n" +
				"Executed tests: 2 in this run, 1 in the baseline.\n```\n");
		}
	}

	/** Fails a patched run that executed fewer than the threshold share of the baseline's tests. */
	@Test public void failsWhenFarFewerTestsExecuted()
	{
		requireThat(CompareTestBaseline.checkExecutedCount(100, 98, 98.0).isPresent(), "atThreshold").isFalse();
		requireThat(CompareTestBaseline.checkExecutedCount(100, 97, 98.0).orElseThrow(), "below").contains("97").
			contains("100");
		requireThat(CompareTestBaseline.checkExecutedCount(100, 50, 40.0).isPresent(), "configurable").isFalse();
	}

	/**
	 * The command exits nonzero and prints both counts when the executed count falls below the threshold.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void commandFailsOnShortfallAndHonorsThreshold() throws IOException
	{
		try (Fixture fixture = new Fixture(); var scope = new DefaultToolingScope())
		{
			Path original = fixture.write("original.xml", "<testsuites><testcase name='a' classname='bin'/>" +
				"<testcase name='b' classname='bin'/><testcase name='c' classname='bin'/></testsuites>");
			Path patched = fixture.write("patched.xml", "<testsuites><testcase name='a' classname='bin'/>" +
				"</testsuites>");
			Path baselines = fixture.root.resolve("baselines");
			ByteArrayOutputStream output = new ByteArrayOutputStream();
			ByteArrayOutputStream errors = new ByteArrayOutputStream();
			try (PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
				PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8))
			{
				CompareTestBaseline.run(scope, new String[]{"--platform", "linux", "--upstream-commit", "commit",
					"--baseline-dir", baselines.toString(), "--write-baseline", original.toString()}, null, out, err);
				int status = CompareTestBaseline.run(scope, new String[]{"--platform", "linux", "--upstream-commit",
					"commit", "--baseline-dir", baselines.toString(), patched.toString()}, null, out, err);
				requireThat(status, "shortfallStatus").isEqualTo(1);
				requireThat(output.toString(StandardCharsets.UTF_8), "counts").contains(
					"Executed tests: 1 in this run, 3 in the baseline.");
				status = CompareTestBaseline.run(scope, new String[]{"--platform", "linux", "--upstream-commit",
					"commit", "--baseline-dir", baselines.toString(), "--min-executed-percent", "30",
					patched.toString()}, null, out, err);
				requireThat(status, "relaxedStatus").isEqualTo(0);
			}
		}
	}

	/** Cached targets with a BEP test summary but no materialized report count as executed; skipped ones do not. */
	@Test public void bepCountsCachedTargetsAsExecutedAndExcludesSkipped() throws IOException
	{
		try (Fixture fixture = new Fixture(); var scope = new DefaultToolingScope())
		{
			ByteArrayOutputStream output = new ByteArrayOutputStream();
			PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
			Path logs = Files.createDirectories(fixture.root.resolve("bazel-testlogs/p/a"));
			Files.writeString(logs.resolve("test.xml"), "<testsuites><testcase name='t'/></testsuites>");
			Path bep = fixture.write("bep.json",
				"{\"id\":{\"testSummary\":{\"label\":\"//p:a\"}}}\n" +
				"{\"id\":{\"testSummary\":{\"label\":\"//p:cached\"}}}\n" +
				"{\"id\":{\"testSummary\":{\"label\":\"//p:skip\"}},\"aborted\":{\"reason\":\"SKIPPED\"}}\n");
			Path results = fixture.root.resolve("results.json");
			int status = CompareTestBaseline.run(scope, new String[]{"--runner", "bazel", "--bep", bep.toString(),
				"--write-results", results.toString(), fixture.root.resolve("bazel-testlogs").toString()}, null, out,
				out);
			requireThat(status, "status").isEqualTo(0);
			String text = Files.readString(results);
			requireThat(text, "results").contains("//p:cached").contains("//p:a").doesNotContain("//p:skip");
		}
	}

	/**
	 * A run passes when its reports, taken together, hold every test that the inventory selects.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void passesWhenReportsHoldSelectedTests() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path first = fixture.write("first.xml",
				"<testsuites><testcase classname='codex-core' name='a'/></testsuites>");
			Path second = fixture.write("second.xml",
				"<testsuites><testcase classname='codex-core::all' name='suite::b'/></testsuites>");
			Path inventory = fixture.write("inventory.json", """
				{"rust-suites": {
				  "codex-core": {"testcases": {"a": {"ignored": false, "filter-match": {"status": "matches"}}}},
				  "codex-core::all": {"testcases": {"suite::b": {"ignored": false, "filter-match": {"status": "matches"}}}}
				}}
				""");
			Comparison comparison = compareWithInventory(fixture, inventory, first, second);
			requireThat(comparison.status(), "status").isEqualTo(0);
			requireThat(comparison.output(), "output").
				contains("Inventory check: all 2 selected test(s) are reported.");
		}
	}

	/**
	 * A selected test that no report holds fails the run and is named, although the executed count matches the
	 * baseline.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void failsWhenSelectedTestIsUnreported() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='codex-core' name='a'/></testsuites>");
			Path inventory = fixture.write("inventory.json", """
				{"rust-suites": {"codex-core": {"testcases": {
				  "a": {"ignored": false, "filter-match": {"status": "matches"}},
				  "b": {"ignored": false, "filter-match": {"status": "matches"}}
				}}}}
				""");
			Comparison comparison = compareWithInventory(fixture, inventory, report);
			requireThat(comparison.status(), "status").isEqualTo(1);
			requireThat(comparison.output(), "output").contains(
				"Inventory check: 1 of 2 selected test(s) are missing from the reports." + System.lineSeparator() +
					"    codex-core b");
			requireThat(comparison.errors(), "errors").contains("1 of 2 selected test(s) are missing");
		}
	}

	/**
	 * Ignored tests, tests that the run's filter or partition excludes and suites that nextest did not list are not
	 * required.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void ignoredAndFilteredTestsAreNotRequired() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='codex-core' name='a'/></testsuites>");
			Path inventory = fixture.write("inventory.json", """
				{"rust-suites": {
				  "codex-core": {"testcases": {
				    "a": {"ignored": false, "filter-match": {"status": "matches"}},
				    "ignored": {"ignored": true, "filter-match": {"status": "mismatch", "reason": "ignored"}},
				    "ignored_but_matching": {"ignored": true, "filter-match": {"status": "matches"}},
				    "filtered": {"ignored": false, "filter-match": {"status": "mismatch", "reason": "expression"}}
				  }},
				  "codex-tui": {"status": "skipped", "testcases": {}}
				}}
				""");
			Comparison comparison = compareWithInventory(fixture, inventory, report);
			requireThat(comparison.status(), "status").isEqualTo(0);
			requireThat(comparison.output(), "output").
				contains("Inventory check: all 1 selected test(s) are reported.");
		}
	}

	/**
	 * A test that failed or that its report marks as skipped is reported.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void failedAndSkippedTestsAreReported() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='codex-core' name='failed'>" +
				"<failure type='test failure'/></testcase><testcase classname='codex-core' name='skipped'><skipped/>" +
				"</testcase></testsuites>");
			Path inventory = fixture.write("inventory.json", """
				{"rust-suites": {"codex-core": {"testcases": {
				  "failed": {"ignored": false, "filter-match": {"status": "matches"}},
				  "skipped": {"ignored": false, "filter-match": {"status": "matches"}}
				}}}}
				""");
			Comparison comparison = compareWithInventory(fixture, inventory, report);
			requireThat(comparison.status(), "status").isEqualTo(0);
			requireThat(comparison.output(), "output").
				contains("Inventory check: all 2 selected test(s) are reported.");
		}
	}

	/**
	 * The list of unreported tests stops after 50 names and states how many more there are.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void capsTheListOfUnreportedTests() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='bin' name='t00'/></testsuites>");
			StringJoiner testcases = new StringJoiner(",");
			for (int index = 0; index < 60; ++index)
			{
				testcases.add("""
					"t%02d": {"ignored": false, "filter-match": {"status": "matches"}}""".formatted(index));
			}
			Path inventory = fixture.write("inventory.json",
				"{\"rust-suites\": {\"bin\": {\"testcases\": {" + testcases + "}}}}");
			Comparison comparison = compareWithInventory(fixture, inventory, report);
			requireThat(comparison.status(), "status").isEqualTo(1);
			requireThat(comparison.output(), "output").contains("59 of 60 selected test(s) are missing").
				contains("    bin t50" + System.lineSeparator() + "    ... and 9 more").doesNotContain("bin t51");
		}
	}

	/**
	 * Provides inventories that cannot show which tests a run had to report.
	 *
	 * @return one unusable inventory document per row
	 */
	@DataProvider
	public Object[][] unusableInventories()
	{
		// Not a JSON document.
		List<String> unparsable = List.of("", "error: list failed");
		// A document without the fields that decide whether a test is selected.
		List<String> malformed = List.of("[]", "{}", """
			{"rust-suites": []}""", """
			{"rust-suites": {"bin": {}}}""", """
			{"rust-suites": {"bin": {"testcases": {"a": {"filter-match": {"status": "matches"}}}}}}""", """
			{"rust-suites": {"bin": {"testcases": {"a": {"ignored": "false",
			"filter-match": {"status": "matches"}}}}}}""", """
			{"rust-suites": {"bin": {"testcases": {"a": {"ignored": false}}}}}""", """
			{"rust-suites": {"bin": {"testcases": {"a": {"ignored": false, "filter-match": {"status": "new"}}}}}}""");
		// Well-formed, but it selects no test, so every run would pass it.
		List<String> selectingNothing = List.of("""
			{"rust-suites": {}}""", """
			{"rust-suites": {"bin": {"testcases": {"a": {"ignored": true,
			"filter-match": {"status": "mismatch", "reason": "ignored"}}}}}}""");
		return Stream.of(unparsable, malformed, selectingNothing).flatMap(List::stream).
			map(document -> new Object[]{document}).toArray(Object[][]::new);
	}

	/**
	 * A malformed or empty inventory fails the command.
	 *
	 * @param document the inventory's content
	 * @throws IOException expected, naming the inventory
	 */
	@Test(dataProvider = "unusableInventories", expectedExceptions = IOException.class,
		expectedExceptionsMessageRegExp = ".*inventory\\.json.*")
	public void rejectsUnusableInventory(String document) throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='bin' name='a'/></testsuites>");
			compareWithInventory(fixture, fixture.write("inventory.json", document), report);
		}
	}

	/**
	 * An absent inventory fails the command and says how to produce one.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void failsWhenInventoryIsAbsent() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='bin' name='a'/></testsuites>");
			Comparison comparison = compareWithInventory(fixture, fixture.root.resolve("inventory.json"), report);
			requireThat(comparison.status(), "status").isEqualTo(2);
			requireThat(comparison.errors(), "errors").contains("inventory.json").
				contains("cargo nextest list --message-format json");
		}
	}

	/**
	 * The command refuses an inventory where it does not check one, rather than ignoring it.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void refusesInventoryOutsideNextestComparison() throws IOException
	{
		try (Fixture fixture = new Fixture(); var scope = new DefaultToolingScope())
		{
			String report = fixture.write("<testsuites><testcase classname='bin' name='a'/></testsuites>").toString();
			String inventory = fixture.root.resolve("inventory.json").toString();
			String baselines = fixture.root.resolve("baselines").toString();
			PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
			List<String[]> refused = List.of(
				new String[]{"--platform", "linux", "--upstream-commit", "c", "--baseline-dir", baselines,
					"--write-baseline", "--inventory", inventory, report},
				new String[]{"--write-results", fixture.root.resolve("results.json").toString(), "--inventory", inventory,
					report},
				new String[]{"--runner", "bazel", "--upstream-commit", "c", "--baseline-prefix", "g", "--merge-results",
					baselines, "--inventory", inventory},
				new String[]{"--platform", "linux", "--runner", "bazel", "--upstream-commit", "c", "--inventory", inventory,
					report},
				new String[]{"--platform", "linux", "--upstream-commit", "c", "--inventory", inventory, "--inventory",
					inventory, report});
			for (String[] arguments : refused)
			{
				requireThat(CompareTestBaseline.run(scope, arguments, null, sink, sink), "status").
					withContext(String.join(" ", arguments), "arguments").isEqualTo(2);
			}
		}
	}

	/**
	 * Without a baseline, a run passes when its reports hold every selected test. A test that failed is reported, and its
	 * failure does not fail this check.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void passesWithoutBaselineWhenTestsAreReported() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='bin' name='a'>" +
				"<failure type='test failure'/></testcase></testsuites>");
			Path inventory = fixture.write("inventory.json", """
				{"rust-suites": {"bin": {"testcases": {"a": {"ignored": false, "filter-match": {"status": "matches"}}}}}}
				""");
			Path summary = fixture.root.resolve("summary.md");
			Comparison comparison = runCommand(summary, "--no-baseline", "--inventory", inventory.toString(),
				report.toString());
			requireThat(comparison.status(), "status").isEqualTo(0);
			requireThat(comparison.output(), "output").contains("1 test(s) executed, 1 failing or timed out.").
				contains("Inventory check: all 1 selected test(s) are reported.");
			requireThat(Files.readString(summary), "summary").contains("### Test inventory check").
				contains("Inventory check: all 1 selected test(s) are reported.");
		}
	}

	/**
	 * Without a baseline, a selected test that no report holds fails the run and is named.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void failsWithoutBaselineWhenTestIsUnreported() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='bin' name='a'/></testsuites>");
			Path inventory = fixture.write("inventory.json", """
				{"rust-suites": {"bin": {"testcases": {
				  "a": {"ignored": false, "filter-match": {"status": "matches"}},
				  "b": {"ignored": false, "filter-match": {"status": "matches"}}
				}}}}
				""");
			Comparison comparison = runCommand(null, "--no-baseline", "--inventory", inventory.toString(),
				report.toString());
			requireThat(comparison.status(), "status").isEqualTo(1);
			requireThat(comparison.output(), "output").contains(
				"Inventory check: 1 of 2 selected test(s) are missing from the reports." + System.lineSeparator() +
					"    bin b");
			requireThat(comparison.errors(), "errors").contains("1 of 2 selected test(s) are missing");
		}
	}

	/**
	 * Without a baseline, an absent inventory fails the command and says how to produce one.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void failsWithoutBaselineWhenInventoryIsAbsent() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			Path report = fixture.write("<testsuites><testcase classname='bin' name='a'/></testsuites>");
			Comparison comparison = runCommand(null, "--no-baseline", "--inventory",
				fixture.root.resolve("inventory.json").toString(), report.toString());
			requireThat(comparison.status(), "status").isEqualTo(2);
			requireThat(comparison.errors(), "errors").contains("No test inventory at").contains("inventory.json").
				contains("cargo nextest list --message-format json");
		}
	}

	/**
	 * The command refuses {@code --no-baseline} without an inventory or reports, and with any option that only a baseline
	 * comparison or a results file uses, rather than ignoring either.
	 *
	 * @throws IOException if fixture IO fails
	 */
	@Test public void refusesUnusableNoBaselineArguments() throws IOException
	{
		try (Fixture fixture = new Fixture())
		{
			String report = fixture.write("<testsuites><testcase classname='bin' name='a'/></testsuites>").toString();
			String inventory = fixture.write("inventory.json", """
				{"rust-suites": {"bin": {"testcases": {"a": {"ignored": false, "filter-match": {"status": "matches"}}}}}}
				""").toString();
			String other = fixture.root.resolve("other").toString();
			List<List<String>> refused = new ArrayList<>(List.of(
				List.of("--no-baseline", report),
				List.of("--no-baseline", "--inventory", inventory),
				List.of("--no-baseline", "--inventory", inventory, "--write-baseline", report),
				List.of("--no-baseline", "--inventory", inventory, "--runner", "bazel", report)));
			for (String option : List.of("--platform", "--related-platform", "--upstream-commit", "--baseline-dir",
				"--output", "--write-results", "--merge-results", "--baseline-prefix", "--bep", "--min-executed-percent"))
			{
				String value;
				if (option.equals("--min-executed-percent"))
					value = "98";
				else
					value = other;
				refused.add(List.of("--no-baseline", "--inventory", inventory, option, value, report));
			}
			for (List<String> arguments : refused)
			{
				Comparison comparison = runCommand(null, arguments.toArray(String[]::new));
				requireThat(comparison.status(), "status").withContext(arguments, "arguments").isEqualTo(2);
				requireThat(comparison.errors(), "errors").withContext(arguments, "arguments").
					contains("--no-baseline --inventory FILE PATH...");
			}
		}
	}

	/**
	 * The observable result of one comparison command.
	 *
	 * @param status the command's exit status
	 * @param output its standard output
	 * @param errors its standard error
	 */
	private record Comparison(int status, String output, String errors)
	{
	}

	/**
	 * Records a baseline from the reports, so that only the inventory check can fail the comparison, then compares the
	 * same reports with it under the inventory.
	 *
	 * @param fixture   owner of the baseline directory
	 * @param inventory the test list in the format of {@code cargo nextest list --message-format json}
	 * @param reports   the run's JUnit reports
	 * @return the comparison's result
	 * @throws IOException if the command cannot read its inputs
	 */
	private static Comparison compareWithInventory(Fixture fixture, Path inventory, Path... reports)
		throws IOException
	{
		String baselines = fixture.root.resolve("baselines").toString();
		List<String> record = new ArrayList<>(List.of("--platform", "linux", "--upstream-commit", "commit",
			"--baseline-dir", baselines, "--write-baseline"));
		List<String> compare = new ArrayList<>(List.of("--platform", "linux", "--upstream-commit", "commit",
			"--baseline-dir", baselines, "--inventory", inventory.toString()));
		for (Path report : reports)
		{
			record.add(report.toString());
			compare.add(report.toString());
		}
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		ByteArrayOutputStream errors = new ByteArrayOutputStream();
		try (var scope = new DefaultToolingScope();
			PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
			PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8))
		{
			PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
			requireThat(CompareTestBaseline.run(scope, record.toArray(String[]::new), null, sink, err), "recorded").
				isEqualTo(0);
			int status = CompareTestBaseline.run(scope, compare.toArray(String[]::new), null, out, err);
			return new Comparison(status, output.toString(StandardCharsets.UTF_8),
				errors.toString(StandardCharsets.UTF_8));
		}
	}

	/**
	 * Runs one command and captures what it writes.
	 *
	 * @param summary   the workflow summary file, or {@code null} for none
	 * @param arguments the command's arguments
	 * @return the command's result
	 * @throws IOException if the command cannot read its inputs
	 */
	private static Comparison runCommand(Path summary, String... arguments) throws IOException
	{
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		ByteArrayOutputStream errors = new ByteArrayOutputStream();
		try (var scope = new DefaultToolingScope();
			PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
			PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8))
		{
			int status = CompareTestBaseline.run(scope, arguments, summary, out, err);
			return new Comparison(status, output.toString(StandardCharsets.UTF_8),
				errors.toString(StandardCharsets.UTF_8));
		}
	}

	/** Owns one temporary report. */
	private static final class Fixture implements AutoCloseable
	{
		/** Directory containing this test's reports and baselines. */
		private final Path root;
		/**
		 * Creates a fixture-owned temporary directory.
		 *
		 * @throws IOException if temporary storage cannot be created
		 */
		private Fixture() throws IOException
		{
			root = Files.createTempDirectory("baseline-");
		}
		/**
		 * Writes the default JUnit report.
		 *
		 * @param value report XML
		 * @return written report path
		 * @throws IOException if the report cannot be written
		 */
		private Path write(String value) throws IOException
		{
			return Files.writeString(root.resolve("junit.xml"), value);
		}
		/**
		 * Writes fixture content under the supplied name.
		 *
		 * @param name fixture filename
		 * @param value report or baseline content
		 * @return written file path
		 * @throws IOException if the file cannot be written
		 */
		private Path write(String name, String value) throws IOException
		{
			return Files.writeString(root.resolve(name), value);
		}
		/**
		 * Removes fixture files in reverse path order.
		 *
		 * @throws IOException if a fixture file cannot be deleted
		 */
		@Override public void close() throws IOException
		{
			try (java.util.stream.Stream<Path> files = Files.walk(root))
			{
				for (Path path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
			}
		}
	}
}
