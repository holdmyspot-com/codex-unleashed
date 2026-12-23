package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * Finds workflow jobs that use a cache in a way that loses its saves or its hits.
 */
public final class VerifyCacheSteps
{
	/**
	 * The command name.
	 */
	public static final String NAME = "verify-cache-steps";
	/**
	 * The command's argument form.
	 */
	private static final String USAGE = "Usage: codex-tooling " + NAME + " [--workflows DIR]";
	/**
	 * The script of the lint compiled cache, which workflows often hold in a shell variable.
	 */
	private static final String LINT_CACHE_SCRIPT = "lint-compiled-cache.sh";
	/**
	 * The script of the Cargo home cache, which the {@code cargo-home-cache} action runs.
	 */
	private static final String CARGO_HOME_SCRIPT = "ghcr-cargo-home-cache.sh";
	/**
	 * Every repository script that restores a cache, mapped to its operation that saves it. A job that runs a script's
	 * {@code restore} must also run that operation.
	 */
	private static final Map<String, String> SAVE_OPERATIONS = saveOperations();
	/**
	 * A call of a cache script with an operation.
	 */
	private static final Pattern SCRIPT_CALL = pattern("(" + scriptNames() + ")[\"']?\\s+(restore|save|publish)\\b");
	/**
	 * A call of a cache script that a shell variable named {@code cache} holds, as in {@code bash "$cache" save}.
	 */
	private static final Pattern VARIABLE_CALL = pattern("[\"']\\$cache[\"']\\s+(restore|save)\\b");
	/**
	 * Text of a step that takes a source-input snapshot of the checkout.
	 */
	private static final Pattern SNAPSHOT = pattern("release-compiled-cache\\.sh|--record-source-inputs");
	/**
	 * A repository-relative or workspace path, which an {@code actions/cache} step must not name.
	 */
	private static final Pattern OUTSIDE_CHECKOUT = pattern(
		"(/|~|\\$\\{\\{\\s*(runner\\.temp|env\\.|runner\\.tool_cache))");
	/**
	 * The {@code actions/cache} actions that take a path.
	 */
	private static final Pattern CACHE_ACTION = pattern("actions/cache(/restore|/save)?@");
	/**
	 * Jobs that restore a cache and never save it, mapped to the reason they only read. An entry whose job no longer
	 * restores a cache fails the check.
	 */
	private static final Map<WorkflowFiles.JobKey, String> RESTORE_ONLY = new TreeMap<>(Map.of(
		new WorkflowFiles.JobKey("upstream-auto-release.yml", "voice-intel"),
		"It reads the sealed voice bundle that the Intel package job built and saved in the same run"));

	/**
	 * Prevents construction.
	 */
	private VerifyCacheSteps()
	{
	}

	/**
	 * Checks every job of every {@code *.yml} workflow in a directory. A job fails when it restores a cache and never
	 * saves it without a recorded reason, when {@code setup-zig}'s cache can spoil a source-input snapshot or collide
	 * between matrix jobs, when a matrix job runs {@code rust-cache} without {@code save-if}, or when an
	 * {@code actions/cache} path may lie inside the checkout.
	 *
	 * @param scope            the scope that owns the workflow parser
	 * @param arguments        no arguments, to check the workflows of the repository that contains
	 *                         {@code workingDirectory}, or {@code --workflows DIR}
	 * @param workingDirectory the absolute directory against which relative paths resolve
	 * @param out              receives the number of jobs and workflows checked
	 * @param err              receives an {@code ::error::} line per failure
	 * @return 0 if every job passes; 1 if a job fails, a recorded reason is stale, a workflow cannot be read or no
	 *         workflow directory is found; 2 for invalid arguments
	 * @throws IOException              if the directory cannot be listed
	 * @throws IllegalArgumentException if a job or step is not a mapping
	 */
	public static int run(ToolingScope scope, String[] arguments, Path workingDirectory, PrintStream out,
		PrintStream err) throws IOException
	{
		boolean namesDirectory = arguments.length == 2 && arguments[0].equals("--workflows");
		if (arguments.length != 0 && !namesDirectory)
		{
			err.println(USAGE);
			return 2;
		}
		Path directory;
		if (namesDirectory)
			directory = workingDirectory.resolve(arguments[1]);
		else
		{
			Optional<Path> found = WorkflowFiles.findDefaultDirectory(workingDirectory);
			if (found.isEmpty())
			{
				err.println(WorkflowFiles.describeMissingDirectory(workingDirectory));
				return 1;
			}
			directory = found.get();
		}
		return check(scope, directory, out, err);
	}

	/**
	 * Returns the save operation of each cache script, in the order in which failures are reported.
	 *
	 * @return the operations
	 */
	private static Map<String, String> saveOperations()
	{
		Map<String, String> operations = new LinkedHashMap<>();
		operations.put("release-compiled-cache.sh", "save");
		operations.put(LINT_CACHE_SCRIPT, "save");
		operations.put(CARGO_HOME_SCRIPT, "save");
		operations.put("package-final-output-cache.sh", "publish");
		operations.put("macos-sealed-voice-cache.sh", "save");
		operations.put("ghcr-voice-runtime-cache.sh", "save");
		operations.put("ghcr-package-archives-cache.sh", "save");
		return operations;
	}

	/**
	 * Returns a regular expression that matches any cache script's name.
	 *
	 * @return the alternation
	 */
	private static String scriptNames()
	{
		StringJoiner names = new StringJoiner("|");
		for (String script : SAVE_OPERATIONS.keySet())
			names.add(Pattern.quote(script));
		return names.toString();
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
	 * Checks the workflows of a directory and reports the result.
	 *
	 * @param scope     the scope that owns the workflow parser
	 * @param directory the workflow directory
	 * @param out       receives the totals
	 * @param err       receives the failures
	 * @return the exit status
	 * @throws IOException if the directory cannot be listed
	 */
	private static int check(ToolingScope scope, Path directory, PrintStream out, PrintStream err) throws IOException
	{
		List<String> failures = new ArrayList<>();
		Set<WorkflowFiles.JobKey> restoringExempt = new HashSet<>();
		Set<String> present = new TreeSet<>();
		int checked = 0;
		List<Path> workflows = WorkflowFiles.list(directory);
		for (Path path : workflows)
		{
			String file = path.getFileName().toString();
			present.add(file);
			JsonNode document;
			try
			{
				document = WorkflowFiles.read(scope, path);
			}
			catch (IOException | JacksonException problem)
			{
				failures.add(file + " cannot be read: " + problem.getMessage());
				continue;
			}
			if (!document.isObject())
			{
				failures.add(file + " cannot be read: it is not a mapping");
				continue;
			}
			for (Map.Entry<String, JsonNode> entry : document.path("jobs").properties())
			{
				JsonNode job = entry.getValue();
				if (!job.isObject())
					continue;
				checked += 1;
				WorkflowFiles.JobKey key = new WorkflowFiles.JobKey(file, entry.getKey());
				List<JsonNode> steps = WorkflowFiles.steps(job);
				Set<Operation> operations = operations(steps);
				checkJob(key, job, steps, operations, failures);
				if (RESTORE_ONLY.containsKey(key) && operations.stream().anyMatch(VerifyCacheSteps::isRestore))
					restoringExempt.add(key);
			}
		}
		for (WorkflowFiles.JobKey key : RESTORE_ONLY.keySet())
		{
			if (present.contains(key.workflow()) && !restoringExempt.contains(key))
			{
				failures.add("RESTORE_ONLY lists " + key.workflow() + " job " + key.job() +
					", which no longer restores a cache");
			}
		}
		for (String failure : failures)
			err.println("::error::" + failure);
		out.println("Checked " + checked + " jobs in " + workflows.size() + " workflows");
		if (failures.isEmpty())
			return 0;
		return 1;
	}

	/**
	 * Returns the cache operations that a job's steps perform.
	 *
	 * @param steps the job's steps
	 * @return the operations
	 */
	private static Set<Operation> operations(List<JsonNode> steps)
	{
		Set<Operation> found = new HashSet<>();
		for (JsonNode step : steps)
		{
			String text = stepText(step);
			Matcher call = SCRIPT_CALL.matcher(text);
			while (call.find())
				found.add(new Operation(call.group(1), call.group(2)));
			if (text.contains(LINT_CACHE_SCRIPT))
			{
				Matcher variableCall = VARIABLE_CALL.matcher(text);
				while (variableCall.find())
					found.add(new Operation(LINT_CACHE_SCRIPT, variableCall.group(1)));
			}
			if (WorkflowFiles.field(step, "uses").endsWith("cargo-home-cache"))
				found.add(new Operation(CARGO_HOME_SCRIPT, PythonValues.str(step.path("with").path("mode"))));
		}
		return found;
	}

	/**
	 * Returns the text that a step runs or configures.
	 *
	 * @param step the step
	 * @return its {@code run}, {@code uses} and {@code with} values, one after another
	 */
	private static String stepText(JsonNode step)
	{
		StringJoiner text = new StringJoiner("\n");
		for (String key : List.of("run", "uses", "with"))
		{
			JsonNode value = step.path(key);
			if (PythonValues.isTruthy(value))
				text.add(PythonValues.str(value));
		}
		return text.toString();
	}

	/**
	 * Indicates whether an operation restores a cache.
	 *
	 * @param operation the operation
	 * @return {@code true} for the {@code restore} of a cache script
	 */
	private static boolean isRestore(Operation operation)
	{
		return SAVE_OPERATIONS.containsKey(operation.script()) && operation.name().equals("restore");
	}

	/**
	 * Applies every rule to one job.
	 *
	 * @param key        the job
	 * @param job        the job's mapping
	 * @param steps      the job's steps
	 * @param operations the job's cache operations
	 * @param failures   receives the failures
	 */
	private static void checkJob(WorkflowFiles.JobKey key, JsonNode job, List<JsonNode> steps,
		Set<Operation> operations, List<String> failures)
	{
		String where = key.workflow() + " job " + key.job();
		for (Map.Entry<String, String> cache : SAVE_OPERATIONS.entrySet())
		{
			String script = cache.getKey();
			String save = cache.getValue();
			boolean restoresWithoutSaving = operations.contains(new Operation(script, "restore")) &&
				!operations.contains(new Operation(script, save));
			if (restoresWithoutSaving && !RESTORE_ONLY.containsKey(key))
			{
				failures.add(where + " runs " + script + " restore but never " + save +
					", and RESTORE_ONLY records no reason");
			}
		}
		JsonNode matrix = job.path("strategy").path("matrix");
		boolean hasMatrix = !matrix.isNull() && !matrix.isMissingNode();
		checkZig(where, matrix, hasMatrix, steps, failures);
		for (JsonNode step : steps)
		{
			boolean savesFromEveryJob = hasMatrix &&
				WorkflowFiles.field(step, "uses").contains("Swatinem/rust-cache") && !step.path("with").has("save-if");
			if (savesFromEveryJob)
				failures.add(where + " runs rust-cache in a matrix without save-if, so every job saves one key");
		}
		for (JsonNode step : steps)
			checkCachePaths(where, step, failures);
	}

	/**
	 * Applies the {@code setup-zig} rules to one job.
	 *
	 * @param where     the job's name in messages
	 * @param matrix    the job's matrix
	 * @param hasMatrix indicates whether the job has a matrix
	 * @param steps     the job's steps
	 * @param failures  receives the failures
	 */
	private static void checkZig(String where, JsonNode matrix, boolean hasMatrix, List<JsonNode> steps,
		List<String> failures)
	{
		List<JsonNode> zigSteps = steps.stream().
			filter(step -> WorkflowFiles.field(step, "uses").contains("mlugg/setup-zig")).
			toList();
		if (zigSteps.isEmpty())
			return;
		List<String> texts = steps.stream().map(VerifyCacheSteps::stepText).toList();
		boolean takesSnapshot = texts.stream().anyMatch(text -> SNAPSHOT.matcher(text).find());
		boolean excludesZigCache = texts.stream().
			anyMatch(text -> text.contains("info/exclude") && text.contains(".zig-cache"));
		if (takesSnapshot && !excludesZigCache)
		{
			failures.add(where + " takes a source-input snapshot with setup-zig's cache inside the checkout but never " +
				"adds .zig-cache to info/exclude");
		}
		if (!hasMatrix)
			return;
		boolean jobsShareArchitecture = sharesArchitecture(matrix);
		for (JsonNode step : zigSteps)
		{
			JsonNode options = step.path("with");
			String cacheKey = "";
			if (PythonValues.isTruthy(options.path("cache-key")))
				cacheKey = PythonValues.str(options.path("cache-key"));
			boolean cacheDisabled = options.has("use-cache") &&
				List.of("false", "no", "off").contains(PythonValues.str(options.get("use-cache")).toLowerCase(Locale.ROOT));
			if (!cacheDisabled && jobsShareArchitecture && !cacheKey.contains("matrix."))
			{
				failures.add(where + " runs setup-zig in a matrix whose jobs can share an architecture without a " +
					"cache-key naming the matrix entry, so their saves collide");
			}
		}
	}

	/**
	 * Indicates whether two jobs of a matrix can run on one architecture.
	 *
	 * @param matrix the job's matrix: a mapping, or an expression that computes one
	 * @return {@code true} if the entries are not written in the workflow or two of them name one runner
	 * @throws IllegalArgumentException if the matrix is neither a mapping nor a string
	 */
	private static boolean sharesArchitecture(JsonNode matrix)
	{
		if (matrix.isString())
			return true;
		if (!matrix.isObject())
			throw new IllegalArgumentException("A matrix is neither a mapping nor an expression: " + matrix);
		JsonNode entries = matrix.path("include");
		if (entries.isNull() || entries.isMissingNode())
			return true;
		if (entries.isString())
			return entries.stringValue().equals("dynamic");
		Set<String> runners = new HashSet<>();
		for (JsonNode entry : entries)
		{
			if (entry.isObject() && !runners.add(PythonValues.str(entry.path("runner"))))
				return true;
		}
		return false;
	}

	/**
	 * Applies the path rule to one step.
	 *
	 * @param where    the job's name in messages
	 * @param step     the step
	 * @param failures receives the failures
	 */
	private static void checkCachePaths(String where, JsonNode step, List<String> failures)
	{
		if (!CACHE_ACTION.matcher(WorkflowFiles.field(step, "uses")).find())
			return;
		WorkflowFiles.field(step.path("with"), "path").lines().
			map(String::strip).
			filter(line -> !line.isEmpty() && !OUTSIDE_CHECKOUT.matcher(line).lookingAt()).
			forEach(line -> failures.add(where + " caches " + line + ", a path that may lie inside the checkout"));
	}

	/**
	 * One cache operation of a job.
	 *
	 * @param script the cache script
	 * @param name   the operation, such as {@code restore}
	 */
	private record Operation(String script, String name)
	{
	}
}
