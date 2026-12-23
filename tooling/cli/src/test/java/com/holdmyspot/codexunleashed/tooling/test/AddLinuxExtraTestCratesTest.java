package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.AddLinuxExtraTestCrates;
import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.Main;
import com.holdmyspot.codexunleashed.tooling.ToolingScope;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.testng.annotations.Test;
import tools.jackson.databind.JsonNode;
import static com.holdmyspot.codexunleashed.tooling.test.TestRequirements.requireException;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Verifies how the Linux extra-test crates are added to a Cargo workspace.
 */
public final class AddLinuxExtraTestCratesTest
{
	/**
	 * A workspace manifest with a multi-line member list.
	 */
	private static final String MANIFEST = """
		[workspace]
		members = [
		    "core",
		    "exec-server",
		]
		resolver = "2"
		""";

	/**
	 * Creates the tests.
	 */
	public AddLinuxExtraTestCratesTest()
	{
	}

	/**
	 * Returns the repository's committed crate templates, found from a directory inside the repository.
	 *
	 * @return the template directory
	 */
	private static Path committedTemplates()
	{
		Path current = Path.of("").toAbsolutePath();
		while (!Files.isDirectory(current.resolve(".github/linux-extra-test-crates")))
		{
			current = current.getParent();
			requireThat(current, "repository").isNotNull();
		}
		return current.resolve(".github/linux-extra-test-crates");
	}

	/**
	 * Writes a template directory with one crate, whose README and nested README must not be copied.
	 *
	 * @param directory the fixture
	 * @return the template directory
	 * @throws IOException if the fixture cannot be written
	 */
	private static Path templates(TestDirectory directory) throws IOException
	{
		directory.write("templates/README.md", "not copied\n");
		directory.write("templates/notes.txt", "copied\n");
		directory.write("templates/b-crate/Cargo.toml", "[package]\nname = \"b-crate\"\n");
		directory.write("templates/a-crate/Cargo.toml", "[package]\nname = \"a-crate\"\n");
		directory.write("templates/a-crate/README-local", "not copied\n");
		return directory.getPath().resolve("templates");
	}

	/**
	 * Writes a workspace with a manifest.
	 *
	 * @param directory the fixture
	 * @param manifest  the manifest
	 * @return the workspace directory
	 * @throws IOException if the fixture cannot be written
	 */
	private static Path workspace(TestDirectory directory, String manifest) throws IOException
	{
		directory.write("codex-rs/Cargo.toml", manifest);
		return directory.getPath().resolve("codex-rs");
	}

	/**
	 * The copied crates are listed as members, ahead of the existing ones, and every other byte is preserved.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void membersAreCopiedAndListed() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("extra-crates-"))
		{
			Path templates = templates(directory);
			Path codexRs = workspace(directory, MANIFEST);

			List<String> members = AddLinuxExtraTestCrates.addCrates(templates, codexRs);

			requireThat(members, "members").isEqualTo(List.of("ci-extra-tests/a-crate", "ci-extra-tests/b-crate"));
			requireThat(Files.readString(codexRs.resolve("Cargo.toml")), "manifest").isEqualTo("""
				[workspace]
				members = [
				    "ci-extra-tests/a-crate",
				    "ci-extra-tests/b-crate",
				    "core",
				    "exec-server",
				]
				resolver = "2"
				""");
			Path destination = codexRs.resolve("ci-extra-tests");
			for (String member : members)
				requireThat(codexRs.resolve(member).resolve("Cargo.toml"), "crate").isRegularFile();
			requireThat(destination.resolve("notes.txt"), "notes").isRegularFile();
			requireThat(Files.exists(destination.resolve("README.md")), "readmeExists").isFalse();
			requireThat(Files.exists(destination.resolve("a-crate/README-local")), "nestedReadmeExists").isFalse();
		}
	}

	/**
	 * The committed templates produce a manifest that parses and lists them.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void committedTemplatesAreAddedAsMembers() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("extra-crates-");
			ToolingScope scope = new DefaultToolingScope())
		{
			Path codexRs = workspace(directory, MANIFEST);

			List<String> members = AddLinuxExtraTestCrates.addCrates(committedTemplates(), codexRs);

			JsonNode parsed = scope.getTomlMapper().readTree(Files.readString(codexRs.resolve("Cargo.toml")));
			List<String> listed = new ArrayList<>();
			for (JsonNode member : parsed.path("workspace").path("members"))
				listed.add(member.stringValue());
			List<String> expected = new ArrayList<>(members);
			expected.add("core");
			expected.add("exec-server");
			requireThat(listed, "listed").isEqualTo(expected);
			requireThat(members, "members").isNotEmpty();
			for (String member : members)
				requireThat(codexRs.resolve(member).resolve("Cargo.toml"), "crate").isRegularFile();
		}
	}

	/**
	 * Each committed template is named after its directory.
	 *
	 * @throws IOException if a template cannot be read
	 */
	@Test
	public void committedTemplatesNameTheirDirectories() throws IOException
	{
		try (ToolingScope scope = new DefaultToolingScope();
			DirectoryStream<Path> crates = Files.newDirectoryStream(committedTemplates()))
		{
			for (Path crate : crates)
			{
				Path manifest = crate.resolve("Cargo.toml");
				if (Files.isRegularFile(manifest))
				{
					JsonNode name = scope.getTomlMapper().readTree(Files.readString(manifest)).path("package").path("name");
					requireThat(name.stringValue(), "name").isEqualTo(crate.getFileName().toString());
				}
			}
		}
	}

	/**
	 * A manifest without a multi-line member list is rejected and nothing is copied.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void manifestWithoutMembersChangesNothing() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("extra-crates-"))
		{
			String manifest = "[workspace]\nresolver = \"2\"\n";
			Path templates = templates(directory);
			Path codexRs = workspace(directory, manifest);

			requireException(IllegalArgumentException.class,
				() -> AddLinuxExtraTestCrates.addCrates(templates, codexRs));

			requireThat(Files.exists(codexRs.resolve("ci-extra-tests")), "destinationExists").isFalse();
			requireThat(Files.readString(codexRs.resolve("Cargo.toml")), "manifest").isEqualTo(manifest);
		}
	}

	/**
	 * A second run is rejected.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void secondRunIsRejected() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("extra-crates-"))
		{
			Path templates = templates(directory);
			Path codexRs = workspace(directory, MANIFEST);
			AddLinuxExtraTestCrates.addCrates(templates, codexRs);
			String added = Files.readString(codexRs.resolve("Cargo.toml"));

			requireException(IllegalArgumentException.class,
				() -> AddLinuxExtraTestCrates.addCrates(templates, codexRs));

			requireThat(Files.readString(codexRs.resolve("Cargo.toml")), "manifest").isEqualTo(added);
		}
	}

	/**
	 * The command prints the member paths, and exits 1 with the reason when it rejects its input.
	 *
	 * @throws IOException if the fixture cannot be written or read
	 */
	@Test
	public void commandReportsMembersAndRejections() throws IOException
	{
		try (TestDirectory directory = new TestDirectory("extra-crates-"))
		{
			Path templates = templates(directory);
			Path codexRs = workspace(directory, MANIFEST);
			String[] arguments = {"add-linux-extra-test-crates", templates.toString(), codexRs.toString()};
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ByteArrayOutputStream err = new ByteArrayOutputStream();
			try (PrintStream outStream = new PrintStream(out, true, StandardCharsets.UTF_8);
				PrintStream errStream = new PrintStream(err, true, StandardCharsets.UTF_8))
			{
				int first = Main.run(arguments, new ByteArrayInputStream(new byte[0]), outStream, errStream);
				int second = Main.run(arguments, new ByteArrayInputStream(new byte[0]), outStream, errStream);

				requireThat(first, "first").isEqualTo(0);
				requireThat(second, "second").isEqualTo(1);
			}
			requireThat(out.toString(StandardCharsets.UTF_8).lines().toList(), "out").
				isEqualTo(List.of("ci-extra-tests/a-crate", "ci-extra-tests/b-crate"));
			requireThat(err.toString(StandardCharsets.UTF_8), "err").
				isEqualTo(codexRs.resolve("Cargo.toml") + " already lists ci-extra-tests/a-crate" +
					System.lineSeparator());
		}
	}

	/**
	 * A wrong number of arguments is a usage error.
	 */
	@Test
	public void wrongArgumentCountIsAUsageError()
	{
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		try (PrintStream errStream = new PrintStream(err, true, StandardCharsets.UTF_8))
		{
			int status = Main.run(new String[]{"add-linux-extra-test-crates", "templates"},
				new ByteArrayInputStream(new byte[0]), errStream, errStream);

			requireThat(status, "status").isEqualTo(2);
		}
		requireThat(err.toString(StandardCharsets.UTF_8), "err").contains(
			"Usage: codex-tooling add-linux-extra-test-crates TEMPLATE_DIRECTORY CODEX_RS_DIRECTORY");
	}
}
