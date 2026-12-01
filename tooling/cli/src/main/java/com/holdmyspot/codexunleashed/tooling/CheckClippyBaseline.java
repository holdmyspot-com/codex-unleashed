package com.holdmyspot.codexunleashed.tooling;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** Accepts a failed Bazel Clippy run when all diagnostics match the recorded upstream baseline. */
public final class CheckClippyBaseline
{
	/** The command name. */
	public static final String NAME = "check-clippy-baseline";
	/** Positional legacy command syntax. */
	private static final String USAGE = "Usage: codex-tooling " + NAME +
		" <log> <Bazel exit> <baseline.json|missing> <report>";
	/** Removes ANSI SGR coloring from Bazel and rustc output. */
	private static final Pattern ANSI = Pattern.compile("\\x1b\\[[0-9;]*m");
	/** Captures a Rust diagnostic message. */
	private static final Pattern ERROR = Pattern.compile("^error(?:\\[\\w+\\])?: (.+)$");
	/** Captures a Rust source location. */
	private static final Pattern LOCATION = Pattern.compile("^\\s*--> (.+):(\\d+):\\d+$");
	/** Identifies Bazel errors. */
	private static final Pattern BAZEL_ERROR = Pattern.compile("^ERROR: (.*)$");
	/** Identifies a failed Clippy action in a Bazel error. */
	private static final Pattern CLIPPY_ACTION = Pattern.compile("Clippy (//\\S+) failed");
	/** Identifies Rust summary diagnostics that are not individual findings. */
	private static final Pattern SUMMARY = Pattern.compile("^error: aborting due to|^error: could not compile");

	/** Prevents construction. */
	private CheckClippyBaseline()
	{
	}

	/**
	 * Checks a Bazel log against its accepted diagnostic baseline and writes a stable LF report.
	 *
	 * @param scope shared tooling values used to parse the baseline
	 * @param arguments the log path, Bazel exit code, baseline path or {@code missing}, and report path
	 * @param out accepted-run report output
	 * @param err invalid invocation and operational diagnostics
	 * @return zero for a successful Bazel run or an accepted baseline; otherwise Bazel's nonzero exit code, or one on
	 *         invalid input or an operational failure
	 * @throws NullPointerException if an argument is null
	 */
	public static int run(ToolingScope scope, String[] arguments, PrintStream out, PrintStream err)
	{
		Objects.requireNonNull(scope, "scope");
		Objects.requireNonNull(arguments, "arguments");
		Objects.requireNonNull(out, "out");
		Objects.requireNonNull(err, "err");
		if (arguments.length != 4)
		{
			err.println(USAGE);
			return 2;
		}

		try
		{
			int code = Integer.parseInt(arguments[1]);
			if (code == 0)
			{
				Files.writeString(Path.of(arguments[3]), "result=pass\n", StandardCharsets.UTF_8);
				return 0;
			}

			Set<String> found = new TreeSet<>(CheckClippyBaseline::compareCodePoints);
			List<String> otherErrors = new ArrayList<>();
			Set<String> actions = new TreeSet<>();
			String pending = null;
			CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder().
				onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(
				Files.newInputStream(Path.of(arguments[0])), decoder)))
			{
				String raw;
				while ((raw = reader.readLine()) != null)
				{
					String line = ANSI.matcher(raw).replaceAll("");
					Matcher bazel = BAZEL_ERROR.matcher(line);
					if (bazel.matches())
					{
						Matcher action = CLIPPY_ACTION.matcher(bazel.group(1));
						if (action.find())
							actions.add(action.group(1));
						else if (!bazel.group(1).startsWith("Build did NOT complete successfully"))
							otherErrors.add(line);
						continue;
					}
					Matcher error = ERROR.matcher(line);
					if (error.matches() && !SUMMARY.matcher(line).find())
					{
						pending = error.group(1);
						continue;
					}
					Matcher location = LOCATION.matcher(line);
					if (location.matches() && pending != null)
					{
						String file = location.group(1).replace('\\', '/');
						if (file.startsWith("codex-rs/"))
							file = file.substring("codex-rs/".length());
						found.add(file + ":" + location.group(2) + ": " + pending);
						pending = null;
					}
				}
			}

			Set<String> accepted = arguments[2].equals("missing") ? Set.of() : readBaseline(scope, Path.of(arguments[2]));
			Set<String> unexpected = new TreeSet<>(CheckClippyBaseline::compareCodePoints);
			unexpected.addAll(found);
			unexpected.removeAll(accepted);
			Set<String> acceptedFindings = new TreeSet<>(CheckClippyBaseline::compareCodePoints);
			acceptedFindings.addAll(found);
			acceptedFindings.retainAll(accepted);
			List<String> report = new ArrayList<>();
			report.add("bazel_exit=" + code);
			report.add("failed_clippy_actions=" + actions.size());
			acceptedFindings.forEach(finding -> report.add("accepted=" + finding));
			unexpected.forEach(finding -> report.add("unexpected=" + finding));
			otherErrors.forEach(error -> report.add("bazel_error=" + error));
			boolean ok = code == 1 && !actions.isEmpty() && !found.isEmpty() && unexpected.isEmpty() && otherErrors.isEmpty();
			report.add("result=" + (ok ? "accepted-upstream" : "fail"));
			String content = String.join("\n", report) + "\n";
			Files.writeString(Path.of(arguments[3]), content, StandardCharsets.UTF_8);
			out.print(content);
			return ok ? 0 : code;
		}
		catch (IOException | IllegalArgumentException | JacksonException failure)
		{
			err.println("ERROR: " + failure.getMessage());
			return 1;
		}
	}

	/** Reads and validates the baseline's accepted diagnostic array. */
	private static Set<String> readBaseline(ToolingScope scope, Path path) throws IOException
	{
		JsonNode document = scope.getJsonMapper().readTree(Files.readString(path, StandardCharsets.UTF_8));
		JsonNode accepted = document == null ? null : document.get("accepted");
		if (accepted == null || !accepted.isArray())
			throw new IllegalArgumentException("baseline must contain an accepted array");
		Set<String> result = new TreeSet<>(CheckClippyBaseline::compareCodePoints);
		for (JsonNode finding : accepted)
		{
			if (!finding.isString())
				throw new IllegalArgumentException("baseline accepted entries must be strings");
			result.add(finding.stringValue());
		}
		return result;
	}

	/** Compares strings by Unicode code point, matching Python's string ordering for supplementary characters. */
	private static int compareCodePoints(String left, String right)
	{
		int leftOffset = 0;
		int rightOffset = 0;
		while (leftOffset < left.length() && rightOffset < right.length())
		{
			int comparison = Integer.compare(left.codePointAt(leftOffset), right.codePointAt(rightOffset));
			if (comparison != 0)
				return comparison;
			leftOffset += Character.charCount(left.codePointAt(leftOffset));
			rightOffset += Character.charCount(right.codePointAt(rightOffset));
		}
		return Integer.compare(leftOffset, left.length()) == 0 ?
			(Integer.compare(rightOffset, right.length()) == 0 ? 0 : -1) : 1;
	}
}
