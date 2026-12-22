package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plans which GHCR compiled-cache package versions to keep or delete, without registry access.
 */
public final class GhcrRetentionPlan
{
	/**
	 * The retention planning command.
	 */
	public static final String NAME = "plan-ghcr-retention";
	/**
	 * The number of newest published upstream versions whose caches are kept.
	 */
	private static final int RETAINED_RELEASES = 3;
	/**
	 * The build number that a published release tag appends to its upstream tag.
	 */
	private static final Pattern BUILD_NUMBER = Pattern.compile("\\+[0-9]+$");

	/**
	 * Prevents construction.
	 */
	private GhcrRetentionPlan()
	{
	}

	/**
	 * Classifies a complete inventory from caller-owned input and writes one JSON plan.
	 * <p>
	 * The object must contain this project's release records with tag_name/draft/prerelease fields,
	 * protected_upstream_refs strings, and package_versions with unique positive integer IDs and
	 * metadata.container.tags string arrays. A release tag is an upstream tag, optionally followed by {@code +} and a
	 * build number. The retained references are up to three distinct stable upstream tags, those with the highest
	 * numeric major, minor, and patch components among the published, non-draft, non-prerelease releases; then any
	 * additional explicit stable or {@code main} references; then every stable tag that a package version names and that
	 * is newer than the newest published one, because that version is still being built.
	 * <p>
	 * A version is retained when any tag starts with {@code cargo-release-} and ends with a retained reference preceded
	 * by a hyphen. Untagged versions and all other Cargo versions are obsolete; tagged versions without a
	 * {@code cargo-} tag are unmanaged. With {@code --require-release-alias}, versions without a
	 * {@code cargo-release-} tag are unmanaged, including untagged versions. IDs keep inventory order. The plan does not
	 * account for writers that change the registry after collection.
	 *
	 * @param scope open caller-owned shared values; remains open
	 * @param arguments optional {@code --require-release-alias} flag
	 * @param in complete inventory JSON; remains open
	 * @param out complete plan, written only after inventory validation
	 * @param err invalid-argument diagnostics
	 * @return zero on success or two for unexpected command arguments
	 * @throws NullPointerException if an argument is null
	 * @throws IOException if input cannot be read or does not satisfy the inventory contract
	 */
	public static int run(ToolingScope scope, String[] arguments, InputStream in, PrintStream out, PrintStream err)
		throws IOException
	{
		Objects.requireNonNull(scope, "scope may not be null");
		Objects.requireNonNull(arguments, "arguments");
		Objects.requireNonNull(in, "in");
		Objects.requireNonNull(out, "out");
		Objects.requireNonNull(err, "err");
		boolean requireReleaseAlias = arguments.length == 1 && arguments[0].equals("--require-release-alias");
		if (arguments.length != 0 && !requireReleaseAlias)
		{
			err.println("Usage: " + NAME + " [--require-release-alias] < inventory.json");
			return 2;
		}

		JsonMapper json = scope.getJsonMapper();
		JsonNode document = RetentionInventory.readObject(json, in);
		Pattern stableTag = scope.getStableReleaseTagPattern();
		Set<String> references = selectPublishedAndProtectedReferences(document, stableTag);
		List<Version> versions = new ArrayList<>();
		Set<BigInteger> seenIds = new HashSet<>();
		for (JsonNode node : RetentionInventory.array(document, "package_versions"))
		{
			JsonNode id = node.path("id");
			if (!id.isIntegralNumber())
				throw new IOException("Package version id must be a positive integer");
			BigInteger value = id.bigIntegerValue();
			if (value.signum() <= 0)
				throw new IOException("Package version id must be positive: " + value);
			if (!seenIds.add(value))
				throw new IOException("Duplicate package version id: " + value);
			List<String> tags = RetentionInventory.strings(RetentionInventory.array(node.path("metadata").path("container"),
				"tags"));
			versions.add(new Version(value, tags));
		}

		List<String> retained = addUnpublishedReferences(references, versions, stableTag);
		List<BigInteger> retainedIds = new ArrayList<>();
		List<BigInteger> obsoleteIds = new ArrayList<>();
		List<BigInteger> unmanagedIds = new ArrayList<>();
		for (Version version : versions)
		{
			if (isRetained(version, retained))
				retainedIds.add(version.id());
			else if (requireReleaseAlias && version.tags().stream().noneMatch(tag -> tag.startsWith("cargo-release-")))
				unmanagedIds.add(version.id());
			else if (version.tags().isEmpty() || version.tags().stream().anyMatch(tag -> tag.startsWith("cargo-")))
				obsoleteIds.add(version.id());
			else
				unmanagedIds.add(version.id());
		}

		out.println(json.writeValueAsString(Map.of("retained_releases", retained,
			"retained_version_ids", retainedIds, "obsolete_version_ids", obsoleteIds,
			"unmanaged_version_ids", unmanagedIds)));
		return 0;
	}

	/**
	 * Returns whether a version belongs to a retained reference.
	 *
	 * @param version an inventoried version
	 * @param retained the retained references
	 * @return true if a release tag of the version names a retained reference
	 */
	private static boolean isRetained(Version version, List<String> retained)
	{
		return version.releaseTags().anyMatch(tag -> retained.stream().anyMatch(reference -> tag.endsWith("-" + reference)));
	}

	/**
	 * Selects the newest published upstream versions and adds the explicitly protected references.
	 *
	 * @param document complete inventory
	 * @param stableTag shared immutable stable-release selector
	 * @return up to three distinct published stable tags in descending numeric version order, followed by additional
	 *  protected references in inventory order
	 * @throws IOException if fields are malformed or no stable published release exists
	 */
	private static Set<String> selectPublishedAndProtectedReferences(JsonNode document, Pattern stableTag)
		throws IOException
	{
		Set<String> stable = new LinkedHashSet<>();
		for (JsonNode release : RetentionInventory.array(document, "releases"))
		{
			JsonNode tag = release.path("tag_name");
			JsonNode draft = release.path("draft");
			JsonNode prerelease = release.path("prerelease");
			boolean validRecord = tag.isString() && draft.isBoolean() && prerelease.isBoolean();
			if (!validRecord)
				throw new IOException("Release records require string tag_name and boolean draft/prerelease fields");
			if (draft.booleanValue() || prerelease.booleanValue())
				continue;
			String upstreamTag = BUILD_NUMBER.matcher(tag.stringValue()).replaceFirst("");
			if (stableTag.matcher(upstreamTag).matches())
				stable.add(upstreamTag);
		}
		if (stable.isEmpty())
			throw new IOException("No published stable release found; retention plan refused");
		List<String> ordered = new ArrayList<>(stable);
		ordered.sort(GhcrRetentionPlan::compareVersionsDescending);
		Set<String> retained = new LinkedHashSet<>(ordered.subList(0, Math.min(RETAINED_RELEASES, ordered.size())));
		for (String reference : RetentionInventory.strings(RetentionInventory.array(document, "protected_upstream_refs")))
		{
			boolean supportedReference = reference.equals("main") || stableTag.matcher(reference).matches();
			if (!supportedReference)
				throw new IOException("Protected reference must be a stable upstream tag or main: " + reference);
			retained.add(reference);
		}
		return retained;
	}

	/**
	 * Adds the versions that are still being built: the stable tags that a release tag of a package version names and
	 * that are newer than every published release.
	 *
	 * @param references the published and protected references; receives the unpublished ones
	 * @param versions every inventoried version
	 * @param stableTag shared immutable stable-release selector
	 * @return the references, followed by the newer unpublished tags in descending version order
	 */
	private static List<String> addUnpublishedReferences(Set<String> references, List<Version> versions,
		Pattern stableTag)
	{
		// The first reference is the newest published version.
		String newestPublished = references.iterator().next();
		versions.stream().
			flatMap(Version::releaseTags).
			map(tag -> tag.substring(tag.lastIndexOf("-rust-v") + 1)).
			filter(reference -> stableTag.matcher(reference).matches() &&
				compareVersionsDescending(reference, newestPublished) < 0).
			sorted(GhcrRetentionPlan::compareVersionsDescending).
			forEach(references::add);
		return List.copyOf(references);
	}

	/**
	 * Compares validated stable tags by descending numeric major, minor, and patch components.
	 *
	 * @param left first tag
	 * @param right second tag
	 * @return descending version comparison
	 */
	private static int compareVersionsDescending(String left, String right)
	{
		String[] leftParts = left.substring("rust-v".length()).split("\\.");
		String[] rightParts = right.substring("rust-v".length()).split("\\.");
		for (int index = 0; index < leftParts.length; ++index)
		{
			int comparison = new BigInteger(rightParts[index]).compareTo(new BigInteger(leftParts[index]));
			if (comparison != 0)
				return comparison;
		}
		return 0;
	}

	/**
	 * A package version's identity and tags.
	 *
	 * @param id the version ID
	 * @param tags the version's tags
	 */
	private record Version(BigInteger id, List<String> tags)
	{
		/**
		 * Returns the tags that associate the version with a release.
		 *
		 * @return the tags that start with {@code cargo-release-}
		 */
		Stream<String> releaseTags()
		{
			return tags.stream().filter(tag -> tag.startsWith("cargo-release-"));
		}
	}
}
