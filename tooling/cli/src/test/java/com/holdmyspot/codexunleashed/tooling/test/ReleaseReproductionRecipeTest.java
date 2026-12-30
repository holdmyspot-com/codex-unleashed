package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.Main;
import com.holdmyspot.codexunleashed.tooling.ReleaseManifestSchema;
import com.holdmyspot.codexunleashed.tooling.ReleaseReproductionRecipe;
import com.holdmyspot.codexunleashed.tooling.ReleaseReproductionSource;
import com.holdmyspot.codexunleashed.tooling.ReleaseReproductionState;
import com.holdmyspot.codexunleashed.tooling.SystemCommands;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.Optional;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.commons.io.file.PathUtils;
import org.testng.annotations.Test;
import tools.jackson.databind.JsonNode;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/** Exercises literal recipe composition through in-memory process collaborators. */
public final class ReleaseReproductionRecipeTest
{
	/** Target whose release compiles on a separate host. */
	private static final String DARWIN = "x86_64-apple-darwin";
	/** Executables of a fixture package whose rebuild matches its published copy. */
	private static final Map<String, String> EXECUTABLES = Map.of("bin/codex", "codex executable");

	/** Creates recipe checks. */
	public ReleaseReproductionRecipeTest()
	{
	}

	/** Shell that the runner names, which differs from the {@code bash} that a program search would find. */
	private static final String RUNNER_BASH = "/runner tools/bash";

	/** Interpreter that the workflow names for the steps that the release runs with its packaging Python. */
	private static final String PACKAGE_PYTHON = "/python 3.12/bin/python3";
	// Its text takes the separators of the operating system that runs the test, as the recipe's search path does.
	private static final Path PACKAGE_PYTHON_DIRECTORY = Path.of(PACKAGE_PYTHON).getParent();

	/**
	 * Executes the unchanged symbolic recipe despite different observed host facts.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void freshLiteralProductionOrder() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-recipe-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64),
				"x86_64-unknown-linux-musl");
			Path source = Files.createDirectory(root.resolve("current source with spaces"));
			input(source.resolve(".github/scripts/codex-package-operations.sh"));
			input(source.resolve(".github/scripts/codex-voice-runtime.sh"));
			input(state.root().resolve("fork_checkout/tooling/cli/pom.xml"));
			input(state.root().resolve("fork_checkout/.github/scripts/verify-voice-installer.mjs"));
			Map<String, String> published = Map.of("bin/codex", "codex executable",
				"codex-resources/voice/bin/codex-voice-host", "voice host", "codex-resources/voice/runtime.json", "{}",
				"codex-resources/voice/lib/libgstreamer.so", "library", "codex-resources/voice/LICENSE", "licence");
			packageArchive(root.resolve("published.tar.gz"), published);
			List<String> stages = new ArrayList<>();
			List<List<String>> commands = new ArrayList<>();
			Map<String, String> searchPaths = new HashMap<>();
			Map<String, List<String>> temporaryDirectories = new HashMap<>();
			ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope,
				(command, directory, temporary, environment) ->
				{
					commands.add(List.copyOf(command));
					String response = "[\"zstd\"]\n";
					if (command.contains("select-binaries"))
						response = "codex codex-app-server\n";
					else if (command.contains("profile-env"))
						response = "CARGO_PROFILE_RELEASE_SPLIT_DEBUGINFO=off\n";
					return new SystemCommands.Result(0, response, "optional observation unavailable");
				}, (command, directory, environment, log) ->
				{
					commands.add(List.copyOf(command));
					String stage = log.getFileName().toString().replace(".log", "");
					stages.add(stage);
					searchPaths.put(stage, environment.get("PATH"));
					temporaryDirectories.put(stage, Stream.of("TMPDIR", "TMP", "TEMP").
						map(name -> environment.getOrDefault(name, "absent")).toList());
					requireThat(environment.get("CODEX_UNLEASHED_BUILD_NUMBER"), "decimalBuild").isEqualTo(
						"999999999999999999999999999999");
					requireThat(environment.get("EMPTY_INPUT"), "emptyInput").isEqualTo("");
					requireThat(environment.containsKey("ABSENT_INPUT"), "absentInput").isFalse();
					requireThat(environment.get("CARGO_TARGET_DIR"), "freshTarget").isEqualTo(
						state.root().resolve("cargo_target").toString());
					if (stage.equals("recorded-runtime"))
						input(state.root().resolve("scratch/tooling/build/runtime/bin/codex-tooling"));
					if (stage.equals("voice-build"))
						voiceRelease(state, Map.of("codex-voice-host", "voice host", "runtime/runtime.json", "{}",
							"runtime/lib/libgstreamer.so", "library"));
					if (stage.equals("archive-packages"))
						packageArchive(source.resolve(
							"dist/x86_64-unknown-linux-musl/codex-package-x86_64-unknown-linux-musl.tar.gz"), EXECUTABLES);
					return 0;
				}, Map.of("EMPTY_INPUT", "", "ImageOS", "", "ImageVersion", "different-image", "CODEX_TOOLING_BASH",
					RUNNER_BASH, "CODEX_PACKAGE_PYTHON", PACKAGE_PYTHON, "PATH", "/usr/bin", "TMPDIR", "/runner temporary"),
					Map.of(), "Linux", root.resolve("published.tar.gz"));
			Path archive = recipe.build(release(), state, source, null);
			List<String> recorder = commands.getLast();
			requireThat(recorder.contains("--image-os"), "presentEmptyImageRecorded").isTrue();
			requireThat(recorder.get(recorder.indexOf("--image-os") + 1), "emptyImageValue").isEqualTo("");
			requireThat(Files.isRegularFile(archive), "archivePresent").isTrue();
			requireThat(stages, "productionStages").isEqualTo(List.of("recorded-runtime", "source-identity",
				"voice-build", "build-binaries", "archive-packages", "smoke-gzip", "smoke-zstd", "legal-finalize",
				"extract-final-gzip", "decompress-final-zstd", "extract-final-zstd", "voice-final-gzip",
				"voice-final-zstd", "installer-verification", "voice-final-installed", "native-inputs"));
			// Windows finds another bash by bare name, and cannot start Maven's script at all.
			requireThat(commands.stream().map(List::getFirst).toList(), "programs").doesNotContain("bash").
				doesNotContain("mvn");
			List<String> runtimeBuild = commands.stream().filter(command -> command.contains("-Pruntime")).findFirst().
				orElseThrow();
			requireThat(runtimeBuild.subList(0, 4), "mavenLaunch").isEqualTo(List.of(RUNNER_BASH, "-c",
				"exec mvn \"$@\"", "mvn"));
			// The release packages with another Python than it builds the voice component with.
			requireThat(searchPaths.get("voice-build"), "voicePath").isEqualTo("/usr/bin");
			for (String stage : List.of("build-binaries", "archive-packages", "smoke-gzip", "smoke-zstd"))
				requireThat(searchPaths.get(stage), stage + "Path").isEqualTo(PACKAGE_PYTHON_DIRECTORY + ":/usr/bin");
			// The compiled voice libraries keep their build folder's path, which lies in the temporary directory, so this
			// stage keeps the runner's own temporary variables, as the release's voice build did.
			requireThat(temporaryDirectories.get("voice-build"), "voiceTemporary").isEqualTo(
				List.of("/runner temporary", "absent", "absent"));
			String scratch = state.root().resolve("scratch").toString();
			requireThat(temporaryDirectories.get("build-binaries"), "compileTemporary").isEqualTo(
				List.of(scratch, scratch, scratch));
			// The voice script accepts only the shell's own form of a path, which on Windows differs from Java's.
			List<String> voiceBuild = commands.stream().filter(command -> command.contains("voice-build")).findFirst().
				orElseThrow();
			requireThat(voiceBuild, "voiceBuild").isEqualTo(List.of(RUNNER_BASH, "-c",
				"if [[ -n \"${VOICE_WINDOWS_SYSTEM_ROOT:-}\" ]]; then " +
					"export SystemRoot=\"$VOICE_WINDOWS_SYSTEM_ROOT\" " +
					"PROCESSOR_ARCHITECTURE=\"$VOICE_WINDOWS_HOST_ARCH\"; fi && " +
					"root=\"$(cd -- \"$1\" && pwd -P)\" && results=\"$(cd -- \"$2\" && pwd -P)\" && " +
					"exec \"$BASH\" .github/scripts/codex-voice-runtime.sh build --upstream-root \"$root\" " +
					"--target \"$3\" --build-commit \"$4\" --result-dir \"$results/voice-build\"", "voice-build",
				source.toString(), state.root().resolve("scratch").toString(), "x86_64-unknown-linux-musl",
				release().sourceCommit()));
			// The voice package verifier rejects a package path without a space.
			List<String> verifiedDirectories = commands.stream().filter(command -> command.contains("verify")).
				map(command -> Path.of(command.get(command.indexOf("--package-dir") + 1)).getFileName().toString()).
				toList();
			requireThat(verifiedDirectories, "verifiedDirectories").isEqualTo(List.of("final primary gzip package",
				"final primary zstd package", "installed voice package"));
			List<String> build = commands.stream().filter(command -> command.contains("build-binaries")).
				findFirst().orElseThrow();
			requireThat(build.get(1), "authenticatedSharedOperation").isEqualTo(
				source.resolve(".github/scripts/codex-package-operations.sh").toString());
			requireThat(build.get(build.indexOf("--target-dir") + 1), "currentTargetPath").isEqualTo(
				state.root().resolve("cargo_target").toString());
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Reports an actual missing recorded operation before any native process is requested.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void missingOperationIsPrerequisiteFailure() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-missing-recipe-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64),
				"x86_64-unknown-linux-musl");
			Path source = Files.createDirectory(root.resolve("source"));
			ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope,
				(command, directory, temporary, environment) ->
				{
					throw new AssertionError("Unexpected captured process");
				},
				(command, directory, environment, log) ->
				{
					throw new AssertionError("Unexpected native process");
				},
				Map.of(), Map.of(), "Linux", root.resolve("published.tar.gz"));
			String diagnostic = "";
			try
			{
				recipe.build(release(), state, source, null);
			}
			catch (IOException expected)
			{
				diagnostic = expected.getMessage();
			}
			requireThat(diagnostic, "realMissingPrerequisite").contains("prerequisite_unavailable:").contains("pom.xml");
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Rejects preseeded target binaries before any recorded operation may run.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void rejectsPreseededCargoTarget() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-preseed-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64),
				"x86_64-unknown-linux-musl");
			Files.writeString(state.root().resolve("cargo_target/completed-binary"), "untrusted");
			ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope,
				(command, directory, temporary, environment) ->
				{
					throw new AssertionError("Preseeded input reached an operation");
				}, (command, directory, environment, log) ->
				{
					throw new AssertionError("Preseeded input reached native execution");
				}, Map.of(), Map.of(), "Linux", root.resolve("published.tar.gz"));
			String detail = "";
			try
			{
				recipe.build(release(), state, root.resolve("source"), null);
			}
			catch (IOException failure)
			{
				detail = failure.getMessage();
			}
			requireThat(detail, "freshTargetRequired").contains("fresh output required: cargo_target");
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Compiles on the compile host and hands over the executables and the compile host's native inputs.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void compileHandsOverExecutables() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-compile-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64), DARWIN);
			Path source = Files.createDirectory(root.resolve("source"));
			Path handoff = root.resolve("handoff");
			List<String> stages = new ArrayList<>();
			List<List<String>> commands = new ArrayList<>();
			ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope, capture(),
				(command, directory, environment, log) ->
				{
					commands.add(List.copyOf(command));
					String stage = log.getFileName().toString().replace(".log", "");
					stages.add(stage);
					if (stage.equals("recorded-runtime"))
						input(state.root().resolve("scratch/tooling/build/runtime/bin/codex-tooling"));
					if (stage.equals("native-inputs"))
						input(handoff.resolve("native-inputs.json"));
					if (stage.equals("compiled-output-handoff"))
						input(handoff.resolve("compiled-outputs.tar"));
					return 0;
				}, Map.of("RUNNER_ARCH", "ARM64", "RUSTY_V8_ARCHIVE", "/v8/archive.a"), Map.of(), "macOS", root.resolve("published.tar.gz"));
			inputs(source, state);
			recipe.compile(release(DARWIN), state, source, handoff);
			requireThat(stages, "compileStages").isEqualTo(List.of("recorded-runtime", "source-identity",
				"build-binaries", "native-inputs", "compiled-output-handoff"));
			List<String> recorder = commands.get(3);
			requireThat(recorder, "compileRecorder").doesNotContain("--archive-result").doesNotContain("--package-root").
				contains("--configured-v8-archive");
			requireThat(recorder.get(recorder.indexOf("--output") + 1), "compileInputs").isEqualTo(
				handoff.resolve("native-inputs.json").toString());
			List<String> capture = commands.getLast();
			requireThat(capture.subList(capture.indexOf("--binaries") + 1, capture.size()), "handedOverBinaries").
				isEqualTo(List.of("codex", "codex-app-server"));
			requireThat(capture.get(capture.indexOf("--release-dir") + 1), "compiledReleaseDirectory").isEqualTo(
				state.root().resolve("cargo_target").resolve(DARWIN).resolve("release").toString());
			requireThat(commands.get(2), "compileBuild").doesNotContain("--restored-final-outputs");
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Installs handed-over executables on the packaging host and records the compile host's native inputs.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void packagingInstallsHandoff() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-handoff-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64), DARWIN);
			Path source = Files.createDirectory(root.resolve("source"));
			Path compiled = Files.createDirectory(root.resolve("compiled"));
			List<List<String>> commands = new ArrayList<>();
			ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope, capture(),
				(command, directory, environment, log) ->
				{
					commands.add(List.copyOf(command));
					String stage = log.getFileName().toString().replace(".log", "");
					if (stage.equals("recorded-runtime"))
						input(state.root().resolve("scratch/tooling/build/runtime/bin/codex-tooling"));
					if (stage.equals("archive-packages"))
						packageArchive(source.resolve("dist").resolve(DARWIN).resolve(
							ReleaseManifestSchema.packageName(DARWIN)), EXECUTABLES);
					return 0;
				}, Map.of("RUNNER_ARCH", "X64", "RUSTY_V8_ARCHIVE", "/v8/archive.a", "CODEX_PACKAGE_PYTHON", PACKAGE_PYTHON),
				Map.of(), "macOS", root.resolve("published.tar.gz"));
			inputs(source, state);
			packageArchive(root.resolve("published.tar.gz"), EXECUTABLES);
			recipe.build(release(DARWIN), state, source, compiled);
			List<String> build = commands.stream().filter(command -> command.contains("build-binaries")).
				findFirst().orElseThrow();
			requireThat(build.get(build.indexOf("--restored-final-outputs") + 1), "handoffInstalled").isEqualTo(
				compiled.toString());
			List<String> recorder = commands.getLast();
			requireThat(recorder.get(recorder.indexOf("--compile-inputs") + 1), "compileHostInputs").isEqualTo(
				compiled.resolve("native-inputs.json").toString());
			requireThat(recorder, "packagingRecorder").contains("--archive-result").
				doesNotContain("--configured-v8-archive");
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Prepends the packaging Python to the variable that Windows names {@code Path}, without adding a second variable.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void packagingPythonJoinsWindowsPath() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-windows-path-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			String target = "x86_64-pc-windows-msvc";
			ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64), target);
			Path source = Files.createDirectory(root.resolve("source"));
			Map<String, Map<String, String>> environments = new HashMap<>();
			ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope, capture(),
				(command, directory, environment, log) ->
				{
					String stage = log.getFileName().toString().replace(".log", "");
					environments.put(stage, Map.copyOf(environment));
					if (stage.equals("recorded-runtime"))
						input(state.root().resolve("scratch/tooling/build/runtime/bin/codex-tooling"));
					if (stage.equals("archive-packages"))
						packageArchive(source.resolve("dist").resolve(target).resolve(
							ReleaseManifestSchema.packageName(target)), EXECUTABLES);
					return 0;
				}, Map.of("CODEX_PACKAGE_PYTHON", PACKAGE_PYTHON, "Path", "C:\\tools", "VOICE_WINDOWS_SYSTEM_ROOT",
					"C:\\Windows", "VOICE_WINDOWS_HOST_ARCH", "AMD64"), Map.of(), "Windows", root.resolve("published.tar.gz"));
			inputs(source, state);
			packageArchive(root.resolve("published.tar.gz"), EXECUTABLES);
			recipe.build(release(target), state, source, null);
			Map<String, String> packaging = environments.get("archive-packages");
			requireThat(packaging.get("Path"), "packagingPath").isEqualTo(PACKAGE_PYTHON_DIRECTORY + ";C:\\tools");
			requireThat(packaging.containsKey("PATH"), "secondPathVariable").isFalse();
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Compiles with the settings and output directory that the release receipt records, because the compiler writes
	 * build paths into the executables.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void compilesWithRecordedSettings() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-recorded-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64), DARWIN);
			Path source = Files.createDirectory(root.resolve("source"));
			Path handoff = root.resolve("handoff");
			Path target = root.resolve("recorded target");
			List<List<String>> commands = new ArrayList<>();
			Map<String, Map<String, String>> environments = new HashMap<>();
			ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope, capture(),
				(command, directory, environment, log) ->
				{
					commands.add(List.copyOf(command));
					String stage = log.getFileName().toString().replace(".log", "");
					environments.put(stage, environment);
					if (stage.equals("recorded-runtime"))
						input(state.root().resolve("scratch/tooling/build/runtime/bin/codex-tooling"));
					if (stage.equals("native-inputs"))
						input(handoff.resolve("native-inputs.json"));
					if (stage.equals("compiled-output-handoff"))
						input(handoff.resolve("compiled-outputs.tar"));
					return 0;
				}, Map.of("CFLAGS", "-current"), Map.of("CARGO_TARGET_DIR", target.toString(), "CFLAGS", "-recorded"),
				"macOS", root.resolve("published.tar.gz"));
			inputs(source, state);
			recipe.compile(release(DARWIN), state, source, handoff);
			for (String stage : List.of("build-binaries", "native-inputs"))
			{
				requireThat(environments.get(stage).get("CFLAGS"), stage + "Flags").isEqualTo("-recorded");
				requireThat(environments.get(stage).get("CARGO_TARGET_DIR"), stage + "Target").isEqualTo(target.toString());
			}
			requireThat(environments.get("recorded-runtime").get("CFLAGS"), "toolingFlags").isEqualTo("-current");
			List<String> build = commands.get(2);
			requireThat(build.get(build.indexOf("--target-dir") + 1), "buildTarget").isEqualTo(target.toString());
			List<String> capture = commands.getLast();
			requireThat(capture.get(capture.indexOf("--release-dir") + 1), "compiledReleaseDirectory").isEqualTo(
				target.resolve(DARWIN).resolve("release").toString());
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Takes only the settings that change the compiled bytes from the receipt's first operation.
	 *
	 * @throws IOException if the fixture cannot be parsed
	 */
	@Test
	public void recordedSettingsHoldOnlyCompileInputs()
	{
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			JsonNode nativeBuild = scope.getJsonMapper().readTree("""
				{"operations": [{"environment": {"CARGO_HOME": "/h", "CARGO_TARGET_DIR": "/t", "RUSTFLAGS": "-r",
				"CFLAGS": "-c", "CXXFLAGS": "-x", "CARGO_PROFILE_RELEASE_CODEGEN_UNITS": "8", "PATH": "/p",
				"CARGO_BUILD_JOBS": "3"}}]}""");
			requireThat(ReleaseReproductionRecipe.recordedSettings(nativeBuild),
				"settings").isEqualTo(Map.of(
				"CARGO_HOME", "/h", "CARGO_TARGET_DIR", "/t", "RUSTFLAGS", "-r", "CFLAGS", "-c", "CXXFLAGS", "-x",
				"CARGO_PROFILE_RELEASE_CODEGEN_UNITS", "8"));
		}
	}

	/**
	 * Gives the compile exactly the date that the receipt records, or none: a release may reuse libraries that an earlier
	 * build compiled, so their date says nothing about the environment of the compile.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void recordedSettingsIgnoreThePublishedBuildDate() throws IOException
	{
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			JsonNode nativeBuild = scope.getJsonMapper().readTree("""
				{"operations": [{"environment": {"SOURCE_DATE_EPOCH": "5"}}]}""");
			requireThat(ReleaseReproductionRecipe.recordedSettings(nativeBuild), "recorded").
				isEqualTo(Map.of("SOURCE_DATE_EPOCH", "5"));
			requireThat(ReleaseReproductionRecipe.recordedSettings(scope.getJsonMapper().readTree("{}")), "absent").
				isEqualTo(Map.of());
		}
	}

	/**
	 * Reads the date of the published libraries wherever it lies in an executable.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void publishedBuildDateIsFound() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-date-");
		try
		{
			requireThat(ReleaseReproductionRecipe.publishedBuildDate(archive(root, "no date")), "none").
				isEqualTo(Optional.empty());
			// Longer than any read buffer, so that the date lies across a boundary for some buffer size
			for (int padding : new int[]{0, 65_530, 1_048_570})
				requireThat(ReleaseReproductionRecipe.publishedBuildDate(archive(root,
						"x".repeat(padding) + "built on: Tue Dec  1 09:24:40 2026 UTC\0")), "published").
					isEqualTo(Optional.of("1796117080"));
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Refuses executables with different build dates, which one setting cannot reproduce.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test(expectedExceptions = IOException.class, expectedExceptionsMessageRegExp = ".*different OpenSSL build dates.*")
	public void differentPublishedBuildDatesAreRefused() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-dates-");
		try
		{
			ReleaseReproductionRecipe.publishedBuildDate(archive(root,
				"built on: Tue Dec  1 09:24:40 2026 UTC", "built on: Wed Dec  2 09:24:40 2026 UTC"));
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Prints the published build date, which the libraries compiled before the rebuild need too.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void buildDateCommandPrintsThePublishedDate() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-date-command-");
		try
		{
			Files.move(archive(root, "built on: Tue Dec  1 09:24:40 2026 UTC\0"),
				root.resolve("codex-package-x86_64-unknown-linux-musl.tar.gz"));
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ByteArrayOutputStream err = new ByteArrayOutputStream();
			try (PrintStream outStream = new PrintStream(out, true, StandardCharsets.UTF_8);
				PrintStream errStream = new PrintStream(err, true, StandardCharsets.UTF_8))
			{
				int status = Main.run(new String[]{"release-reproduction", "build-date", "--release-dir",
					root.toString(), "--target", "x86_64-unknown-linux-musl"}, new ByteArrayInputStream(new byte[0]),
					outStream, errStream);
				requireThat(status, "status").withContext(err.toString(StandardCharsets.UTF_8), "err").isEqualTo(0);
				requireThat(out.toString(StandardCharsets.UTF_8).strip(), "date").isEqualTo("1796117080");
			}
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Stops before compiling when the rebuilt voice files differ from the published ones, and keeps the rebuilt files.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void voiceDifferenceStopsBeforeCompile() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-voice-difference-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			Rebuild rebuild = rebuild(scope, root, Map.of("bin/codex", "codex executable",
					"codex-resources/voice/bin/codex-voice-host", "published host",
					"codex-resources/voice/runtime.json", "{}", "codex-resources/voice/lib/libgstreamer.so", "published library"),
				Map.of("codex-voice-host", "rebuilt host", "runtime/lib/libgstreamer.so", "rebuilt library"), EXECUTABLES);
			requireThat(rebuild.diagnostic(), "diagnostic").isEqualTo("Rebuilt voice files differ from the published " +
				"package: bin/codex-voice-host, lib/libgstreamer.so, runtime.json");
			requireThat(rebuild.stages(), "stages").isEqualTo(List.of("recorded-runtime", "source-identity",
				"voice-build"));
			Path evidence = rebuild.buildResult().resolve("mismatch");
			requireThat(Files.readString(evidence.resolve("codex-voice-host")), "keptHost").isEqualTo("rebuilt host");
			requireThat(Files.readString(evidence.resolve("runtime/lib/libgstreamer.so")), "keptLibrary").
				isEqualTo("rebuilt library");
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Stops after packaging when a rebuilt executable differs from the published one, and keeps the rebuilt package.
	 *
	 * @throws IOException if fixture operations fail
	 */
	@Test
	public void executableDifferenceStopsEarly() throws IOException
	{
		Path root = Files.createTempDirectory("reproduction-executable-difference-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			Rebuild rebuild = rebuild(scope, root, EXECUTABLES, Map.of(), Map.of("bin/codex", "other executable"));
			requireThat(rebuild.diagnostic(), "diagnostic").isEqualTo(
				"Rebuilt executables differ from the published package: bin/codex");
			requireThat(rebuild.stages(), "stages").isEqualTo(List.of("recorded-runtime", "source-identity",
				"voice-build", "build-binaries", "archive-packages"));
			requireThat(Files.isRegularFile(rebuild.buildResult().resolve("mismatch").
				resolve(ReleaseManifestSchema.packageName("x86_64-unknown-linux-musl"))), "keptPackage").isTrue();
		}
		finally
		{
			PathUtils.deleteDirectory(root);
		}
	}

	/**
	 * Observable outcome of one rebuild.
	 *
	 * @param diagnostic message of the failure that ended the rebuild, or an empty string if it completed
	 * @param stages     operations that ran, in order
	 * @param buildResult directory of the attempt that the reproduction result retains in full
	 */
	private record Rebuild(String diagnostic, List<String> stages, Path buildResult)
	{
	}

	/**
	 * Rebuilds a Linux release whose operations write the given files.
	 *
	 * @param scope      tooling services
	 * @param root       directory that the test owns
	 * @param published  entries of the published package
	 * @param voiceFiles files that the voice build writes to its release directory
	 * @param packaged   entries of the package that the packaging operation writes
	 * @return the outcome of the rebuild
	 * @throws IOException if a fixture cannot be written
	 */
	private static Rebuild rebuild(DefaultToolingScope scope, Path root, Map<String, String> published,
		Map<String, String> voiceFiles, Map<String, String> packaged) throws IOException
	{
		String target = "x86_64-unknown-linux-musl";
		ReleaseReproductionState state = ReleaseReproductionState.allocate(scope, root, "a".repeat(64), target);
		Path source = Files.createDirectory(root.resolve("source"));
		inputs(source, state);
		packageArchive(root.resolve("published.tar.gz"), published);
		List<String> stages = new ArrayList<>();
		ReleaseReproductionRecipe recipe = new ReleaseReproductionRecipe(scope, capture(),
			(command, directory, environment, log) ->
			{
				String stage = log.getFileName().toString().replace(".log", "");
				stages.add(stage);
				if (stage.equals("recorded-runtime"))
					input(state.root().resolve("scratch/tooling/build/runtime/bin/codex-tooling"));
				if (stage.equals("voice-build"))
					voiceRelease(state, voiceFiles);
				if (stage.equals("archive-packages"))
					packageArchive(source.resolve("dist").resolve(target).resolve(
						ReleaseManifestSchema.packageName(target)), packaged);
				return 0;
			}, Map.of("CODEX_PACKAGE_PYTHON", PACKAGE_PYTHON), Map.of(), "Linux", root.resolve("published.tar.gz"));
		String diagnostic = "";
		try
		{
			recipe.build(release(target), state, source, null);
		}
		catch (IOException failure)
		{
			diagnostic = failure.getMessage();
		}
		return new Rebuild(diagnostic, stages, state.root().resolve("build_result"));
	}

	/**
	 * Writes the files that a voice build leaves in its release directory.
	 *
	 * @param state owned attempt
	 * @param files content of each file, keyed by its path in the release directory
	 * @throws IOException if a file cannot be written
	 */
	private static void voiceRelease(ReleaseReproductionState state, Map<String, String> files) throws IOException
	{
		Path release = state.root().resolve("scratch/voice-build/release");
		for (Map.Entry<String, String> file : files.entrySet())
		{
			Path path = release.resolve(file.getKey());
			Files.createDirectories(path.getParent());
			Files.writeString(path, file.getValue());
		}
	}

	/**
	 * Writes a gzip-compressed tar package.
	 *
	 * @param archive package to create
	 * @param entries content of each entry, keyed by its name
	 * @throws IOException if the package cannot be written
	 */
	private static void packageArchive(Path archive, Map<String, String> entries) throws IOException
	{
		Files.createDirectories(archive.getParent());
		try (TarArchiveOutputStream tar = new TarArchiveOutputStream(
			new GzipCompressorOutputStream(Files.newOutputStream(archive))))
		{
			for (Map.Entry<String, String> file : entries.entrySet())
			{
				byte[] content = file.getValue().getBytes(StandardCharsets.US_ASCII);
				TarArchiveEntry entry = new TarArchiveEntry(file.getKey());
				entry.setSize(content.length);
				tar.putArchiveEntry(entry);
				tar.write(content);
				tar.closeArchiveEntry();
			}
		}
	}

	/**
	 * Creates a published archive whose executables hold the given text.
	 *
	 * @param root     directory to create the archive in
	 * @param contents content of each executable
	 * @return the gzip-compressed tar archive
	 * @throws IOException if the archive cannot be written
	 */
	private static Path archive(Path root, String... contents) throws IOException
	{
		Path archive = root.resolve("published.tar.gz");
		try (TarArchiveOutputStream tar = new TarArchiveOutputStream(
			new GzipCompressorOutputStream(Files.newOutputStream(archive))))
		{
			for (int i = 0; i < contents.length; ++i)
			{
				byte[] content = contents[i].getBytes(StandardCharsets.US_ASCII);
				TarArchiveEntry entry = new TarArchiveEntry("bin/executable" + i);
				entry.setSize(content.length);
				tar.putArchiveEntry(entry);
				tar.write(content);
				tar.closeArchiveEntry();
			}
		}
		return archive;
	}

	/**
	 * Creates the recorded scripts and fork checkout that every recipe phase requires.
	 *
	 * @param source current source directory
	 * @param state  owned attempt
	 * @throws IOException if the required operation cannot complete
	 */
	private static void inputs(Path source, ReleaseReproductionState state) throws IOException
	{
		input(source.resolve(".github/scripts/codex-package-operations.sh"));
		input(source.resolve(".github/scripts/codex-voice-runtime.sh"));
		input(state.root().resolve("fork_checkout/tooling/cli/pom.xml"));
		input(state.root().resolve("fork_checkout/.github/scripts/verify-voice-installer.mjs"));
	}

	/**
	 * Answers the recipe's bounded selection and profile queries.
	 *
	 * @return in-memory capture boundary
	 */
	private static SystemCommands.Capture capture()
	{
		return (command, directory, temporary, environment) ->
		{
			String response = "[\"zstd\"]\n";
			if (command.contains("select-binaries"))
				response = "codex codex-app-server\n";
			else if (command.contains("profile-env"))
				response = "CARGO_PROFILE_RELEASE_SPLIT_DEBUGINFO=packed\n";
			return new SystemCommands.Result(0, response, "");
		};
	}

	/**
	 * Creates an inert source/output fixture consumed only by in-memory collaborators.
	 *
	 * @param path current filesystem path
	 * @throws IOException if the required operation cannot complete
	 */
	private static void input(Path path) throws IOException
	{
		Files.createDirectories(path.getParent());
		Files.writeString(path, "fixture input, never executed");
	}

	/**
	 * Provides immutable authenticated recipe values without executable observations.
	 *
	 * @return authenticated fixture identity
	 */
	private static ReleaseReproductionSource.Release release()
	{
		return release("x86_64-unknown-linux-musl");
	}

	/**
	 * Provides immutable authenticated recipe values for a target without executable observations.
	 *
	 * @param target release target
	 * @return authenticated fixture identity
	 */
	private static ReleaseReproductionSource.Release release(String target)
	{
		return new ReleaseReproductionSource.Release("a".repeat(64), target, "b".repeat(40),
			"c".repeat(40), "rust-v1.2.3", "d".repeat(40), "1.2.3+999999999999999999999999999999",
			new BigInteger("999999999999999999999999999999"), "e".repeat(64), List.of("patches/1.patch"));
	}
}
