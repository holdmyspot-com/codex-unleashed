package com.holdmyspot.codexunleashed.tooling;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import tools.jackson.databind.JsonNode;

/** Invokes the authenticated shared native recipe without replaying diagnostic recorded commands. */
public final class ReleaseReproductionRecipe
{
	/** The build date that OpenSSL compiles into its library; group 1 is the date without its weekday. */
	private static final Pattern BUILD_DATE = Pattern.compile(
		"built on: \\p{Alpha}{3} (\\p{Alpha}{3} [ \\d]\\d \\d\\d:\\d\\d:\\d\\d \\d{4}) UTC");
	/** Longer than any text that {@link #BUILD_DATE} matches. */
	private static final int BUILD_DATE_BYTES = 64;
	/** Format of group 1 of {@link #BUILD_DATE} once its repeated spaces are collapsed. */
	private static final DateTimeFormatter BUILD_DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d HH:mm:ss yyyy",
		Locale.ROOT);
	/** Long running operation boundary. */
	@FunctionalInterface
	public interface Execute
	{
		/**
		 * Runs a literal operation with file-backed diagnostics.
		 *
		 * @param command literal argument vector
		 * @param directory current working directory
		 * @param environment complete explicit child environment
		 * @param log owned diagnostic log
		 * @return process exit status
		 * @throws IOException if the process cannot start or finish
		 */
		int run(List<String> command, Path directory, Map<String, String> environment, Path log) throws IOException;
	}

	/** Native-inputs document in the attempt scratch directory and in a compile handoff. */
	private static final String NATIVE_INPUTS = "native-inputs.json";
	/** Archive of the handed-over executables in a compile handoff. */
	private static final String COMPILED_OUTPUTS = "compiled-outputs.tar";

	/**
	 * Values that the operations after {@link #prepare} share.
	 *
	 * @param scratch    owned attempt scratch directory
	 * @param operations recorded shared package operations script
	 * @param launcher   recorded fork tooling launcher
	 * @param selected   space-separated selected binaries
	 * @param variables  mutable explicit process environment
	 * @param target     Cargo output directory of the compile
	 */
	private record Prepared(Path scratch, Path operations, Path launcher, String selected,
		Map<String, String> variables, Path target)
	{
	}

	/** Borrowed bounded JSON services. */
	private final ToolingScope scope;
	/** Small output process boundary. */
	private final SystemCommands.Capture capture;
	/** Streaming long process boundary. */
	private final Execute execute;
	/** Current complete process environment. */
	private final Map<String, String> environment;
	/** Compile settings that the release receipt records. */
	private final Map<String, String> recorded;
	/** Current native runner OS. */
	private final String runnerOs;
	/** Package archive that the release published for the rebuilt target; the rebuild is compared with it. */
	private final Path publishedPackage;
	/**
	 * Shell that starts the recorded scripts and Maven: {@code CODEX_TOOLING_BASH} of the process environment, or
	 * {@code bash} when the environment does not set it.
	 */
	private final String bash;

	/**
	 * Retains explicit current process settings.
	 *
	 * @param scope            borrowed JSON services
	 * @param capture          bounded small-process boundary
	 * @param execute          long-running operation boundary
	 * @param environment      complete current environment
	 * @param recorded         compile settings from {@code recordedSettings}; empty to build with the current settings
	 * @param runnerOs         Linux, macOS or Windows
	 * @param publishedPackage package archive that the release published for the rebuilt target
	 * @throws NullPointerException if {@code publishedPackage} is null
	 */
	public ReleaseReproductionRecipe(ToolingScope scope, SystemCommands.Capture capture, Execute execute,
		Map<String, String> environment, Map<String, String> recorded, String runnerOs, Path publishedPackage)
	{
		requireThat(publishedPackage, "publishedPackage").isNotNull();
		this.scope = scope;
		this.capture = capture;
		this.execute = execute;
		this.environment = Map.copyOf(environment);
		this.recorded = Map.copyOf(recorded);
		this.runnerOs = runnerOs;
		this.publishedPackage = publishedPackage;
		// Windows finds the Linux subsystem's bash by bare name, not the Git bash that the runner names here
		this.bash = environment.getOrDefault("CODEX_TOOLING_BASH", "bash");
	}

	/**
	 * Returns the settings of a recorded compile that change the bytes of its executables.
	 *
	 * @param nativeBuild {@code native_build}, or its {@code compile_host}, from an authenticated release receipt
	 * @return the recorded settings by variable name
	 */
	public static Map<String, String> recordedSettings(JsonNode nativeBuild)
	{
		JsonNode environment = nativeBuild.path("operations").path(0).path("environment");
		Map<String, String> settings = new HashMap<>();
		for (String name : List.of("CARGO_HOME", "CARGO_TARGET_DIR", "CARGO_PROFILE_RELEASE_CODEGEN_UNITS", "RUSTFLAGS",
			"CFLAGS", "CXXFLAGS", "SOURCE_DATE_EPOCH"))
			if (environment.path(name).isString())
				settings.put(name, environment.path(name).asString());
		return Map.copyOf(settings);
	}

	/**
	 * Returns the OpenSSL build date held by the published executables. OpenSSL takes it from
	 * {@code SOURCE_DATE_EPOCH}, and a release may link a library that an earlier build compiled, so the receipt cannot
	 * supply it.
	 *
	 * @param publishedArchive gzip-compressed tar archive of the published CLI package
	 * @return the date in seconds since the Unix epoch, or empty if no executable under {@code bin/} holds one
	 * @throws IOException if the archive cannot be read, or its executables hold different dates
	 */
	public static Optional<String> publishedBuildDate(Path publishedArchive) throws IOException
	{
		Set<String> dates = new HashSet<>();
		try (TarArchiveInputStream tar = new TarArchiveInputStream(
			new GzipCompressorInputStream(Files.newInputStream(publishedArchive))))
		{
			byte[] buffer = new byte[1 << 16];
			for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry())
			{
				if (!entry.isFile() || !entry.getName().startsWith("bin/"))
					continue;
				int kept = 0;
				for (int read = tar.read(buffer, kept, buffer.length - kept); read != -1;
					read = tar.read(buffer, kept, buffer.length - kept))
				{
					int length = kept + read;
					Matcher matcher = BUILD_DATE.matcher(new String(buffer, 0, length, StandardCharsets.ISO_8859_1));
					while (matcher.find())
						dates.add(matcher.group(1));
					// Carry the end of this block over, so that a date lying across two blocks is found
					kept = Math.min(length, BUILD_DATE_BYTES);
					System.arraycopy(buffer, length - kept, buffer, 0, kept);
				}
			}
		}
		if (dates.size() > 1)
			throw new IOException("Published executables hold different OpenSSL build dates: " + dates);
		return dates.stream().findFirst().map(date -> Long.toString(LocalDateTime.parse(
			date.replaceAll(" +", " "), BUILD_DATE_FORMAT).toEpochSecond(ZoneOffset.UTC)));
	}

	/**
	 * Compiles the executables of a target whose release compiled them on a separate host, and hands them over.
	 * <p>
	 * The handoff directory receives {@code native-inputs.json}, which describes this compile host, and
	 * {@code compiled-outputs.tar}, which holds the pre-strip executables and their dSYM bundles. Pass the directory to
	 * {@link #build} on the packaging host.
	 *
	 * @param release independently authenticated recipe
	 * @param state   exclusively owned fresh attempt
	 * @param source  verified current source directory
	 * @param handoff directory to create for the handoff
	 * @throws IOException if a required operation is missing or fails
	 */
	public void compile(ReleaseReproductionSource.Release release, ReleaseReproductionState state, Path source,
		Path handoff) throws IOException
	{
		Prepared prepared = prepare(release, state, source);
		Path root = state.root();
		Map<String, String> compileVariables = compileVariables(prepared);
		run("build-binaries", buildBinaries(release, prepared, null, root), source.resolve("codex-rs"),
			compileVariables, prepared.scratch());
		Files.createDirectory(handoff);
		List<String> recorder = new ArrayList<>(helper(prepared.launcher(), "release-native-inputs", "--build-result",
			root.resolve("build_result").toString(), "--target", release.target(), "--output",
			handoff.resolve(NATIVE_INPUTS).toString()));
		recorder.addAll(observations(compileVariables, true));
		run("native-inputs", recorder, source, compileVariables, prepared.scratch());
		List<String> capture = new ArrayList<>(helper(prepared.launcher(), "compiled-output-handoff", "capture",
			"--release-dir", prepared.target().resolve(release.target()).resolve("release").toString(),
			"--target", release.target(), "--source-commit", release.sourceCommit(), "--output",
			handoff.resolve(COMPILED_OUTPUTS).toString(), "--binaries"));
		capture.addAll(List.of(prepared.selected().split(" ")));
		run("compiled-output-handoff", capture, source, prepared.variables(), prepared.scratch());
		required(handoff.resolve(NATIVE_INPUTS));
		required(handoff.resolve(COMPILED_OUTPUTS));
	}

	/**
	 * Runs the recorded fork runtime and fresh native operations in production order.
	 * <p>
	 * With a handoff from {@link #compile}, the build operation installs the handed-over executables instead of
	 * compiling them, and the recorded native inputs embed the compile host's observations.
	 *
	 * @param release  independently authenticated recipe
	 * @param state    exclusively owned fresh attempt
	 * @param source   verified current source directory
	 * @param compiled handoff directory from the compile host, or {@code null} to compile on this host
	 * @return finalized compressed CLI archive
	 * @throws IOException if a required operation is missing or fails
	 */
	public Path build(ReleaseReproductionSource.Release release, ReleaseReproductionState state, Path source,
		Path compiled) throws IOException
	{
		Prepared prepared = prepare(release, state, source);
		Path root = state.root();
		Path scratch = prepared.scratch();
		Path fork = root.resolve("fork_checkout");
		Path launcher = prepared.launcher();
		Map<String, String> variables = prepared.variables();
		String packagePython = variables.get("CODEX_PACKAGE_PYTHON");
		if (packagePython == null || packagePython.isEmpty())
			throw new IOException("prerequisite_unavailable: the workflow did not supply CODEX_PACKAGE_PYTHON");
		Path packagePythonDirectory = Path.of(packagePython).getParent();
		Path voiceBuild = scratch.resolve("voice-build");
		PublishedPackageComparison comparison = new PublishedPackageComparison(publishedPackage,
			root.resolve("build_result").resolve("mismatch"));
		// The voice script accepts only paths that start with a slash, so the shell converts them, and it starts the
		// script by its relative path from the source directory
		// Git bash renames the Windows variable SystemRoot and reports an ARM64 host as AMD64, so the shell sets both
		// again for the script
		run("voice-build", List.of(bash, "-c", "if [[ -n \"${VOICE_WINDOWS_SYSTEM_ROOT:-}\" ]]; then " +
				"export SystemRoot=\"$VOICE_WINDOWS_SYSTEM_ROOT\" " +
				"PROCESSOR_ARCHITECTURE=\"$VOICE_WINDOWS_HOST_ARCH\"; fi && " +
				"root=\"$(cd -- \"$1\" && pwd -P)\" && " +
				"results=\"$(cd -- \"$2\" && pwd -P)\" && " +
				"exec \"$BASH\" .github/scripts/codex-voice-runtime.sh build --upstream-root \"$root\" " +
				"--target \"$3\" --build-commit \"$4\" --result-dir \"$results/voice-build\"", "voice-build",
			source.toString(), scratch.toString(), release.target(), release.sourceCommit()), source,
			withRunnerTemporary(variables), scratch);
		comparison.compareVoice(voiceBuild.resolve("release"));
		Map<String, String> compileVariables = compileVariables(prepared);
		// The release builds, packages and smoke-tests with a Python that it sets up after the voice build
		run("build-binaries", buildBinaries(release, prepared, compiled, root), source.resolve("codex-rs"),
			withFirstOnPath(compileVariables, packagePythonDirectory), scratch);
		Map<String, String> packageVariables = withFirstOnPath(variables, packagePythonDirectory);
		Path staging = scratch.resolve("staging");
		run("archive-packages", List.of(bash, prepared.operations().toString(), "archive-packages", "--target",
			release.target(), "--runner-os", runnerOs, "--binaries", prepared.selected(), "--target-dir",
			prepared.target().toString(), "--source-root", source.toString(), "--workspace",
			source.toString(), "--runner-temp", staging.toString(), "--package-version", release.version(),
			"--result-dir", root.resolve("archive_result").toString(), "--voice-release-dir",
			voiceBuild.resolve("release").toString(), "--voice-build-commit", release.sourceCommit(),
			"--tooling-launcher", launcher.toString()), source.resolve("codex-rs"), packageVariables, scratch);
		Path archiveRoot = source.resolve("dist").resolve(release.target());
		Path archive = archiveRoot.resolve(ReleaseManifestSchema.packageName(release.target()));
		comparison.compareExecutables(archive);
		String separator = ":";
		if (runnerOs.equals("Windows"))
			separator = ";";
		String pythonPath = source.resolve("scripts") + separator + source.resolve("sdk/python/src") +
			separator + source.resolve("sdk/python/tests");
		if (environment.containsKey("PYTHONPATH"))
			pythonPath += separator + environment.get("PYTHONPATH");
		variables.put("PYTHONPATH", pythonPath);
		packageVariables.put("PYTHONPATH", pythonPath);
		for (String compression : List.of("gzip", "zstd"))
		{
			String extension = "zst";
			if (compression.equals("gzip"))
				extension = "gz";
			run("smoke-" + compression, List.of("uv", "run", "--frozen", "pytest", "-v", "--package-target",
				release.target(), "--symbols-archive", source.resolve("symbols-dist").resolve(release.target()).
					resolve("codex-symbols-" + release.target() + ".tar.gz").toString(), "--basetemp",
				scratch.resolve("package-smoke-" + compression).toString(), "--compression", compression,
				"--cli-archive", archiveRoot.resolve("codex-package-" + release.target() + ".tar." + extension).toString(),
				"--app-server-archive", archiveRoot.resolve("codex-app-server-package-" + release.target() + ".tar." +
					extension).toString(), "test_codex_package.py"), source.resolve("scripts/codex_package/smoke_tests"),
				packageVariables, scratch);
		}
		run("legal-finalize", helper(launcher, "package-license", "finalize", "--metadata-root", fork.toString(),
			"--upstream-root", source.toString(), "--package-root", staging.toString(), "--archive-root",
			archiveRoot.toString(), "--target", release.target()), source, variables, scratch);
		verifyVoice(release, source, launcher, voiceBuild, archive, variables, scratch);
		List<String> recorder = new ArrayList<>(helper(launcher, "release-native-inputs", "--build-result",
			root.resolve("build_result").toString(), "--archive-result", root.resolve("archive_result").toString(),
			"--target", release.target(), "--package-root", staging.toString(), "--output",
			scratch.resolve(NATIVE_INPUTS).toString()));
		if (compiled != null)
			recorder.addAll(List.of("--compile-inputs", compiled.resolve(NATIVE_INPUTS).toString()));
		recorder.addAll(observations(compileVariables, compiled == null));
		run("native-inputs", recorder, source, compileVariables, scratch);
		required(archive);
		return archive;
	}

	/**
	 * Builds the recorded fork runtime and runs the operations that precede compilation.
	 *
	 * @param release independently authenticated recipe
	 * @param state   exclusively owned fresh attempt
	 * @param source  verified current source directory
	 * @return values that the later operations share
	 * @throws IOException if a required operation is missing or fails
	 */
	private Prepared prepare(ReleaseReproductionSource.Release release, ReleaseReproductionState state, Path source)
		throws IOException
	{
		Path root = state.root();
		for (String directory : List.of("cargo_target", "build_result", "archive_result"))
			try (Stream<Path> children = Files.list(root.resolve(directory)))
			{
				if (children.findAny().isPresent())
					throw new IOException("build_failed: fresh output required: " + directory);
			}
		// The compiler writes this path into the executables, so a rebuild needs the release's own.
		Path target = root.resolve("cargo_target");
		if (recorded.containsKey("CARGO_TARGET_DIR"))
		{
			target = Path.of(recorded.get("CARGO_TARGET_DIR"));
			if (Files.exists(target))
				try (Stream<Path> children = Files.list(target))
				{
					if (children.findAny().isPresent())
						throw new IOException("build_failed: fresh output required: " + target);
				}
		}
		Path scratch = root.resolve("scratch");
		Path fork = root.resolve("fork_checkout");
		Path tooling = scratch.resolve("tooling");
		Files.createDirectory(tooling);
		Files.createDirectory(tooling.resolve("tmp"));
		Path pom = fork.resolve("tooling/cli/pom.xml");
		required(pom);
		Path operations = source.resolve(".github/scripts/codex-package-operations.sh");
		Path voice = source.resolve(".github/scripts/codex-voice-runtime.sh");
		required(operations);
		required(voice);
		Map<String, String> variables = new HashMap<>(environment);
		variables.put("CODEX_UNLEASHED_BUILD_NUMBER", release.buildNumber().toString());
		variables.put("CARGO_TARGET_DIR", target.toString());
		variables.put("TMPDIR", scratch.toString());
		variables.put("TMP", scratch.toString());
		variables.put("TEMP", scratch.toString());
		if (release.target().contains("apple-darwin"))
			variables.put("MACOSX_DEPLOYMENT_TARGET", "14.0");
		if (release.target().equals("x86_64-pc-windows-msvc"))
			variables.put("LIBSQLITE3_FLAGS", "SQLITE_DISABLE_INTRINSIC");
		Path cache = tooling.resolve("maven");
		String suppliedCache = environment.get("MAVEN_REPOSITORY");
		if (suppliedCache != null && !suppliedCache.isEmpty())
			cache = Path.of(suppliedCache).toAbsolutePath();
		// Maven is a batch file on Windows, which a process cannot start, so the shell runs Maven's script
		run("recorded-runtime", List.of(bash, "-c", "exec mvn \"$@\"", "mvn", "-q", "-B", "-ntp", "-f", pom.toString(), "-Pruntime",
			"-DskipTests", "-Dtooling.build.directory=" + tooling.resolve("build"),
			"-Dmaven.repo.local=" + cache, "-Djava.io.tmpdir=" + tooling.resolve("tmp"), "package"),
			fork, variables, scratch);
		Path launcher = tooling.resolve("build/runtime/bin/codex-tooling");
		required(launcher);
		variables.put("CODEX_TOOLING", launcher.toString());
		String selected = small(List.of(bash, operations.toString(), "select-binaries", "--runner-os",
			runnerOs, "--build-mode", "release", "--build-system", "cargo"), source, scratch, variables).strip();
		if (!selected.matches("[a-z0-9-]+(?: [a-z0-9-]+)*"))
			throw new IOException("Invalid shared binary selection");
		String profiles = small(List.of(bash, operations.toString(), "profile-env", "--target",
			release.target(), "--build-mode", "release"), source, scratch, variables);
		for (String line : profiles.lines().toList())
		{
			if (!line.matches("CARGO_PROFILE_RELEASE_SPLIT_DEBUGINFO=(packed|off)"))
				throw new IOException("Unexpected shared release profile assignment");
			int delimiter = line.indexOf('=');
			variables.put(line.substring(0, delimiter), line.substring(delimiter + 1));
		}
		run("source-identity", helper(launcher, "package-identity", "source", "--source-root", source.toString(),
			"--version", release.version().split("\\+", -1)[0], "--build", release.buildNumber().toString()),
			source, variables, scratch);
		if (runnerOs.equals("Windows"))
		{
			for (String name : List.of("VOICE_WINDOWS_SYSTEM_ROOT", "VOICE_WINDOWS_HOST_ARCH"))
				if (!variables.containsKey(name) || variables.get(name).isEmpty())
					throw new IOException("prerequisite_unavailable: Windows voice setup did not supply " + name);
			variables.put("SystemRoot", variables.get("VOICE_WINDOWS_SYSTEM_ROOT"));
			variables.put("PROCESSOR_ARCHITECTURE", variables.get("VOICE_WINDOWS_HOST_ARCH"));
			variables.put("GIT_REDIRECT_STDIN", "NUL");
		}
		return new Prepared(scratch, operations, launcher, selected, variables, target);
	}

	/**
	 * Returns the shared build operation's argument vector.
	 *
	 * @param release  independently authenticated recipe
	 * @param prepared values from {@link #prepare}
	 * @param compiled handoff directory from the compile host, or {@code null} to compile on this host
	 * @param root     owned attempt directory
	 * @return literal argument vector
	 */
	private List<String> buildBinaries(ReleaseReproductionSource.Release release, Prepared prepared, Path compiled,
		Path root)
	{
		List<String> command = new ArrayList<>(List.of(bash, prepared.operations().toString(), "build-binaries",
			"--target", release.target(), "--runner-os", runnerOs, "--build-mode", "release", "--binaries",
			prepared.selected(), "--target-dir", prepared.target().toString(), "--result-dir",
			root.resolve("build_result").toString()));
		if (compiled != null)
			command.addAll(List.of("--restored-final-outputs", compiled.toString()));
		return command;
	}

	/**
	 * Returns the environment of the compile: the current one with the release's recorded settings applied.
	 *
	 * @param prepared values from {@link #prepare}
	 * @return a new environment
	 */
	private Map<String, String> compileVariables(Prepared prepared)
	{
		Map<String, String> variables = new HashMap<>(prepared.variables());
		variables.putAll(recorded);
		return variables;
	}

	/**
	 * Gives a stage the runner's own temporary directory instead of the attempt's scratch directory.
	 *
	 * @param variables the variables of the other stages
	 * @return a copy whose {@code TMPDIR}, {@code TMP} and {@code TEMP} are those of the calling environment, and are
	 *   absent where it has none
	 */
	private Map<String, String> withRunnerTemporary(Map<String, String> variables)
	{
		Map<String, String> result = new HashMap<>(variables);
		for (String name : List.of("TMPDIR", "TMP", "TEMP"))
		{
			String value = environment.get(name);
			if (value == null)
				result.remove(name);
			else
				result.put(name, value);
		}
		return result;
	}

	/**
	 * Returns a copy of an environment whose program search starts in a directory.
	 *
	 * @param variables environment to copy
	 * @param directory directory to search first
	 * @return a new environment
	 */
	private Map<String, String> withFirstOnPath(Map<String, String> variables, Path directory)
	{
		Map<String, String> result = new HashMap<>(variables);
		// Windows names the variable Path, and a second spelling would leave the program search to chance
		String name = result.keySet().stream().filter(key -> key.equalsIgnoreCase("PATH")).findFirst().
			orElse("PATH");
		String separator;
		if (runnerOs.equals("Windows"))
			separator = ";";
		else
			separator = ":";
		String first = directory.toString();
		result.merge(name, first, (rest, added) -> added + separator + rest);
		return result;
	}

	/**
	 * Returns the runner and V8 options that the native-inputs recorder observes from the current environment.
	 *
	 * @param variables explicit process environment
	 * @param v8        whether to pass the configured V8 archive
	 * @return option tokens
	 */
	private static List<String> observations(Map<String, String> variables, boolean v8)
	{
		List<String> options = new ArrayList<>();
		for (Map.Entry<String, String> option : Map.of("RUNNER_ARCH", "--runner-arch", "ImageOS", "--image-os",
			"ImageVersion", "--image-version").entrySet())
			if (variables.containsKey(option.getKey()))
				options.addAll(List.of(option.getValue(), variables.get(option.getKey())));
		String archive = variables.get("RUSTY_V8_ARCHIVE");
		if (v8 && archive != null && !archive.isEmpty())
			options.addAll(List.of("--configured-v8-archive", archive));
		return options;
	}

	/**
	 * Runs the existing finalized primary archive voice verification boundary.
	 *
	 * @param release authenticated release identity
	 * @param source owned source directory
	 * @param launcher recorded fork tooling launcher
	 * @param voiceBuild fresh voice build output
	 * @param archive finalized compressed package
	 * @param variables explicit process environment
	 * @param scratch owned attempt scratch directory
	 * @throws IOException if the required operation cannot complete
	 */
	private void verifyVoice(ReleaseReproductionSource.Release release, Path source, Path launcher, Path voiceBuild,
		Path archive, Map<String, String> variables, Path scratch) throws IOException
	{
		// The voice package verifier rejects a package path without a space, as does the installer check for its output.
		Path gzipPackage = scratch.resolve("final primary gzip package");
		Path zstdPackage = scratch.resolve("final primary zstd package");
		Files.createDirectory(gzipPackage);
		Files.createDirectory(zstdPackage);
		run("extract-final-gzip", List.of("tar", "-xzf", archive.toString(), "-C", gzipPackage.toString()), source,
			variables, scratch);
		String resolved = small(List.of("python", "-m", "codex_package.archive", "resolve-zstd"), source,
			scratch, variables);
		if (resolved.length() > ReleaseManifestSchema.MAX_DOCUMENT_BYTES)
			throw new IOException("Resolved zstd argument vector exceeds the document bound");
		JsonNode vector = scope.getJsonMapper().readTree(resolved);
		if (!vector.isArray() || vector.isEmpty() || vector.size() > 64)
			throw new IOException("Invalid recorded zstd resolver response");
		List<String> decompressor = new ArrayList<>();
		for (JsonNode argument : vector)
		{
			if (!argument.isString() || argument.asString().indexOf('\0') >= 0)
				throw new IOException("Invalid recorded zstd resolver argument");
			decompressor.add(argument.asString());
		}
		Path tar = scratch.resolve("final-primary.tar");
		decompressor.addAll(List.of("-d", "-o", tar.toString(), archive.getParent().resolve(
			"codex-package-" + release.target() + ".tar.zst").toString()));
		run("decompress-final-zstd", decompressor, source, variables, scratch);
		run("extract-final-zstd", List.of("tar", "-xf", tar.toString(), "-C", zstdPackage.toString()), source,
			variables, scratch);
		verifyPackage(release, source, launcher, voiceBuild, gzipPackage, variables, scratch, "gzip");
		verifyPackage(release, source, launcher, voiceBuild, zstdPackage, variables, scratch, "zstd");
		Path assets = Files.createDirectory(scratch.resolve("installer-assets"));
		Files.copy(archive, assets.resolve(archive.getFileName()));
		Files.writeString(assets.resolve("SHA256SUMS"), Sha256.digest(archive) + "  " + archive.getFileName() + "\n");
		Path installed = scratch.resolve("installed voice package");
		Path installer = scratch.getParent().resolve("fork_checkout/.github/scripts/verify-voice-installer.mjs");
		required(installer);
		run("installer-verification", List.of("node", installer.toString(), "--upstream-root", source.toString(),
			"--assets", assets.toString(), "--target", release.target(), "--package-version", release.version(),
			"--scratch-root", scratch.toString(), "--installed-package-output", installed.toString(),
			"--evidence-dir", scratch.resolve("voice-installer-evidence").toString()), source, variables, scratch);
		verifyPackage(release, source, launcher, voiceBuild, installed, variables, scratch, "installed");
	}

	/**
	 * Invokes the recorded final voice verifier for an extracted or installed package.
	 *
	 * @param release authenticated release identity
	 * @param source owned source directory
	 * @param launcher recorded fork tooling launcher
	 * @param voiceBuild fresh voice build output
	 * @param packageRoot extracted package directory
	 * @param variables explicit process environment
	 * @param scratch owned attempt scratch directory
	 * @param name operation evidence name
	 * @throws IOException if the required operation cannot complete
	 */
	private void verifyPackage(ReleaseReproductionSource.Release release, Path source, Path launcher, Path voiceBuild,
		Path packageRoot, Map<String, String> variables, Path scratch, String name) throws IOException
	{
		String suffix = "";
		if (runnerOs.equals("Windows"))
			suffix = ".exe";
		run("voice-final-" + name, helper(launcher, "voice-runtime", "verify", "--package-dir", packageRoot.toString(),
			"--upstream-root", source.toString(), "--target", release.target(), "--build-commit", release.sourceCommit(),
			"--package-version", release.version(), "--test-binary",
			voiceBuild.resolve("verification/packaged-runtime-test-bin" + suffix).toString(), "--installed-test-binary",
			voiceBuild.resolve("verification/installed-package-runtime-test-bin" + suffix).toString(), "--evidence-dir",
			scratch.resolve("voice-final-evidence-" + name).toString()), source, variables, scratch);
	}

	/**
	 * Runs one required stage and names failed or unavailable prerequisites.
	 *
	 * @param stage failed recipe stage when available
	 * @param command literal process argument vector
	 * @param directory current process working directory
	 * @param variables explicit process environment
	 * @param scratch owned attempt scratch directory
	 * @throws IOException if the required operation cannot complete
	 */
	private void run(String stage, List<String> command, Path directory, Map<String, String> variables, Path scratch)
		throws IOException
	{
		int status;
		try
		{
			status = execute.run(command, directory, Map.copyOf(variables), scratch.resolve(stage + ".log"));
		}
		catch (IOException failure)
		{
			throw new IOException("prerequisite_unavailable: " + stage + ": " + failure.getMessage(), failure);
		}
		if (status != 0)
		{
			String kind = "build_failed: ";
			if (status == 127)
				kind = "prerequisite_unavailable: ";
			throw new IOException(kind + stage + ": exit " + status);
		}
	}

	/**
	 * Captures a small shared operation's output.
	 *
	 * @param command literal process argument vector
	 * @param directory current process working directory
	 * @param scratch owned attempt scratch directory
	 * @param variables explicit process environment
	 * @return bounded successful command output
	 * @throws IOException if the required operation cannot complete
	 */
	private String small(List<String> command, Path directory, Path scratch, Map<String, String> variables)
		throws IOException
	{
		SystemCommands.Result result = capture.capture(command, directory, scratch, variables);
		if (result.status() != 0)
			throw new IOException("prerequisite_unavailable: shared recipe: " + result.stderr());
		return result.stdout();
	}

	/**
	 * Builds the existing recorded launcher vector literally.
	 *
	 * @param launcher recorded fork tooling launcher
	 * @param arguments literal operation arguments
	 * @return literal recorded launcher arguments
	 */
	private List<String> helper(Path launcher, String... arguments)
	{
		List<String> command = new ArrayList<>(List.of(bash, launcher.toString()));
		command.addAll(List.of(arguments));
		return List.copyOf(command);
	}

	/**
	 * Requires a real recipe input at its use boundary.
	 *
	 * @param path current filesystem path
	 * @throws IOException if the required operation cannot complete
	 */
	private static void required(Path path) throws IOException
	{
		if (!Files.isRegularFile(path))
			throw new IOException("prerequisite_unavailable: missing recorded recipe input: " + path);
	}
}
