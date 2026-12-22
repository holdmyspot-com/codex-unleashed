package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.Main;
import com.holdmyspot.codexunleashed.tooling.ToolingScope;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.testng.annotations.Test;
import tools.jackson.databind.JsonNode;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/**
 * Exercises the GHCR cache retention plan through the supported command dispatcher.
 */
public final class GhcrRetentionPlanTest
{
	/**
	 * A 64-digit hexadecimal cache-identity hash.
	 */
	private static final String HASH = "0123456789abcdef".repeat(4);

	/**
	 * Creates retention-plan tests.
	 */
	public GhcrRetentionPlanTest()
	{
	}

	/**
	 * Keeps every release-tagged cache of the three newest upstream versions that this project published a release of,
	 * of any version newer than those, which is being built and not yet published, and of the protected references. A
	 * published release tag is an upstream tag, optionally followed by {@code +} and a build number.
	 */
	@Test
	public void keepsEveryCacheOfRetainedReleases()
	{
		String inventory = """
			{
			  "releases": [
			    {"tag_name":"rust-v0.9.0+1","draft":false,"prerelease":false},
			    {"tag_name":"rust-v0.10.0+2","draft":false,"prerelease":false},
			    {"tag_name":"rust-v0.10.0+1","draft":false,"prerelease":false},
			    {"tag_name":"rust-v0.8.0","draft":false,"prerelease":false},
			    {"tag_name":"rust-v0.7.0+4","draft":false,"prerelease":false},
			    {"tag_name":"rust-v0.12.0+1","draft":true,"prerelease":false},
			    {"tag_name":"rust-v0.11.0+1","draft":false,"prerelease":true}
			  ],
			  "protected_upstream_refs": ["main", "main"],
			  "package_versions": [
			    %s
			  ]
			}
			""".formatted(String.join(",\n",
			version(1, "2026-01-01T00:00:00Z", "cargo-release-a-rust-v0.7.0", cache("1", "")),
			version(2, "2026-01-01T00:00:00Z", "cargo-release-b-rust-v0.8.0", cache("2", "")),
			version(3, "2026-01-01T00:00:00Z", "cargo-release-c-rust-v0.9.0", cache("3", "")),
			version(4, "2026-01-01T00:00:00Z", "cargo-release-d-rust-v0.10.0", cache("4", "")),
			// An older cache of the same build as version 6.
			version(5, "2026-01-01T00:00:00Z", "cargo-release-e-main", cache("5", "")),
			version(6, "2026-01-02T00:00:00Z", "cargo-release-f-main", cache("5", "")),
			// A partial cache older than a complete one.
			version(7, "2026-01-01T00:00:00Z", "cargo-release-g-main", cache("5", "-partial")),
			version(8, "2026-01-02T00:00:00Z"),
			version(9, "2026-01-02T00:00:00Z", "unrelated"),
			version(10, "2026-01-02T00:00:00Z", "cargo-release-h-main-feature", cache("6", "")),
			version(11, "2026-01-02T00:00:00Z", cache("7", "")),
			// Versions newer than every published one: one whose release is still a draft, and one with no release.
			version(12, "2026-01-02T00:00:00Z", "cargo-release-i-rust-v0.11.0", cache("8", "")),
			version(13, "2026-01-02T00:00:00Z", "cargo-release-j-rust-v0.12.0", cache("9", "")),
			// An unpublished version that is older than the newest published one.
			version(14, "2026-01-02T00:00:00Z", "cargo-release-k-rust-v0.9.5", cache("a", "")),
			version(15, "2026-01-02T00:00:00Z", "cargo-release-l-rust-v0.6.0", cache("b", ""))));
		JsonNode result = plan(inventory, "plan-ghcr-retention");
		requireThat(result.path("retained_releases").toString(), "retained_releases").
			isEqualTo("[\"rust-v0.10.0\",\"rust-v0.9.0\",\"rust-v0.8.0\",\"main\",\"rust-v0.12.0\",\"rust-v0.11.0\"]");
		requireThat(result.path("retained_version_ids").toString(), "retained_version_ids").
			isEqualTo("[2,3,4,5,6,7,12,13]");
		requireThat(result.path("obsolete_version_ids").toString(), "obsolete_version_ids").isEqualTo("[1,8,10,11,14,15]");
		requireThat(result.path("unmanaged_version_ids").toString(), "unmanaged_version_ids").isEqualTo("[9]");
	}

	/**
	 * Returns a compiled-cache tag.
	 *
	 * @param key a character that distinguishes the cache key
	 * @param suffix empty for a complete cache or {@code -partial}
	 * @return the tag
	 */
	private static String cache(String key, String suffix)
	{
		return "cargo-ws-v1-x86_64-pc-windows-msvc-" + key.repeat(64) + "-incremental" + suffix;
	}

	/**
	 * Prunes managed versions while preserving legacy exact and untagged versions.
	 */
	@Test
	public void preservesLegacyVersionsWithoutReleaseAliases()
	{
		String inventory = """
			{"releases":[
			  {"tag_name":"rust-v0.10.0","draft":false,"prerelease":false},
			  {"tag_name":"rust-v0.9.0","draft":false,"prerelease":false},
			  {"tag_name":"rust-v0.8.0","draft":false,"prerelease":false},
			  {"tag_name":"rust-v0.7.0","draft":false,"prerelease":false}],
			  "protected_upstream_refs":[],"package_versions":[%s]}
			""".formatted(String.join(",",
			version(1, "2026-01-01T00:00:00Z", cache("1", ""),
				"cargo-release-" + HASH + "-rust-v0.10.0"),
			version(2, "2026-01-02T00:00:00Z", cache("2", ""),
				"cargo-release-" + HASH + "-rust-v0.7.0"),
			version(3, "2026-01-03T00:00:00Z", cache("3", "")),
			version(4, "2026-01-04T00:00:00Z")));
		JsonNode result = plan(inventory, "plan-ghcr-retention", "--require-release-alias");
		requireThat(result.path("retained_version_ids").toString(), "retained_version_ids").isEqualTo("[1]");
		requireThat(result.path("obsolete_version_ids").toString(), "obsolete_version_ids").isEqualTo("[2]");
		requireThat(result.path("unmanaged_version_ids").toString(), "unmanaged_version_ids").isEqualTo("[3,4]");
	}

	/**
	 * Refuses malformed or incomplete inventory without emitting a partial deletion candidate list.
	 */
	@Test
	public void refusesInvalidInventoriesWithoutOutput()
	{
		assertRefused("{\"releases\":[]}", "No published stable release");
		assertRefused("{\"releases\":null}", "must be an array: releases");
		assertRefused("{}", "must be an array: releases");
		assertRefused("{\"releases\":", "exactly one JSON object");
		String prefix = """
			{"releases":[{"tag_name":"rust-v0.10.0","draft":false,"prerelease":false}],
			 "protected_upstream_refs":[],"package_versions":
			""";
		assertRefused(prefix + "[{\"id\":1,\"created_at\":\"2026-01-01T00:00:00Z\",\"metadata\":{\"container\":{}}}]}",
			"must be an array: tags");
		assertRefused(prefix + "[" + version(1, "2026-01-01T00:00:00Z") + "," + version(1, "2026-01-01T00:00:00Z") +
			"]}", "Duplicate package version id: 1");
		assertRefused(prefix + "[{\"id\":1.0,\"created_at\":\"2026-01-01T00:00:00Z\",\"metadata\":{\"container\":" +
			"{\"tags\":[]}}}]}", "id must be a positive integer");
		String protectedReferencePrefix = """
			{"releases":[{"tag_name":"rust-v0.10.0","draft":false,"prerelease":false}],
			 "package_versions":[],"protected_upstream_refs":
			""";
		assertRefused(protectedReferencePrefix + "[\"main-feature\"]}",
			"Protected reference must be a stable upstream tag or main: main-feature");
		assertRefused(protectedReferencePrefix + "[\" main\"]}",
			"Protected reference must be a stable upstream tag or main:  main");
	}

	/**
	 * Returns one package version record.
	 *
	 * @param id the version ID
	 * @param created the creation instant
	 * @param tags the version's tags
	 * @return the JSON record
	 */
	private static String version(int id, String created, String... tags)
	{
		StringBuilder list = new StringBuilder();
		for (String tag : tags)
		{
			if (!list.isEmpty())
				list.append(',');
			list.append('"').append(tag).append('"');
		}
		return "{\"id\":" + id + ",\"created_at\":\"" + created + "\",\"metadata\":{\"container\":{\"tags\":[" + list +
			"]}}}";
	}

	/**
	 * Runs the command on a valid inventory.
	 *
	 * @param inventory caller-supplied JSON
	 * @param arguments the command followed by its arguments
	 * @return the parsed plan
	 */
	private static JsonNode plan(String inventory, String... arguments)
	{
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
		try (PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
			PrintStream err = new PrintStream(diagnostics, true, StandardCharsets.UTF_8))
		{
			int status = Main.run(arguments,
				new ByteArrayInputStream(inventory.getBytes(StandardCharsets.UTF_8)), out, err);
			requireThat(status, "status").
				withContext(diagnostics.toString(StandardCharsets.UTF_8), "diagnostic").
				isEqualTo(0);
		}
		try (ToolingScope scope = new DefaultToolingScope())
		{
			return scope.getJsonMapper().readTree(output.toString(StandardCharsets.UTF_8));
		}
	}

	/**
	 * Runs an invalid inventory through the command and requires a diagnostic with no plan.
	 *
	 * @param inventory caller-supplied JSON
	 * @param expectedDiagnostic diagnostic fragment identifying the rejected constraint
	 */
	private static void assertRefused(String inventory, String expectedDiagnostic)
	{
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
		try (PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
			PrintStream err = new PrintStream(diagnostics, true, StandardCharsets.UTF_8))
		{
			int status = Main.run(new String[]{"plan-ghcr-retention"},
				new ByteArrayInputStream(inventory.getBytes(StandardCharsets.UTF_8)), out, err);
			requireThat(status, "status").isEqualTo(1);
		}
		requireThat(output.size(), "output.size()").isEqualTo(0);
		requireThat(diagnostics.toString(StandardCharsets.UTF_8).contains(expectedDiagnostic), "diagnostics").
			withContext(diagnostics.toString(StandardCharsets.UTF_8), "diagnostic").
			isTrue();
	}
}
