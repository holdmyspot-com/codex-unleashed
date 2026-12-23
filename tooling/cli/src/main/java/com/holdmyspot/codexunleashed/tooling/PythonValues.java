package com.holdmyspot.codexunleashed.tooling;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import tools.jackson.databind.JsonNode;

/**
 * Renders values as Python renders them, for commands whose verdicts and messages follow Python's spelling of a value,
 * such as a boolean written {@code True} or a path without redundant separators.
 */
public final class PythonValues
{
	/**
	 * Prevents construction.
	 */
	private PythonValues()
	{
	}

	/**
	 * Returns what Python's {@code str()} returns for a parsed value.
	 *
	 * @param value the value
	 * @return the text: a string as it is, {@code None} for a null or missing value, and a list or mapping in Python's
	 *         literal notation
	 */
	public static String str(JsonNode value)
	{
		if (value.isString())
			return value.stringValue();
		return repr(value);
	}

	/**
	 * Indicates whether Python treats a parsed value as true.
	 *
	 * @param value the value
	 * @return {@code false} for a null or missing value, {@code false}, zero, and an empty string, list or mapping
	 */
	public static boolean isTruthy(JsonNode value)
	{
		if (value.isNull() || value.isMissingNode())
			return false;
		if (value.isBoolean())
			return value.booleanValue();
		if (value.isNumber())
			return value.doubleValue() != 0;
		if (value.isString())
			return !value.stringValue().isEmpty();
		return !value.isEmpty();
	}

	/**
	 * Returns what Python's {@code str(pathlib.Path(value))} returns on a POSIX system.
	 *
	 * @param value the path as written
	 * @return the path without repeated or trailing separators and without {@code .} components; {@code .} for an empty
	 *         path
	 */
	public static String pythonPathString(String value)
	{
		if (value.isEmpty())
			return ".";
		boolean doubleSlashRoot = value.startsWith("//") && !value.startsWith("///");
		boolean absolute = value.startsWith("/");
		String[] components = value.split("/+", -1);
		List<String> retained = new ArrayList<>();
		for (String component : components)
		{
			if (!component.isEmpty() && !component.equals("."))
				retained.add(component);
		}
		String prefix;
		if (doubleSlashRoot)
			prefix = "//";
		else if (absolute)
			prefix = "/";
		else
			prefix = "";
		if (retained.isEmpty())
		{
			if (absolute)
				return prefix;
			return ".";
		}
		return prefix + String.join("/", retained);
	}

	/**
	 * Returns what Python's {@code repr()} returns for a parsed value.
	 *
	 * @param value the value
	 * @return the literal
	 */
	private static String repr(JsonNode value)
	{
		if (value.isNull() || value.isMissingNode())
			return "None";
		if (value.isBoolean())
		{
			if (value.booleanValue())
				return "True";
			return "False";
		}
		if (value.isString())
			return quote(value.stringValue());
		if (value.isArray())
		{
			StringJoiner items = new StringJoiner(", ", "[", "]");
			for (JsonNode item : value)
				items.add(repr(item));
			return items.toString();
		}
		if (value.isObject())
		{
			StringJoiner entries = new StringJoiner(", ", "{", "}");
			for (Map.Entry<String, JsonNode> entry : value.properties())
				entries.add(quote(entry.getKey()) + ": " + repr(entry.getValue()));
			return entries.toString();
		}
		return value.asString();
	}

	/**
	 * Returns what Python's {@code repr()} returns for a string.
	 *
	 * @param text the string
	 * @return the quoted literal
	 */
	private static String quote(String text)
	{
		char quote = '\'';
		if (text.indexOf('\'') >= 0 && text.indexOf('"') < 0)
			quote = '"';
		StringBuilder literal = new StringBuilder().append(quote);
		for (char character : text.toCharArray())
		{
			if (character == quote || character == '\\')
				literal.append('\\').append(character);
			else if (character == '\n')
				literal.append("\\n");
			else if (character == '\r')
				literal.append("\\r");
			else if (character == '\t')
				literal.append("\\t");
			else if (Character.isISOControl(character))
				literal.append("\\x%02x".formatted((int) character));
			else
				literal.append(character);
		}
		return literal.append(quote).toString();
	}
}
