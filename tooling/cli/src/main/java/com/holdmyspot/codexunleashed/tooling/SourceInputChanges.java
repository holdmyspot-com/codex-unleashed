package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;

/**
 * Restores timestamps for identical sources and marks content changes or interrupted builds for Cargo.
 */
public final class SourceInputChanges
{
	/**
	 * The gap between source timestamps that would otherwise be equal. Cargo fingerprints a package without
	 * {@code rerun-if-changed} by its newest file, and when several files share the newest timestamp the one it
	 * names depends on directory order, which differs between checkouts and so dirties an unchanged package. One
	 * microsecond exceeds the timestamp resolution of every supported filesystem.
	 */
	private static final Duration TIE_GAP = Duration.ofNanos(1_000);

	/**
	 * Prevents construction.
	 */
	private SourceInputChanges()
	{
	}

	/**
	 * Compares current source digests with reusable and interrupted inputs, then restores unchanged timestamps
	 * and sets changed files and their existing ancestor directories to the clock time.
	 * The reusable snapshot must have a numeric {@code schema_version} equal to one or boolean {@code true},
	 * and both snapshots must contain object-valued {@code files} mappings. An absent {@code mtimes} mapping
	 * skips restoration. Timestamp updates already made remain in place if a later update fails.
	 *
	 * @param scope borrowed shared values; the caller retains ownership through all operations
	 * @param current current raw-file inventory
	 * @param previous successful or completed-preparation input snapshot
	 * @param interrupted optional inputs used by a build that did not record success
	 * @param clock timestamp authority for actual content changes
	 * @return all changed, added, removed, or interrupted-build source names
	 * @throws NullPointerException if any argument is null
	 * @throws IOException if the schema, mappings, paths, or filesystem timestamp operations fail
	 */
	public static Set<String> apply(ToolingScope scope, SourceInputInventory.Snapshot current, JsonNode previous,
		Optional<JsonNode> interrupted, Clock clock) throws IOException
	{
		Objects.requireNonNull(scope, "scope");
		Objects.requireNonNull(current, "current");
		Objects.requireNonNull(previous, "previous");
		Objects.requireNonNull(interrupted, "interrupted");
		Objects.requireNonNull(clock, "clock");
		JsonNode schema = previous.path(SourceInputSnapshots.SCHEMA_VERSION);
		boolean supported = schema.isBoolean() && schema.booleanValue();
		if (schema.isNumber())
			supported = schema.decimalValue().compareTo(BigDecimal.valueOf(SourceInputSnapshots.CURRENT_SCHEMA)) == 0;
		if (!supported)
			throw new IOException("Unsupported source-input cache snapshot; refusing reuse.");
		JsonNode now = scope.getJsonMapper().valueToTree(current.files());
		Map<String, JsonNode> currentFiles = files(now);
		Set<String> changed = differences(files(previous.path(SourceInputSnapshots.FILES)), currentFiles);
		if (interrupted.isPresent())
			changed.addAll(differences(files(interrupted.orElseThrow().path(SourceInputSnapshots.FILES)), currentFiles));
		Path root = current.root().toRealPath();
		restore(scope, root, previous.path(SourceInputSnapshots.MTIMES), changed);
		mark(scope, root, changed, FileTime.from(clock.instant()));
		return Set.copyOf(changed);
	}

	/**
	 * Reads mappings while preserving JSON scalar types for digest equality.
	 *
	 * @param values the source mapping
	 * @return its named values, retaining null and other scalar nodes
	 * @throws IOException if the mapping is absent or not an object
	 */
	private static Map<String, JsonNode> files(JsonNode values) throws IOException
	{
		if (!values.isObject())
			throw new IOException("Expected source file mapping in cache snapshot");
		Map<String, JsonNode> result = new LinkedHashMap<>();
		for (Map.Entry<String, JsonNode> entry : values.properties())
			result.put(entry.getKey(), entry.getValue());
		return result;
	}

	/**
	 * Finds names whose values differ across the union of both mappings, treating absent and JSON-null values as equal.
	 *
	 * @param previous earlier source values
	 * @param current current source values
	 * @return mutable source names with differing values
	 */
	private static Set<String> differences(Map<String, JsonNode> previous, Map<String, JsonNode> current)
	{
		Set<String> names = new LinkedHashSet<>(previous.keySet());
		names.addAll(current.keySet());
		Set<String> changed = new LinkedHashSet<>();
		for (String name : names)
		{
			if (!Objects.equals(value(previous, name), value(current, name)))
				changed.add(name);
		}
		return changed;
	}

	/**
	 * Reads a named value, treating an absent entry and JSON null as Java null.
	 *
	 * @param files source values
	 * @param name the source name
	 * @return its non-null JSON value, or null for absence or a JSON null value
	 */
	private static JsonNode value(Map<String, JsonNode> files, String name)
	{
		JsonNode result = files.get(name);
		if (result != null && result.isNull())
			return null;
		return result;
	}

	/**
	 * Restores unchanged source and directory timestamps from the reusable input snapshot. Among files that share
	 * a timestamp, the last in path order keeps it and each earlier one is moved {@link #TIE_GAP} earlier, so the
	 * newest file of every package is unique.
	 *
	 * @param scope borrowed shared native bindings, kept open through timestamp restoration
	 * @param root the canonical checkout
	 * @param times optional stored timestamps
	 * @param changed names requiring new timestamps
	 * @throws IOException if timestamps are malformed, escape the checkout, or cannot be restored
	 */
	private static void restore(ToolingScope scope, Path root, JsonNode times, Set<String> changed) throws IOException
	{
		if (times.isMissingNode())
			return;
		if (!times.isObject())
			throw new IOException("Expected nanosecond timestamp mapping in cache snapshot");
		record Restored(String name, Path path, Instant time)
		{
		}
		List<Restored> files = new ArrayList<>();
		for (Map.Entry<String, JsonNode> entry : times.properties())
		{
			Path path = root.resolve(entry.getKey());
			Path resolved = SourceInputPaths.resolve(path);
			if (!resolved.startsWith(root))
				throw new IOException("Source-input cache path escapes checkout: " + entry.getKey());
			if (changed.contains(entry.getKey()) || !Files.exists(path))
				continue;
			Instant time = SourceInputTimes.fileTime(entry.getValue()).toInstant();
			if (Files.isDirectory(path))
				setTimes(scope, path, FileTime.from(time));
			else
				files.add(new Restored(entry.getKey(), path, time));
		}
		// Moving a time earlier never makes a source look newer than the outputs built from it.
		files.sort(Comparator.comparing(Restored::time).thenComparing(Restored::name).reversed());
		Instant next = Instant.MAX;
		for (Restored file : files)
		{
			Instant time = file.time();
			if (!time.isBefore(next))
				time = next.minus(TIE_GAP);
			setTimes(scope, file.path(), FileTime.from(time));
			next = time;
		}
	}

	/**
	 * Marks changed files and all existing lexical ancestor directories within the checkout. Changed files take
	 * distinct times from {@code now} onward, {@link #TIE_GAP} apart in path order.
	 *
	 * @param scope borrowed shared native bindings, kept open through timestamp writes
	 * @param root the checkout root
	 * @param changed changed source names
	 * @param now the current clock value
	 * @throws IOException if paths escape the checkout or timestamp writes fail
	 */
	private static void mark(ToolingScope scope, Path root, Set<String> changed, FileTime now) throws IOException
	{
		Set<Path> directories = new LinkedHashSet<>();
		Instant fileTime = now.toInstant();
		for (String name : new TreeSet<>(changed))
		{
			Path path = root.resolve(name);
			Path resolved = SourceInputPaths.resolve(path);
			if (resolved.equals(root) || !resolved.startsWith(root))
				throw new IOException("Source-input cache path escapes checkout: " + name);
			if (Files.isRegularFile(path))
			{
				setTimes(scope, path, FileTime.from(fileTime));
				fileTime = fileTime.plus(TIE_GAP);
			}
			Path parent = path.getParent();
			while (parent != null && !parent.equals(root.getParent()))
			{
				if (Files.isDirectory(parent))
					directories.add(parent);
				parent = parent.getParent();
			}
		}
		for (Path directory : directories)
			setTimes(scope, directory, now);
	}

	/**
	 * Restores or marks access and modification time together without altering creation time.
	 *
	 * @param scope borrowed shared native bindings, kept open through the write
	 * @param path the file or directory
	 * @param time its required timestamp
	 * @throws IOException if the filesystem update fails
	 */
	private static void setTimes(ToolingScope scope, Path path, FileTime time) throws IOException
	{
		SourceInputTimes.setTimes(scope, path, time);
	}
}
