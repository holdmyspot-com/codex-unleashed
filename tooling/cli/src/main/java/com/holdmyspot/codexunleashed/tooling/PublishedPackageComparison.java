package com.holdmyspot.codexunleashed.tooling;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

/**
 * Stops a rebuild as soon as one of its components differs from the published package, instead of after the whole
 * package has been rebuilt.
 * <p>
 * A component that passes is not proven reproduced; only the digest of the finished package proves that.
 */
public final class PublishedPackageComparison
{
	/**
	 * Reports rebuilt files that differ from the published ones.
	 */
	public static final class MismatchException extends IOException
	{
		/** Identifies the serialized form of this exception. */
		private static final long serialVersionUID = 1L;
		/** Comparison that failed, recorded as the failed stage of the reproduction result. */
		private final String stage;

		/**
		 * Creates a report of differing files.
		 *
		 * @param stage   comparison that failed
		 * @param message names of the differing files
		 * @throws NullPointerException     if any argument is null
		 * @throws IllegalArgumentException if any argument is blank
		 */
		public MismatchException(String stage, String message)
		{
			super(message);
			requireThat(stage, "stage").isNotBlank();
			requireThat(message, "message").isNotBlank();
			this.stage = stage;
		}

		/**
		 * Returns the comparison that failed.
		 *
		 * @return the failed stage of the reproduction result
		 */
		public String stage()
		{
			return stage;
		}
	}

	/** Directory of a package that holds the voice component. */
	private static final String VOICE_PREFIX = "codex-resources/voice/";
	/** Directory of a package that holds the executables. */
	private static final String EXECUTABLE_PREFIX = "bin/";
	/** Package archive that the release published. */
	private final Path publishedPackage;
	/** Directory that receives the rebuilt files that differ. */
	private final Path evidence;

	/**
	 * Creates a comparison with one published package.
	 *
	 * @param publishedPackage package archive that the release published
	 * @param evidence         directory that receives the rebuilt files that differ; created when one does
	 * @throws NullPointerException if any argument is null
	 */
	public PublishedPackageComparison(Path publishedPackage, Path evidence)
	{
		requireThat(publishedPackage, "publishedPackage").isNotNull();
		requireThat(evidence, "evidence").isNotNull();
		this.publishedPackage = publishedPackage;
		this.evidence = evidence;
	}

	/**
	 * Compares the files that a voice build produced with their published copies.
	 * <p>
	 * The voice host and {@code runtime.json} must have been produced. Other published voice files are compared when
	 * the build produced a file of the same name, because packaging adds some of them.
	 *
	 * @param voiceRelease release directory of the voice build
	 * @throws NullPointerException if {@code voiceRelease} is null
	 * @throws MismatchException    if a file differs, after copying each rebuilt one to the evidence directory
	 * @throws IOException          if a file cannot be read or copied
	 */
	public void compareVoice(Path voiceRelease) throws IOException
	{
		requireThat(voiceRelease, "voiceRelease").isNotNull();
		SortedSet<String> different = new TreeSet<>();
		try (TarArchiveInputStream tar = open(publishedPackage))
		{
			for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry())
			{
				if (!entry.isFile() || !entry.getName().startsWith(VOICE_PREFIX))
					continue;
				String name = entry.getName().substring(VOICE_PREFIX.length());
				Path relative = Path.of("runtime").resolve(name);
				boolean isHost = name.startsWith(EXECUTABLE_PREFIX);
				if (isHost)
					relative = Path.of(name.substring(EXECUTABLE_PREFIX.length()));
				Path rebuilt = voiceRelease.resolve(relative);
				boolean required = isHost || name.equals("runtime.json");
				boolean exists = Files.isRegularFile(rebuilt);
				if (!exists && !required)
					continue;
				if (exists && Sha256.digest(tar).equals(Sha256.digest(rebuilt)))
					continue;
				different.add(name);
				if (exists)
					keep(rebuilt, relative);
			}
		}
		if (!different.isEmpty())
		{
			throw new MismatchException("voice_files", "Rebuilt voice files differ from the published package: " +
				String.join(", ", different));
		}
	}

	/**
	 * Compares the executables of a rebuilt package with the published ones.
	 *
	 * @param rebuiltPackage package archive that the rebuild wrote
	 * @throws NullPointerException if {@code rebuiltPackage} is null
	 * @throws MismatchException    if an executable differs, after copying the rebuilt package to the evidence
	 *                              directory
	 * @throws IOException          if a package cannot be read or copied
	 */
	public void compareExecutables(Path rebuiltPackage) throws IOException
	{
		requireThat(rebuiltPackage, "rebuiltPackage").isNotNull();
		Map<String, String> published = executableDigests(publishedPackage);
		Map<String, String> rebuilt = executableDigests(rebuiltPackage);
		SortedSet<String> different = new TreeSet<>(published.keySet());
		different.addAll(rebuilt.keySet());
		different.removeIf(name -> Objects.equals(published.get(name), rebuilt.get(name)));
		if (different.isEmpty())
			return;
		keep(rebuiltPackage, rebuiltPackage.getFileName());
		throw new MismatchException("executables", "Rebuilt executables differ from the published package: " +
			String.join(", ", different));
	}

	/**
	 * Hashes the executables of a package.
	 *
	 * @param archive gzip-compressed package archive
	 * @return the digest of each executable, keyed by its entry name
	 * @throws IOException if the package cannot be read
	 */
	private static Map<String, String> executableDigests(Path archive) throws IOException
	{
		Map<String, String> digests = new HashMap<>();
		try (TarArchiveInputStream tar = open(archive))
		{
			for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry())
			{
				if (entry.isFile() && entry.getName().startsWith(EXECUTABLE_PREFIX))
					digests.put(entry.getName(), Sha256.digest(tar));
			}
		}
		return digests;
	}

	/**
	 * Opens a package for reading one entry at a time.
	 *
	 * @param archive gzip-compressed package archive
	 * @return the open archive
	 * @throws IOException if the package cannot be opened
	 */
	private static TarArchiveInputStream open(Path archive) throws IOException
	{
		InputStream file = Files.newInputStream(archive);
		try
		{
			return new TarArchiveInputStream(new GzipCompressorInputStream(file));
		}
		catch (IOException failure)
		{
			file.close();
			throw failure;
		}
	}

	/**
	 * Copies a rebuilt file to the evidence directory.
	 *
	 * @param rebuilt  file to keep
	 * @param relative path of the copy inside the evidence directory
	 * @throws IOException if the file cannot be copied
	 */
	private void keep(Path rebuilt, Path relative) throws IOException
	{
		Path copy = evidence.resolve(relative);
		Files.createDirectories(copy.getParent());
		Files.copy(rebuilt, copy, StandardCopyOption.REPLACE_EXISTING);
	}
}
