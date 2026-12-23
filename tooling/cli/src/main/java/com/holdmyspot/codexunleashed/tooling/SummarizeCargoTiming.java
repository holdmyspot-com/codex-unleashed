package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;

/**
 * Prints where a Cargo build's time went, from the HTML report that {@code cargo build --timings} writes. A job log
 * then shows the slow units, including the long silent stretch after the last {@code Compiling} line, where link-time
 * optimization of each executable runs.
 */
public final class SummarizeCargoTiming
{
	/**
	 * The command name.
	 */
	public static final String NAME = "summarize-cargo-timing";
	/**
	 * The command's argument form.
	 */
	private static final String USAGE = "Usage: codex-tooling " + NAME + " REPORT";
	/**
	 * The report's script text that precedes the JSON list of compiled units.
	 */
	private static final String UNIT_DATA = "UNIT_DATA = ";
	/**
	 * How many of the slowest units are listed, which covers the executables and the slowest libraries of a build
	 * without flooding the job log.
	 */
	private static final int LISTED_UNITS = 12;

	/**
	 * Prevents construction.
	 */
	private SummarizeCargoTiming()
	{
	}

	/**
	 * Prints one line with the number of units and the time when the last one finished, followed by one line for each of
	 * the twelve slowest units, slowest first. Times are in seconds from the start of the build, rounded to the nearest
	 * whole second, with a half second rounded to the even one.
	 *
	 * @param scope     the scope that owns the JSON parser
	 * @param arguments the report's path
	 * @param out       receives the summary
	 * @param err       receives the usage
	 * @return 0 on success, or 2 for invalid arguments
	 * @throws IllegalArgumentException if the report holds no list of units with their names, versions, start times and
	 *                                  durations; nothing is printed
	 * @throws IOException              if the report cannot be read
	 */
	public static int run(ToolingScope scope, String[] arguments, PrintStream out, PrintStream err) throws IOException
	{
		if (arguments.length != 1)
		{
			err.println(USAGE);
			return 2;
		}
		String report = arguments[0];
		List<Unit> units = readUnits(scope, report);
		double finish = units.stream().mapToDouble(Unit::end).max().orElse(0);
		out.println("cargo-timing units=" + units.size() + " wall=" + seconds(finish) + "s report=" + report);
		units.stream().
			sorted(Comparator.comparingDouble(Unit::duration).reversed()).
			limit(LISTED_UNITS).
			forEach(unit -> out.println("cargo-timing unit=" + unit.name() + " " + unit.version() + " mode=" +
				unit.mode() + " start=" + seconds(unit.start()) + "s duration=" + seconds(unit.duration()) + "s end=" +
				seconds(unit.end()) + "s"));
		return 0;
	}

	/**
	 * Reads the compiled units of a report.
	 *
	 * @param scope  the scope that owns the JSON parser
	 * @param report the report's path
	 * @return the units in the report's order
	 * @throws IllegalArgumentException if the report holds no list of complete units
	 * @throws IOException              if the report cannot be read
	 */
	private static List<Unit> readUnits(ToolingScope scope, String report) throws IOException
	{
		// One HTML document with an entry per unit of one build, a few megabytes for this workspace.
		String text = Files.readString(Path.of(report));
		int marker = text.indexOf(UNIT_DATA);
		if (marker < 0)
			throw new IllegalArgumentException(report + " holds no Cargo unit data (\"" + UNIT_DATA + "\")");
		JsonNode data;
		try
		{
			// The report's script continues after the list.
			data = scope.getJsonMapper().reader().
				without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).
				readTree(text.substring(marker + UNIT_DATA.length()));
		}
		catch (JacksonException failure)
		{
			throw new IllegalArgumentException(report + " holds unreadable unit data: " + failure.getMessage(), failure);
		}
		if (!data.isArray())
			throw new IllegalArgumentException(report + " holds unit data that is not a list");
		List<Unit> units = new ArrayList<>();
		for (JsonNode unit : data)
		{
			JsonNode name = unit.path("name");
			JsonNode version = unit.path("version");
			JsonNode start = unit.path("start");
			JsonNode duration = unit.path("duration");
			boolean complete = name.isString() && version.isString() && start.isNumber() && duration.isNumber();
			if (!complete)
				throw new IllegalArgumentException(report + " holds a unit without a name, version, start or duration");
			units.add(new Unit(name.stringValue(), version.stringValue(), WorkflowFiles.field(unit, "mode"),
				start.doubleValue(), duration.doubleValue()));
		}
		return units;
	}

	/**
	 * Formats a time as whole seconds.
	 *
	 * @param value the time in seconds
	 * @return the nearest whole number, with a half rounded to the even one
	 */
	private static String seconds(double value)
	{
		return BigDecimal.valueOf(value).setScale(0, RoundingMode.HALF_EVEN).toPlainString();
	}

	/**
	 * One compiled unit of a build.
	 *
	 * @param name     the package's name
	 * @param version  the package's version
	 * @param mode     what Cargo did with the unit, or an empty string if the report does not say
	 * @param start    the seconds from the start of the build until the unit started
	 * @param duration the seconds the unit took
	 */
	private record Unit(String name, String version, String mode, double start, double duration)
	{
		/**
		 * Returns when the unit finished.
		 *
		 * @return the seconds from the start of the build
		 */
		private double end()
		{
			return start + duration;
		}
	}
}
