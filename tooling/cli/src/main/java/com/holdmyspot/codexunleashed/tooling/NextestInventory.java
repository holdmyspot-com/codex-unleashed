package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** Reads the test list that {@code cargo nextest list --message-format json} writes. */
public final class NextestInventory
{
	/** Prevents construction. */
	private NextestInventory()
	{
	}

	/**
	 * Returns the tests that a run of the listed selection has to report: those that are not ignored and that match the
	 * listing's filters.
	 *
	 * @param scope configured JSON mapper scope
	 * @param path  the listing
	 * @return the IDs in the form that {@link TestReports} gives the testcases of a nextest report,
	 *         {@code "<binary-id> <test name>"}; never empty
	 * @throws IOException if the listing cannot be read, is not a nextest test list or selects no test
	 */
	public static Set<String> readSelectedTests(ToolingScope scope, Path path) throws IOException
	{
		JsonNode document;
		try
		{
			// The listing is one JSON object whose size the number of tests bounds, so it is read whole.
			document = scope.getJsonMapper().readTree(Files.readString(path));
		}
		catch (JacksonException failure)
		{
			throw invalid(path, failure.getOriginalMessage());
		}
		Set<String> selected = new LinkedHashSet<>();
		for (Map.Entry<String, JsonNode> suite : requireObject(document, "rust-suites", path).properties())
		{
			for (Map.Entry<String, JsonNode> testcase : requireObject(suite.getValue(), "testcases", path).properties())
			{
				String id = suite.getKey() + " " + testcase.getKey();
				if (isSelected(testcase.getValue(), id, path))
					selected.add(id.trim());
			}
		}
		if (selected.isEmpty())
		{
			throw new IOException("The test inventory at " + path + " selects no test, so it cannot show that a run is " +
				"complete.");
		}
		return selected;
	}

	/**
	 * Indicates whether a listed test is one that the run has to report.
	 *
	 * @param testcase the listing's entry for the test
	 * @param id       the test's ID, for diagnostics
	 * @param path     the listing's path, for diagnostics
	 * @return {@code true} if the test is not ignored and matches the listing's filters
	 * @throws IOException if the entry lacks either fact
	 */
	private static boolean isSelected(JsonNode testcase, String id, Path path) throws IOException
	{
		JsonNode ignored = testcase.get("ignored");
		if (ignored == null || !ignored.isBoolean())
			throw invalid(path, "\"ignored\" of test \"" + id + "\" must be a boolean");
		JsonNode status = requireObject(testcase, "filter-match", path).get("status");
		// A status that this reader does not know must not silently drop the test from the requirement.
		if (status == null || !status.isString() ||
			!(status.stringValue().equals("matches") || status.stringValue().equals("mismatch")))
		{
			throw invalid(path, "\"filter-match.status\" of test \"" + id + "\" must be \"matches\" or \"mismatch\"");
		}
		return !ignored.booleanValue() && status.stringValue().equals("matches");
	}

	/**
	 * Returns an object-valued field.
	 *
	 * @param parent the object holding the field
	 * @param field  the field's name
	 * @param path   the listing's path, for diagnostics
	 * @return the field's object
	 * @throws IOException if the field is absent or is not an object
	 */
	private static JsonNode requireObject(JsonNode parent, String field, Path path) throws IOException
	{
		JsonNode value = parent.get(field);
		if (value == null || !value.isObject())
			throw invalid(path, "\"" + field + "\" must be an object");
		return value;
	}

	/**
	 * Creates the failure for a document that is not a nextest test list.
	 *
	 * @param path   the listing's path
	 * @param reason what the document lacks
	 * @return the failure to throw
	 */
	private static IOException invalid(Path path, String reason)
	{
		return new IOException("Invalid test inventory at " + path + ": " + reason);
	}
}
