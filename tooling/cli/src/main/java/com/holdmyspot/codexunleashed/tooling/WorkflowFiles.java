package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Reads the GitHub Actions workflow files that the workflow checks verify.
 */
public final class WorkflowFiles
{
	/**
	 * The directory of workflow files, relative to a repository's root.
	 */
	private static final Path DIRECTORY = Path.of(".github/workflows");

	/**
	 * Prevents construction.
	 */
	private WorkflowFiles()
	{
	}

	/**
	 * Finds the workflow directory of the repository that contains a directory.
	 *
	 * @param workingDirectory the absolute directory to search from
	 * @return the {@code .github/workflows} directory of {@code workingDirectory} or of its nearest parent that has one,
	 *         or an empty value if neither has one
	 * @throws NullPointerException if {@code workingDirectory} is null
	 */
	public static Optional<Path> findDefaultDirectory(Path workingDirectory)
	{
		requireThat(workingDirectory, "workingDirectory").isNotNull();
		for (Path current = workingDirectory; current != null; current = current.getParent())
		{
			Path directory = current.resolve(DIRECTORY);
			if (Files.isDirectory(directory))
				return Optional.of(directory);
		}
		return Optional.empty();
	}

	/**
	 * Returns the message for a run that names no directory and starts outside every repository that has workflows.
	 *
	 * @param workingDirectory the directory that was searched from
	 * @return the {@code ::error::} line
	 */
	public static String describeMissingDirectory(Path workingDirectory)
	{
		return "::error::no .github/workflows directory in " + workingDirectory + " or its parents; pass --workflows DIR";
	}

	/**
	 * Returns the workflow files of a directory.
	 *
	 * @param directory the workflow directory
	 * @return the {@code *.yml} files ordered by name; empty if {@code directory} is not a directory
	 * @throws IOException if the directory cannot be listed
	 */
	public static List<Path> list(Path directory) throws IOException
	{
		List<Path> files = new ArrayList<>();
		if (!Files.isDirectory(directory))
			return files;
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory))
		{
			for (Path entry : entries)
			{
				if (entry.getFileName().toString().endsWith(".yml"))
					files.add(entry);
			}
		}
		files.sort(Comparator.comparing(path -> path.getFileName().toString()));
		return files;
	}

	/**
	 * Parses one workflow file.
	 *
	 * @param scope    the scope that owns the parser
	 * @param workflow the workflow file
	 * @return the document, with its aliases resolved; a missing node if the file holds no document
	 * @throws IOException      if the file cannot be read as UTF-8 text
	 * @throws JacksonException if the file is not one YAML document
	 */
	public static JsonNode read(ToolingScope scope, Path workflow) throws IOException
	{
		return scope.getWorkflowYamlMapper().readTree(Files.readString(workflow));
	}

	/**
	 * Returns the steps of a job.
	 *
	 * @param job the job's mapping
	 * @return the steps; empty for a job without steps, such as one that calls a reusable workflow
	 * @throws IllegalArgumentException if the job or one of its steps is not a mapping
	 */
	public static List<JsonNode> steps(JsonNode job)
	{
		if (!job.isObject())
			throw new IllegalArgumentException("A job is not a mapping: " + job);
		List<JsonNode> steps = new ArrayList<>();
		for (JsonNode step : job.path("steps"))
		{
			if (!step.isObject())
				throw new IllegalArgumentException("A step is not a mapping: " + step);
			steps.add(step);
		}
		return steps;
	}

	/**
	 * Returns the text of a field of a workflow mapping.
	 *
	 * @param mapping the mapping, such as a step
	 * @param key     the field's name
	 * @return the value's text, or an empty string if the mapping has no such field
	 */
	public static String field(JsonNode mapping, String key)
	{
		if (!mapping.has(key))
			return "";
		return PythonValues.str(mapping.get(key));
	}

	/**
	 * Identifies one job of one workflow. Orders jobs by workflow and then by job.
	 *
	 * @param workflow the workflow file's name
	 * @param job      the job's identifier
	 */
	public record JobKey(String workflow, String job) implements Comparable<JobKey>
	{
		/**
		 * Creates a key.
		 *
		 * @param workflow the workflow file's name
		 * @param job      the job's identifier
		 * @throws NullPointerException if an argument is null
		 */
		public JobKey
		{
			requireThat(workflow, "workflow").isNotNull();
			requireThat(job, "job").isNotNull();
		}

		@Override
		public int compareTo(JobKey other)
		{
			int byWorkflow = workflow.compareTo(other.workflow);
			if (byWorkflow != 0)
				return byWorkflow;
			return job.compareTo(other.job);
		}
	}
}
