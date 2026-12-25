package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Finds CI jobs that lack protection against runner memory exhaustion.
 * <p>
 * Every job must run the {@code oom-guard} action before any heavy step, directly or through the local reusable
 * workflow it calls. A heavy step compiles, links, tests or lints Rust or C/C++. A job with such a step must also size
 * its build to the runner with {@code fit-build-resources.sh} or {@code fit-linux-build-memory.sh} before that step,
 * and run a heavy step under {@code run-memory-limited.sh}, directly or through a repository script that does, unless
 * its registration records why it cannot.
 */
public final class VerifyOomProtection
{
	/**
	 * The command name.
	 */
	public static final String NAME = "verify-oom-protection";
	/**
	 * The command's argument form.
	 */
	private static final String USAGE = "Usage: codex-tooling " + NAME + " [--workflows DIR] [--table]";
	/**
	 * The path that a step which runs the guard action uses.
	 */
	private static final String GUARD_ACTION = ".github/actions/oom-guard";
	/**
	 * A script line that sizes a build to the runner.
	 */
	private static final Pattern SIZING = pattern(
		"fit-build-resources\\.sh[\"']?\\s+apply\\b|fit-linux-build-memory\\.sh");
	/**
	 * A script line that runs its command under the memory limit.
	 */
	private static final Pattern WRAPPER = pattern("run-memory-limited\\.sh|MEMORY_LIMITER");
	/**
	 * A command that compiles, links, tests or lints Rust or C/C++. Cargo, CMake and Bazel match where a command
	 * starts, so a version print or a quoted mention does not match.
	 */
	private static final Pattern HEAVY_COMMAND = pattern(
		"^(?:\\w+=\\S*\\s+)*(?:sudo\\s+|exec\\s+|time\\s+|timeout\\s+\\S+\\s+)*(?:" +
		"cargo(?:\\s+\\+\\S+)?\\s+(?:build|test|nextest\\s+(?:run|archive)|clippy|check|run|install|zigbuild|llvm-cov)\\b" +
		"|cargo-nextest\\s+nextest\\s+(?:run|archive)\\b|bazelisk?\\s+(?:build|test|run)\\b" +
		"|cmake\\s+(?:-S|-B|--build)\\b|make\\s+-|rustc\\s+\\S*\\.rs\\b)");
	/**
	 * A repository build or test script, which compiles or tests wherever a line names it.
	 */
	private static final Pattern HEAVY_SCRIPT = pattern(
		"build-upstream-release\\.sh|codex-voice-runtime\\.sh[\"']?\\s+build|macos-nextest\\.sh[\"']?\\s+run" +
		"|run-windows-selected-test\\.sh[\"']?\\s+run|run-linux-extra-tests\\.sh|run-argument-comment-lint");
	/**
	 * A command that names a script without running it.
	 */
	private static final Pattern NOT_RUN = pattern("^(?:cp|mv|chmod|cat|ls|sha256sum|shasum|install|rm|printf|echo)\\s");
	/**
	 * An action that compiles, local or from upstream's checkout.
	 */
	private static final Pattern HEAVY_USES = pattern(
		"\\.github/actions/(?:build-codex-packages|build-cargo-package-binaries)$");
	/**
	 * A script file's name in a script line.
	 */
	private static final Pattern SCRIPT_NAME = pattern("[\\w.-]+\\.(?:sh|py)\\b");
	/**
	 * A backslash at the end of a line, which continues the command on the next one.
	 */
	private static final Pattern CONTINUATION = pattern("\\\\\n\\s*");
	/**
	 * The reason why a job that builds with upstream's composite action is not wrapped.
	 */
	private static final String UPSTREAM_ACTION = "Upstream's composite action runs Cargo itself, so " +
		"run-memory-limited.sh cannot wrap it; sizing caps Cargo's jobs and adds paging capacity before it runs";
	/**
	 * Every job of this repository that compiles, links, tests or lints Rust or C/C++. The value is empty when the job
	 * runs its heavy steps under {@code run-memory-limited.sh}, and otherwise the reason it cannot. A heavy job that is
	 * missing here fails the check, so a new one must be classified, and so does an entry whose job does not exist.
	 */
	private static final Map<WorkflowFiles.JobKey, String> HEAVY_JOBS = heavyJobs();

	/**
	 * Prevents construction.
	 */
	private VerifyOomProtection()
	{
	}

	/**
	 * Checks every job of every {@code *.yml} workflow in a directory against this repository's registered heavy jobs.
	 *
	 * @param scope            the scope that owns the workflow parser
	 * @param arguments        any of {@code --workflows DIR}, to check another directory than that of the repository
	 *                         that contains {@code workingDirectory}, and {@code --table}, to print a Markdown table of
	 *                         every job. The repository of {@code DIR} is the directory two levels above it
	 * @param workingDirectory the absolute directory against which relative paths resolve
	 * @param out              receives the table, if requested, and the number of jobs that pass
	 * @param err              receives an {@code ::error::} line per problem
	 * @return 0 if every job is protected; 1 if a job lacks protection, a registered job does not exist, the workflows
	 *         cannot be read or no workflow directory is found; 2 for invalid arguments
	 * @throws IOException if a workflow or script cannot be read
	 */
	public static int run(ToolingScope scope, String[] arguments, Path workingDirectory, PrintStream out,
		PrintStream err) throws IOException
	{
		boolean showTable = false;
		Path directory = null;
		for (int index = 0; index < arguments.length; index += 1)
		{
			if (arguments[index].equals("--table"))
				showTable = true;
			else if (arguments[index].equals("--workflows") && index + 1 < arguments.length)
			{
				index += 1;
				directory = canonicalize(workingDirectory.resolve(arguments[index]));
			}
			else
			{
				err.println(USAGE);
				return 2;
			}
		}
		if (directory == null)
		{
			Optional<Path> found = WorkflowFiles.findDefaultDirectory(workingDirectory);
			if (found.isEmpty())
			{
				err.println(WorkflowFiles.describeMissingDirectory(workingDirectory));
				return 1;
			}
			directory = found.get();
		}
		List<JobProtection> jobs;
		try
		{
			jobs = verify(scope, directory.getParent().getParent(), directory, HEAVY_JOBS);
		}
		catch (IllegalArgumentException | JacksonException failure)
		{
			err.println("::error::cannot read the workflows: " + failure.getMessage());
			return 1;
		}
		return report(jobs, showTable, out, err);
	}

	/**
	 * Returns the protection of every job of a directory's workflows.
	 *
	 * @param scope      the scope that owns the workflow parser
	 * @param repository the repository's root, which holds the scripts and against which called workflows resolve
	 * @param workflows  the workflow directory, inside the repository
	 * @param heavyJobs  the registered heavy jobs, mapped to the reason each cannot run under the memory limit, or to an
	 *                   empty string if it does
	 * @return the jobs ordered by workflow, followed by one entry for each registered job that does not exist
	 * @throws IllegalArgumentException if a workflow has no jobs, calls itself, or has a job or step that is not a
	 *                                  mapping
	 * @throws JacksonException         if a workflow is not one YAML document
	 * @throws IOException              if a workflow or script cannot be read
	 */
	public static List<JobProtection> verify(ToolingScope scope, Path repository, Path workflows,
		Map<WorkflowFiles.JobKey, String> heavyJobs) throws IOException
	{
		Map<String, JsonNode> parsed = new LinkedHashMap<>();
		for (Path path : WorkflowFiles.list(workflows))
		{
			JsonNode jobs = WorkflowFiles.read(scope, path).path("jobs");
			if (!jobs.isObject())
				throw new IllegalArgumentException(path.getFileName() + " has no jobs");
			parsed.put(repository.relativize(path).toString().replace('\\', '/'), jobs);
		}
		Resolution resolution = new Resolution(repository, parsed, heavyJobs);
		for (String workflow : parsed.keySet())
			resolution.resolve(workflow, List.of());
		List<JobProtection> jobs = new ArrayList<>();
		for (List<JobProtection> workflowJobs : new TreeMap<>(resolution.results).values())
			jobs.addAll(workflowJobs);
		addMissingJobs(jobs, heavyJobs);
		return jobs;
	}

	/**
	 * Returns a Markdown table with one row per job.
	 *
	 * @param jobs the jobs
	 * @return the table, with lines separated by newlines and no trailing newline
	 */
	public static String table(List<JobProtection> jobs)
	{
		StringJoiner lines = new StringJoiner("\n");
		lines.add("| Workflow | Job | Guard | Compiles or tests | Sizing | Memory-limited wrapper | Verdict |");
		lines.add("| --- | --- | --- | --- | --- | --- | --- |");
		for (JobProtection job : jobs)
			lines.add(row(job));
		return lines.toString();
	}

	/**
	 * Compiles a regular expression whose character classes cover Unicode.
	 *
	 * @param expression the regular expression
	 * @return the pattern
	 */
	private static Pattern pattern(String expression)
	{
		return Pattern.compile(expression, Pattern.UNICODE_CHARACTER_CLASS);
	}

	/**
	 * Returns this repository's registered heavy jobs.
	 *
	 * @return the jobs and reasons
	 */
	private static Map<WorkflowFiles.JobKey, String> heavyJobs()
	{
		Map<WorkflowFiles.JobKey, String> jobs = new TreeMap<>();
		register(jobs, "baseline-argument-comment-lint.yml", "", "package");
		register(jobs, "baseline-linux-extra-tests.yml", "", "test");
		register(jobs, "baseline-linux-focused-runtime.yml", "The retained remote-session client builds and runs the " +
			"test through its own shell, outside any command this workflow starts; sizing caps Cargo's jobs and adds " +
			"swap for it", "test");
		register(jobs, "baseline-linux-tests.yml", "", "archive", "shard");
		register(jobs, "baseline-macos-focused-runtime.yml", "", "test");
		register(jobs, "baseline-macos-lints.yml", "", "clippy");
		register(jobs, "baseline-macos-tests.yml", "", "archive", "shard");
		register(jobs, "baseline-package-smoke.yml", UPSTREAM_ACTION, "package");
		register(jobs, "baseline-platform-lints.yml", "", "clippy", "regenerate");
		register(jobs, "baseline-release-builds.yml", "", "build");
		register(jobs, "baseline-release-followup.yml", "", "build");
		register(jobs, "baseline-sandbox-fixture.yml", "", "probe");
		register(jobs, "baseline-windows-focused-runtime.yml", "", "test");
		register(jobs, "baseline-windows-lints.yml", "", "clippy");
		register(jobs, "baseline-windows-tests.yml", "", "archive", "shard");
		register(jobs, "diagnose-cargo-fingerprints.yml", "", "diagnose");
		register(jobs, "reproduce-release.yml", "", "compile", "reproduce");
		register(jobs, "upstream-auto-release.yml", "", "compile", "package", "voice-intel");
		register(jobs, "upstream-auto-release.yml", UPSTREAM_ACTION, "package-intel");
		register(jobs, "buildbuddy-voice-trial.yml", "", "build", "build-from-cache");
		return jobs;
	}

	/**
	 * Registers jobs of one workflow that share a reason.
	 *
	 * @param jobs     receives the entries
	 * @param workflow the workflow file's name
	 * @param reason   why the jobs cannot run under the memory limit, or an empty string if they do
	 * @param names    the jobs' identifiers
	 */
	private static void register(Map<WorkflowFiles.JobKey, String> jobs, String workflow, String reason,
		String... names)
	{
		for (String name : names)
			jobs.put(new WorkflowFiles.JobKey(workflow, name), reason);
	}

	/**
	 * Returns a path with its symbolic links resolved, if it exists, and without redundant components.
	 *
	 * @param path the absolute path
	 * @return the canonical path
	 * @throws IOException if an existing path cannot be resolved
	 */
	private static Path canonicalize(Path path) throws IOException
	{
		if (Files.exists(path))
			return path.toRealPath();
		return path.normalize();
	}

	/**
	 * Prints the problems, the table if requested, and the totals.
	 *
	 * @param jobs      the verified jobs
	 * @param showTable indicates whether to print the table
	 * @param out       receives the table and totals
	 * @param err       receives the problems
	 * @return 1 if a job has a problem, otherwise 0
	 */
	private static int report(List<JobProtection> jobs, boolean showTable, PrintStream out, PrintStream err)
	{
		int failures = 0;
		for (JobProtection job : jobs)
		{
			if (job.problems().isEmpty())
				continue;
			failures += 1;
			for (String problem : job.problems())
				err.println("::error::" + fileName(job.workflow()) + " job " + job.name() + " " + problem);
		}
		if (showTable)
			table(jobs).lines().forEach(out::println);
		long workflows = jobs.stream().map(JobProtection::workflow).distinct().count();
		out.println("Verified " + (jobs.size() - failures) + " of " + jobs.size() + " jobs in " + workflows +
			" workflows");
		if (failures == 0)
			return 0;
		return 1;
	}

	/**
	 * Adds a failing entry for each registered job that no workflow holds.
	 *
	 * @param jobs      the existing jobs, which receives the entries
	 * @param heavyJobs the registered jobs
	 */
	private static void addMissingJobs(List<JobProtection> jobs, Map<WorkflowFiles.JobKey, String> heavyJobs)
	{
		Set<WorkflowFiles.JobKey> known = jobs.stream().
			map(job -> new WorkflowFiles.JobKey(fileName(job.workflow()), job.name())).
			collect(Collectors.toSet());
		for (WorkflowFiles.JobKey key : new TreeMap<>(heavyJobs).keySet())
		{
			if (!known.contains(key))
			{
				jobs.add(new JobProtection(key.workflow(), key.job(), false, "", false, false, false, "",
					List.of("is classified in HEAVY_JOBS but no such job exists")));
			}
		}
	}

	/**
	 * Returns the file name of a workflow's repository-relative path.
	 *
	 * @param workflow the path, with {@code /} separators
	 * @return the file name
	 */
	private static String fileName(String workflow)
	{
		return workflow.substring(workflow.lastIndexOf('/') + 1);
	}

	/**
	 * Returns the table row of a job.
	 *
	 * @param job the job
	 * @return the row
	 */
	private static String row(JobProtection job)
	{
		String guard = "NO";
		String heavy = "no";
		String sizing = "not needed";
		String wrapper = "not needed";
		if (!job.delegate().isEmpty())
		{
			guard = "through " + job.delegate();
			heavy = "-";
			sizing = "-";
			wrapper = "-";
		}
		else
		{
			if (job.guard())
				guard = "yes";
			if (job.registered())
			{
				heavy = "yes";
				sizing = "NO";
				if (job.sizing())
					sizing = "yes";
				if (job.wrapped())
					wrapper = "yes";
				else if (job.reason().isEmpty())
					wrapper = "NO";
				else
					wrapper = "not possible: " + job.reason();
			}
		}
		String verdict = "ok";
		if (!job.problems().isEmpty())
			verdict = "FAIL: " + String.join("; ", job.problems());
		return "| " + fileName(job.workflow()) + " | " + job.name() + " | " + guard + " | " + heavy + " | " + sizing +
			" | " + wrapper + " | " + verdict + " |";
	}

	/**
	 * Returns the commands of a run step.
	 *
	 * @param script the step's script
	 * @return its lines, without comment lines and with backslash continuations joined
	 */
	private static List<String> commands(String script)
	{
		String uncommented = script.lines().
			filter(line -> !line.stripLeading().startsWith("#")).
			collect(Collectors.joining("\n"));
		return CONTINUATION.matcher(uncommented).replaceAll(" ").lines().toList();
	}

	/**
	 * Indicates whether a line runs a repository build or test script.
	 *
	 * @param line the script line
	 * @return {@code true} if the line names such a script and is not a command that only handles the file
	 */
	private static boolean runsHeavyScript(String line)
	{
		return HEAVY_SCRIPT.matcher(line).find() && !NOT_RUN.matcher(line.strip()).lookingAt();
	}

	/**
	 * Indicates whether a step compiles, links, tests or lints.
	 *
	 * @param step the step
	 * @return {@code true} if a line of its script or the action it uses does
	 */
	private static boolean isHeavyStep(JsonNode step)
	{
		return HEAVY_USES.matcher(WorkflowFiles.field(step, "uses")).find() ||
			commands(WorkflowFiles.field(step, "run")).stream().
				anyMatch(line -> HEAVY_COMMAND.matcher(line.strip()).lookingAt() || runsHeavyScript(line.strip()));
	}

	/**
	 * Indicates whether a heavy script that a run step runs itself uses the memory limit.
	 *
	 * @param repository the repository's root
	 * @param script     the step's script
	 * @return {@code true} if a repository script named on a line that runs a heavy script uses the wrapper
	 * @throws IOException if a named script cannot be read
	 */
	private static boolean runsWrappingScript(Path repository, String script) throws IOException
	{
		for (String line : commands(script))
		{
			if (!runsHeavyScript(line))
				continue;
			Matcher name = SCRIPT_NAME.matcher(line);
			while (name.find())
			{
				Path path = repository.resolve(".github/scripts").resolve(name.group());
				if (Files.isRegularFile(path) &&
					WRAPPER.matcher(String.join("\n", commands(Files.readString(path)))).find())
				{
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Returns a step's name, or its identifier, action or position when it has none.
	 *
	 * @param step  the step
	 * @param index the step's zero-based position
	 * @return the label
	 */
	private static String label(JsonNode step, int index)
	{
		for (String key : List.of("name", "id", "uses"))
		{
			JsonNode value = step.path(key);
			if (PythonValues.isTruthy(value))
				return PythonValues.str(value);
		}
		return "step " + (index + 1);
	}

	/**
	 * Returns the protection of a job that runs its own steps.
	 *
	 * @param repository the repository's root
	 * @param workflow   the workflow's repository-relative path
	 * @param name       the job's identifier
	 * @param steps      the job's steps
	 * @param heavyJobs  the registered heavy jobs
	 * @return the protection
	 * @throws IOException if a script that a step runs cannot be read
	 */
	private static JobProtection checkSteps(Path repository, String workflow, String name, List<JsonNode> steps,
		Map<WorkflowFiles.JobKey, String> heavyJobs) throws IOException
	{
		List<String> problems = new ArrayList<>();
		int guardIndex = -1;
		for (int index = 0; index < steps.size() && guardIndex < 0; index += 1)
		{
			if (WorkflowFiles.field(steps.get(index), "uses").replaceAll("/+$", "").endsWith(GUARD_ACTION))
				guardIndex = index;
		}
		boolean guard = false;
		if (guardIndex < 0)
			problems.add("has no oom-guard step");
		else if (steps.subList(0, guardIndex).stream().anyMatch(VerifyOomProtection::isHeavyStep))
			problems.add("compiles or tests before the oom-guard step");
		else
			guard = true;
		boolean sizing = false;
		boolean wrapped = false;
		boolean detected = false;
		for (int index = 0; index < steps.size(); index += 1)
		{
			JsonNode step = steps.get(index);
			String script = WorkflowFiles.field(step, "run");
			String joined = String.join("\n", commands(script));
			if (SIZING.matcher(joined).find())
			{
				sizing = sizing || (guardIndex >= 0 && index > guardIndex);
				continue;
			}
			if (isHeavyStep(step))
			{
				detected = true;
				if (!sizing)
					problems.add("step '" + label(step, index) + "' compiles or tests before any sizing step");
			}
			wrapped = wrapped || WRAPPER.matcher(joined).find() || runsWrappingScript(repository, script);
		}
		WorkflowFiles.JobKey key = new WorkflowFiles.JobKey(fileName(workflow), name);
		boolean registered = heavyJobs.containsKey(key);
		String reason = heavyJobs.getOrDefault(key, "");
		if (detected && !registered)
			problems.add("compiles or tests but is not classified in HEAVY_JOBS");
		if (registered)
		{
			if (!sizing)
				problems.add("compiles or tests without a sizing step");
			if (wrapped && !reason.isEmpty())
				problems.add("runs under run-memory-limited.sh but HEAVY_JOBS records a reason it cannot");
			else if (!wrapped && reason.isEmpty())
				problems.add("compiles or tests outside run-memory-limited.sh and HEAVY_JOBS records no reason");
		}
		return new JobProtection(workflow, name, guard, "", sizing, registered, wrapped, reason, problems);
	}

	/**
	 * One job of one workflow and what protects it.
	 *
	 * @param workflow   the workflow's repository-relative path, or its file name for a registered job that does not
	 *                   exist
	 * @param name       the job's identifier
	 * @param guard      indicates whether the job is guarded against memory exhaustion, itself or through the workflow
	 *                   it calls
	 * @param delegate   the repository-relative path of the local workflow that the job calls, or an empty string
	 * @param sizing     indicates whether the job sizes its build after the guard step
	 * @param registered indicates whether the job is registered as heavy
	 * @param wrapped    indicates whether a step runs under the memory limit
	 * @param reason     why a registered job cannot run under the memory limit, or an empty string
	 * @param problems   what the job lacks; empty if it passes
	 */
	public record JobProtection(String workflow, String name, boolean guard, String delegate, boolean sizing,
		boolean registered, boolean wrapped, String reason, List<String> problems)
	{
		/**
		 * Creates the protection state of a job.
		 *
		 * @param workflow   the workflow's repository-relative path, or its file name for a registered job that does not
		 *                   exist
		 * @param name       the job's identifier
		 * @param guard      indicates whether the job is guarded against memory exhaustion, itself or through the
		 *                   workflow it calls
		 * @param delegate   the repository-relative path of the local workflow that the job calls, or an empty string
		 * @param sizing     indicates whether the job sizes its build after the guard step
		 * @param registered indicates whether the job is registered as heavy
		 * @param wrapped    indicates whether a step runs under the memory limit
		 * @param reason     why a registered job cannot run under the memory limit, or an empty string
		 * @param problems   what the job lacks; empty if it passes
		 * @throws NullPointerException if an argument is null or {@code problems} holds null
		 */
		public JobProtection
		{
			requireThat(workflow, "workflow").isNotNull();
			requireThat(name, "name").isNotNull();
			requireThat(delegate, "delegate").isNotNull();
			requireThat(reason, "reason").isNotNull();
			problems = List.copyOf(problems);
		}
	}

	/**
	 * Checks workflows in an order that visits a called workflow before its caller.
	 */
	private static final class Resolution
	{
		/**
		 * The repository's root.
		 */
		private final Path repository;
		/**
		 * The job mapping of each workflow, by repository-relative path.
		 */
		private final Map<String, JsonNode> parsed;
		/**
		 * The registered heavy jobs.
		 */
		private final Map<WorkflowFiles.JobKey, String> heavyJobs;
		/**
		 * The checked jobs of each checked workflow, by repository-relative path.
		 */
		private final Map<String, List<JobProtection>> results = new HashMap<>();

		/**
		 * Creates a resolution.
		 *
		 * @param repository the repository's root
		 * @param parsed     the job mapping of each workflow, by repository-relative path
		 * @param heavyJobs  the registered heavy jobs
		 */
		private Resolution(Path repository, Map<String, JsonNode> parsed, Map<WorkflowFiles.JobKey, String> heavyJobs)
		{
			this.repository = repository;
			this.parsed = parsed;
			this.heavyJobs = heavyJobs;
		}

		/**
		 * Checks a workflow, after the local workflows that its jobs call.
		 *
		 * @param workflow the workflow's repository-relative path
		 * @param callers  the workflows whose calls led here
		 * @throws IllegalArgumentException if the workflow calls itself
		 * @throws IOException              if a script cannot be read
		 */
		private void resolve(String workflow, List<String> callers) throws IOException
		{
			if (callers.contains(workflow))
			{
				throw new IllegalArgumentException(workflow + " calls itself through " + String.join(" -> ", callers));
			}
			if (results.containsKey(workflow))
				return;
			List<String> chain = new ArrayList<>(callers);
			chain.add(workflow);
			for (JsonNode job : parsed.get(workflow))
			{
				String target = withoutDotSlash(WorkflowFiles.field(job, "uses"));
				if (parsed.containsKey(target))
					resolve(target, chain);
			}
			List<JobProtection> jobs = new ArrayList<>();
			for (Map.Entry<String, JsonNode> entry : parsed.get(workflow).properties())
				jobs.add(checkJob(workflow, entry.getKey(), entry.getValue()));
			results.put(workflow, jobs);
		}

		/**
		 * Returns the protection of one job.
		 *
		 * @param workflow the workflow's repository-relative path
		 * @param name     the job's identifier
		 * @param job      the job's mapping
		 * @return the protection
		 * @throws IllegalArgumentException if the job or a step is not a mapping
		 * @throws IOException              if a script cannot be read
		 */
		private JobProtection checkJob(String workflow, String name, JsonNode job) throws IOException
		{
			List<JsonNode> steps = WorkflowFiles.steps(job);
			if (!job.has("uses"))
				return checkSteps(repository, workflow, name, steps, heavyJobs);
			String target = WorkflowFiles.field(job, "uses");
			String delegate = "";
			List<String> problems = List.of();
			if (target.startsWith("./.github/workflows/"))
			{
				delegate = withoutDotSlash(target);
				List<JobProtection> called = results.get(delegate);
				boolean calledIsProtected = called != null &&
					called.stream().allMatch(calledJob -> calledJob.problems().isEmpty());
				if (!calledIsProtected)
					problems = List.of("calls " + target + ", whose jobs are not all protected");
			}
			else
				problems = List.of("calls " + target + ", which this repository cannot verify");
			return new JobProtection(workflow, name, problems.isEmpty(), delegate, false, false, false, "", problems);
		}

		/**
		 * Returns a called workflow's repository-relative path.
		 *
		 * @param target the value of a job's {@code uses}
		 * @return the value without a leading {@code ./}
		 */
		private static String withoutDotSlash(String target)
		{
			if (target.startsWith("./"))
				return target.substring(2);
			return target;
		}
	}
}
