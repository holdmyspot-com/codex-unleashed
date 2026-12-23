package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static java.nio.file.FileVisitResult.CONTINUE;
import static java.nio.file.FileVisitResult.SKIP_SUBTREE;
import static java.nio.file.StandardCopyOption.COPY_ATTRIBUTES;

/**
 * Adds the Linux extra-test crates to an upstream {@code codex-rs} workspace.
 * <p>
 * Upstream defines some Linux tests only as Bazel targets, such as the Wine support tests, and their sources are
 * outside the Cargo workspace. Each directory of the template directory holds a {@code Cargo.toml} whose targets point
 * at those sources by relative path, so that Cargo and nextest can build and run them once they are workspace members.
 */
public final class AddLinuxExtraTestCrates
{
	/**
	 * The command name.
	 */
	public static final String NAME = "add-linux-extra-test-crates";
	/**
	 * The command's argument form.
	 */
	private static final String USAGE = "Usage: codex-tooling " + NAME + " TEMPLATE_DIRECTORY CODEX_RS_DIRECTORY";
	/**
	 * The workspace directory that receives the crates.
	 */
	private static final String DESTINATION = "ci-extra-tests";
	/**
	 * The name of a Cargo manifest.
	 */
	private static final String MANIFEST = "Cargo.toml";
	/**
	 * The line that opens a multi-line member list, after which new members are inserted.
	 */
	private static final Pattern MEMBERS_START = Pattern.compile("^members\\s*=\\s*\\[\\s*$",
		Pattern.MULTILINE | Pattern.UNIX_LINES | Pattern.UNICODE_CHARACTER_CLASS);

	/**
	 * Prevents construction.
	 */
	private AddLinuxExtraTestCrates()
	{
	}

	/**
	 * Adds the crates and prints their member paths.
	 *
	 * @param arguments the template directory and the {@code codex-rs} directory
	 * @param out       receives one member path per line
	 * @param err       receives the reason for a rejection
	 * @return 0 on success; 1 if {@link #addCrates} rejects the input, in which case nothing changes; 2 for invalid
	 *         arguments
	 * @throws IOException if a file cannot be read, copied or written
	 */
	public static int run(String[] arguments, PrintStream out, PrintStream err) throws IOException
	{
		if (arguments.length != 2)
		{
			err.println(USAGE);
			return 2;
		}
		List<String> members;
		try
		{
			members = addCrates(Path.of(PythonValues.pythonPathString(arguments[0])),
				Path.of(PythonValues.pythonPathString(arguments[1])));
		}
		catch (IllegalArgumentException rejection)
		{
			err.println(rejection.getMessage());
			return 1;
		}
		members.forEach(out::println);
		return 0;
	}

	/**
	 * Copies the template crates into the workspace's {@code ci-extra-tests} directory, without files whose name starts
	 * with {@code README}, and lists each crate as a workspace member ahead of the existing ones. Line endings of the
	 * manifest become newlines.
	 *
	 * @param templates the directory whose subdirectories with a {@code Cargo.toml} are the crates
	 * @param codexRs   the workspace directory, which holds the workspace's {@code Cargo.toml}
	 * @return the added member paths, ordered by name
	 * @throws IllegalArgumentException if there is no crate, the manifest has no multi-line {@code members = [} list, a
	 *                                  crate is already listed or the destination exists; nothing changes
	 * @throws IOException              if a file cannot be read, copied or written
	 */
	public static List<String> addCrates(Path templates, Path codexRs) throws IOException
	{
		List<String> members = new ArrayList<>();
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(templates))
		{
			for (Path entry : entries)
			{
				if (Files.isRegularFile(entry.resolve(MANIFEST)))
					members.add(DESTINATION + "/" + entry.getFileName());
			}
		}
		if (members.isEmpty())
			throw new IllegalArgumentException("no crate with a Cargo.toml under " + templates);
		members.sort(null);
		Path manifestPath = codexRs.resolve(MANIFEST);
		String manifest = Files.readString(manifestPath).replace("\r\n", "\n").replace('\r', '\n');
		Matcher start = MEMBERS_START.matcher(manifest);
		if (!start.find())
			throw new IllegalArgumentException(manifestPath + " has no multi-line `members = [` list");
		StringBuilder added = new StringBuilder();
		for (String member : members)
		{
			if (manifest.contains("\"" + member + "\""))
				throw new IllegalArgumentException(manifestPath + " already lists " + member);
			added.append("    \"").append(member).append("\",\n");
		}
		Path destination = codexRs.resolve(DESTINATION);
		if (Files.exists(destination))
			throw new IllegalArgumentException(destination + " already exists");
		copyWithoutReadmes(templates, destination);
		int insertion = Math.min(start.end() + 1, manifest.length());
		Files.writeString(manifestPath, manifest.substring(0, insertion) + added + manifest.substring(insertion));
		return members;
	}

	/**
	 * Copies a directory tree, following symbolic links and omitting entries whose name starts with {@code README}.
	 *
	 * @param source      the directory to copy
	 * @param destination the directory to create
	 * @throws IOException if the tree cannot be copied
	 */
	private static void copyWithoutReadmes(Path source, Path destination) throws IOException
	{
		Files.walkFileTree(source, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
			new SimpleFileVisitor<>()
			{
				@Override
				public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException
				{
					if (!directory.equals(source) && isReadme(directory))
						return SKIP_SUBTREE;
					Files.createDirectory(destination.resolve(source.relativize(directory)));
					return CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException
				{
					if (!isReadme(file))
						Files.copy(file, destination.resolve(source.relativize(file)), COPY_ATTRIBUTES);
					return CONTINUE;
				}
			});
	}

	/**
	 * Indicates whether a path names a README, which the workspace copy omits.
	 *
	 * @param path the path
	 * @return {@code true} if its file name starts with {@code README}
	 */
	private static boolean isReadme(Path path)
	{
		return path.getFileName().toString().startsWith("README");
	}
}
