package com.holdmyspot.codexunleashed.tooling.test;

import java.util.ArrayList;
import tools.jackson.databind.JsonNode;
import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.ReleaseManifestSchema;
import com.holdmyspot.codexunleashed.tooling.SystemCommands;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.io.file.PathUtils;
import org.testng.SkipException;
import org.testng.annotations.Test;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/** Runs the actual shell wrapper against the actual packaged Java launcher. */
public final class ReleaseReproductionWiringTest
{
	/** Creates packaged-entry checks. */
	public ReleaseReproductionWiringTest()
	{
	}

	/**
	 * Preserves literal space-containing arguments and the packaged command's rejected-input status.
	 *
	 * @throws IOException if invocation or fixture cleanup fails
	 */
	@Test
	public void realWrapperAndPackagedLauncher() throws IOException
	{
		Path context = Path.of(System.getProperty("quiet.build.test.context"));
		Path launcher = context.getParent().resolve("build/runtime/bin/codex-tooling");
		if (!Files.isRegularFile(launcher))
			throw new SkipException("Packaged reproduction wiring requires the runtime package phase first");
		Path fixture = Files.createTempDirectory("reproduction-wiring-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			JsonNode settings = ReleaseManifestSchema.read(scope, context);
			Path project = Path.of(settings.path("working_directory").asString());
			Map<String, String> environment = new HashMap<>();
			for (Map.Entry<String, JsonNode> property : settings.path("environment").properties())
				environment.put(property.getKey(), property.getValue().asString());
			environment.put("CODEX_TOOLING", launcher.toString());
			environment.put("TMPDIR", fixture.toString());
			environment.put("TMP", fixture.toString());
			environment.put("TEMP", fixture.toString());
			Path manifest = fixture.resolve("release manifest with spaces.json");
			Path output = fixture.resolve("output with spaces");
			List<String> arguments = List.of(manifest.toString(), "--target", "unsupported-target", "--output-dir",
				output.toString());
			List<String> wrapped = new ArrayList<>(List.of("bash",
				project.resolve("scripts/reproduce-release.sh").toString()));
			wrapped.addAll(arguments);
			List<String> direct = new ArrayList<>(List.of("bash", launcher.toString(), "release-reproduction"));
			direct.addAll(arguments);
			direct.addAll(List.of("--project-root", project.toString()));
			SystemCommands.Result expected = SystemCommands.capture(direct, project, fixture, environment);
			SystemCommands.Result actual = SystemCommands.capture(wrapped, fixture, fixture, environment);
			requireThat(actual.status(), "wrapperExit").isEqualTo(2);
			requireThat(actual.status(), "directExit").isEqualTo(expected.status());
			requireThat(actual.stderr(), "literalDiagnostic").isEqualTo(expected.stderr());
			requireThat(actual.stderr(), "commandDispatch").contains("Unsupported reproduction target: unsupported-target");
			requireThat(Files.exists(output), "invalidInputDoesNotBindOutput").isFalse();
		}
		finally
		{
			PathUtils.deleteDirectory(fixture);
		}
	}

	/**
	 * Keeps Zig's cache from making the rebuilt source checkout look modified: no earlier run's cache is restored, and
	 * the directory that Zig writes during the build is ignored by the checkout.
	 *
	 * @throws IOException if the workflow cannot be read or the fixture checkout cannot be used
	 */
	@Test
	public void buildCachesDoNotDirtyTheRebuiltSource() throws IOException
	{
		Path fixture = Files.createTempDirectory("reproduction-zig-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			JsonNode settings = ReleaseManifestSchema.read(scope,
				Path.of(System.getProperty("quiet.build.test.context")));
			Path project = Path.of(settings.path("working_directory").asString());
			JsonNode steps = scope.getYamlMapper().
				readTree(Files.readString(project.resolve(".github/workflows/reproduce-release.yml"))).
				path("jobs").path("reproduce").path("steps");
			int setup = -1;
			int exclude = -1;
			int rebuild = -1;
			for (int i = 0; i < steps.size(); ++i)
			{
				JsonNode step = steps.get(i);
				String script = step.path("run").asString("");
				if (step.path("uses").asString("").startsWith("mlugg/setup-zig@"))
				{
					setup = i;
					requireThat(step.path("with").path("use-cache").asBoolean(true), "useCache").isFalse();
				}
				if (script.contains(".zig-cache") && script.contains("info/exclude"))
					exclude = i;
				if (script.contains("release-reproduction run-prepared"))
					rebuild = i;
			}
			requireThat(setup, "setupStep").isGreaterThanOrEqualTo(0);
			requireThat(exclude, "excludeStep").isGreaterThanOrEqualTo(0);
			requireThat(rebuild, "rebuildStep").isGreaterThan(exclude);
			// The exclusion runs only on Linux, and on Windows "bash" started from Java need not be Git's Bash.
			if (System.getProperty("os.name").startsWith("Windows"))
				throw new SkipException("The Linux-only exclusion step is run on Linux and macOS");

			Map<String, String> environment = new HashMap<>();
			for (Map.Entry<String, JsonNode> property : settings.path("environment").properties())
				environment.put(property.getKey(), property.getValue().asString());
			// Command capture writes its own temporary directory, so the checkout is a directory of its own.
			Path checkout = Files.createDirectory(fixture.resolve("checkout"));
			requireThat(SystemCommands.capture(List.of("git", "init", "--quiet"), checkout, fixture, environment).status(),
				"initExit").isEqualTo(0);
			requireThat(SystemCommands.capture(List.of("bash", "-c", steps.get(exclude).path("run").asString()), checkout,
				fixture, environment).status(), "excludeExit").isEqualTo(0);
			Files.createDirectories(checkout.resolve(".zig-cache"));
			Files.writeString(checkout.resolve(".zig-cache/entry"), "cached");
			// The rebuild compiles with the release's own Cargo home, which is inside the checkout on Linux.
			Files.createDirectories(checkout.resolve(".cargo-home"));
			Files.writeString(checkout.resolve(".cargo-home/entry"), "downloaded");
			SystemCommands.Result status = SystemCommands.capture(
				List.of("git", "status", "--porcelain", "--untracked-files=normal"), checkout, fixture, environment);
			requireThat(status.status(), "statusExit").isEqualTo(0);
			requireThat(status.stdout(), "uncommittedPaths").isEmpty();
		}
		finally
		{
			PathUtils.deleteDirectory(fixture);
		}
	}

	/**
	 * Gives the libraries that a rebuild compiles before its executables the published build date: the executables link
	 * the OpenSSL that the prerequisites step builds.
	 *
	 * @throws IOException if the workflow cannot be read or the fixture checkout cannot be used
	 */
	@Test
	public void prerequisiteLibrariesGetThePublishedBuildDate() throws IOException
	{
		// The step runs only on Linux, and on Windows "bash" started from Java need not be Git's Bash.
		if (System.getProperty("os.name").startsWith("Windows"))
			throw new SkipException("The Linux-only prerequisites step is run on Linux and macOS");
		Path fixture = Files.createTempDirectory("reproduction-prerequisites-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			JsonNode settings = ReleaseManifestSchema.read(scope,
				Path.of(System.getProperty("quiet.build.test.context")));
			Path project = Path.of(settings.path("working_directory").asString());
			String script = null;
			for (JsonNode step : scope.getYamlMapper().
				readTree(Files.readString(project.resolve(".github/workflows/reproduce-release.yml"))).
				path("jobs").path("reproduce").path("steps"))
			{
				if (step.path("run").asString("").contains("install-musl-build-tools.sh"))
					script = step.path("run").asString();
			}
			requireThat(script, "script").isNotNull();

			Path checkout = Files.createDirectory(fixture.resolve("checkout"));
			Files.createDirectories(checkout.resolve(".github/scripts"));
			Files.writeString(checkout.resolve(".github/scripts/install-musl-build-tools.sh"),
				"printf '%s' \"$SOURCE_DATE_EPOCH\" > built-with-date\n");
			Path tooling = Files.writeString(fixture.resolve("codex-tooling"),
				"if [[ \"$1 $2\" == 'release-reproduction build-date' ]]; then echo 1796117080; fi\n");

			Map<String, String> environment = new HashMap<>();
			for (Map.Entry<String, JsonNode> property : settings.path("environment").properties())
				environment.put(property.getKey(), property.getValue().asString());
			environment.put("CODEX_TOOLING", tooling.toString());
			environment.put("GITHUB_ENV", fixture.resolve("github-env").toString());
			environment.put("REPRODUCTION_RELEASE", fixture.resolve("release").toString());
			environment.put("TARGET", "x86_64-unknown-linux-musl");
			// The package installation is not under test, so sudo does nothing
			SystemCommands.Result result = SystemCommands.capture(List.of("bash", "-c", "sudo() { :; }\n" + script),
				checkout, fixture, environment);
			requireThat(result.status(), "status").withContext(result.stderr(), "stderr").isEqualTo(0);
			requireThat(Files.readString(checkout.resolve("built-with-date")), "date").isEqualTo("1796117080");
		}
		finally
		{
			PathUtils.deleteDirectory(fixture);
		}
	}

	/**
	 * Rebuilds with the Zig that compiled the published executables: the packaging action installs it, and it differs
	 * from the one that the release workflow installs to prepare the build.
	 *
	 * @throws IOException if the workflow cannot be read or the fixture checkout cannot be used
	 */
	@Test
	public void zigVersionComesFromTheActionThatCompiles() throws IOException
	{
		if (System.getProperty("os.name").startsWith("Windows"))
			throw new SkipException("Java need not start Git's Bash on Windows, so the step is run on Linux and macOS");
		Path fixture = Files.createTempDirectory("reproduction-tools-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			JsonNode settings = ReleaseManifestSchema.read(scope,
				Path.of(System.getProperty("quiet.build.test.context")));
			Path project = Path.of(settings.path("working_directory").asString());
			String script = null;
			for (JsonNode step : scope.getYamlMapper().
				readTree(Files.readString(project.resolve(".github/workflows/reproduce-release.yml"))).
				path("jobs").path("reproduce").path("steps"))
			{
				if (step.path("id").asString("").equals("tools"))
					script = step.path("run").asString();
			}
			requireThat(script, "script").isNotNull();

			write(fixture.resolve("fork/.github/workflows/upstream-auto-release.yml"), """
				          python-version: '3.15'
				        uses: mlugg/setup-zig@abc
				        with:
				          version: 0.17.1
				""");
			Path checkout = fixture.resolve("checkout");
			write(checkout.resolve(".github/actions/build-codex-packages/action.yml"), """
				        python-version: "3.12"
				""");
			write(checkout.resolve(".github/actions/build-cargo-package-binaries/action.yml"), """
				      uses: mlugg/setup-zig@abc # v2.2.1
				      with:
				        version: 0.14.0
				""");
			Path output = fixture.resolve("github-output");

			Map<String, String> environment = new HashMap<>();
			for (Map.Entry<String, JsonNode> property : settings.path("environment").properties())
				environment.put(property.getKey(), property.getValue().asString());
			environment.put("REPRODUCTION_FORK", fixture.resolve("fork").toString());
			environment.put("GITHUB_WORKSPACE", checkout.toString());
			environment.put("GITHUB_OUTPUT", output.toString());
			SystemCommands.Result result = SystemCommands.capture(List.of("bash", "-c", script), checkout, fixture,
				environment);
			requireThat(result.status(), "status").withContext(result.stderr(), "stderr").isEqualTo(0);
			requireThat(Files.readString(output), "output").isEqualTo("python=3.15\nzig=0.14.0\npackage_python=3.12\n");
		}
		finally
		{
			PathUtils.deleteDirectory(fixture);
		}
	}

	/**
	 * Keeps a Windows ARM64 rebuild within its memory limit: it links every executable in one build, under a limit that
	 * the release's build does not have, so it runs one job fewer than the runner is sized for. Other targets keep the
	 * sized job count.
	 *
	 * @throws IOException if the workflow cannot be read or the fixture cannot be used
	 */
	@Test
	public void windowsArmRebuildRunsOneJobFewer() throws IOException
	{
		if (System.getProperty("os.name").startsWith("Windows"))
			throw new SkipException("Java need not start Git's Bash on Windows, so the step is run on Linux and macOS");
		Path fixture = Files.createTempDirectory("reproduction-jobs-");
		try (DefaultToolingScope scope = new DefaultToolingScope())
		{
			JsonNode settings = ReleaseManifestSchema.read(scope,
				Path.of(System.getProperty("quiet.build.test.context")));
			Path project = Path.of(settings.path("working_directory").asString());
			String script = null;
			for (JsonNode step : scope.getYamlMapper().
				readTree(Files.readString(project.resolve(".github/workflows/reproduce-release.yml"))).
				path("jobs").path("reproduce").path("steps"))
			{
				if (step.path("run").asString("").contains("fit-build-resources.sh"))
					script = step.path("run").asString();
			}
			requireThat(script, "script").isNotNull();

			write(fixture.resolve("oom-guard/fit-build-resources.sh"),
				"echo CARGO_BUILD_JOBS=4 >> \"$GITHUB_ENV\"\n");
			Map<String, String> environment = new HashMap<>();
			for (Map.Entry<String, JsonNode> property : settings.path("environment").properties())
				environment.put(property.getKey(), property.getValue().asString());
			environment.put("RUNNER_TEMP", fixture.toString());
			environment.put("GITHUB_WORKSPACE", fixture.toString());
			for (Map.Entry<String, String> expected : Map.of(
				"aarch64-pc-windows-msvc", "CARGO_BUILD_JOBS=4\nCARGO_BUILD_JOBS=3\n",
				"x86_64-pc-windows-msvc", "CARGO_BUILD_JOBS=4\n").entrySet())
			{
				Path output = fixture.resolve(expected.getKey());
				environment.put("TARGET", expected.getKey());
				environment.put("GITHUB_ENV", output.toString());
				SystemCommands.Result result = SystemCommands.capture(List.of("bash", "-euo", "pipefail", "-c", script),
					fixture, fixture, environment);
				requireThat(result.status(), "status").withContext(result.stderr(), "stderr").isEqualTo(0);
				requireThat(Files.readString(output), "githubEnv").isEqualTo(expected.getValue());
			}
		}
		finally
		{
			PathUtils.deleteDirectory(fixture);
		}
	}

	private static void write(Path file, String content) throws IOException
	{
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}
}
