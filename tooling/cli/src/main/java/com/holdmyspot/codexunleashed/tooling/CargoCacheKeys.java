package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Derives exact and compatible cache tags from recorded input bytes. */
public final class CargoCacheKeys
{
    /**
     * Version of the restored-state format: the archive layout, ownership record, digest index and source snapshot.
     * <p>
     * The layered tags hash this instead of the helper's source, so a helper change that keeps the format still
     * restores earlier state. {@code CargoCacheFormatTest} fails when the format changes without an increment.
     */
    public static final int FORMAT_VERSION = 4;
    /**
     * The format version that the earlier, unlayered compatible tags hash. Those tags are read for one transition, so
     * their derivation stays fixed while {@link #FORMAT_VERSION} moves on.
     */
    public static final int LEGACY_FORMAT_VERSION = 1;

    /** Longest registry tag the cache stores: the compatible tag plus its part-format and partial-state suffixes. */
    private static final int LONGEST_TAG_LIMIT = 128;
    /** Characters a compatible tag adds around the target: its prefix, separator, key digest and longest suffix. */
    private static final int LONGEST_TAG_OVERHEAD = "cargo-seed-v2-".length() + 1 + 64 + "-parts-v2-partial".length();
    /** Characters the longest layered tag adds around the target: its prefix, separator, digest and partial suffix. */
    private static final int LONGEST_LAYERED_TAG_OVERHEAD = "cargo-deps-v1-".length() + 1 + 64 + "-partial".length();

    /** Prevents construction. */
    private CargoCacheKeys()
    {
    }

    /**
     * Hashes upstream, wrappers, helper and compiler bytes in that exact order for the exact tag, followed by an
     * optional applied-patch record. An empty record leaves the exact tag unchanged.
     * <p>
     * The compatible tag hashes only {@link #LEGACY_FORMAT_VERSION} and the compiler bytes, which include the lockfile,
     * toolchain, target and build command. Builds with those inputs share the tag across upstream commits, patch sets
     * and helper revisions, so the most recent build seeds the next. Cargo rebuilds only crates whose sources differ.
     *
     * With {@code layered} as the first argument, derives the dependency and workspace layer tags instead.
     *
     * @param arguments target, four recorded input paths and an optional applied-patch record path
     * @param out borrowed output receiving both tags after every input has been read
     * @param err borrowed diagnostics
     * @return zero on success or two for invalid or unavailable inputs, or a target so long that a derived registry tag
     *     would exceed 128 characters
     */
    static int run(String[] arguments, PrintStream out, PrintStream err)
    {
        if (arguments.length > 0 && arguments[0].equals("layered"))
            return layered(arguments, out, err);
        if (arguments.length != 5 && arguments.length != 6)
        {
            err.println("Expected target, upstream, wrappers, helper and compiler paths and an optional " +
                "applied-patch record");
            return 2;
        }
        try
        {
            String target = arguments[0];
            if (!target.matches("[A-Za-z0-9_-]+"))
                throw new IllegalArgumentException("Invalid cache target name");
            if (target.length() + LONGEST_TAG_OVERHEAD > LONGEST_TAG_LIMIT)
                throw new IllegalArgumentException("Cache target name " + target + " is longer than " +
                    (LONGEST_TAG_LIMIT - LONGEST_TAG_OVERHEAD) + " characters, the most a " + LONGEST_TAG_LIMIT +
                    "-character registry tag allows");
            byte[][] values = new byte[4][];
            for (int i = 0; i < values.length; ++i)
                values[i] = Files.readAllBytes(Path.of(arguments[i + 1]));
            byte[] patches = new byte[0];
            if (arguments.length == 6) patches = Files.readAllBytes(Path.of(arguments[5]));
            MessageDigest exact = digest();
            MessageDigest seed = digest();
            for (byte[] value : values) exact.update(value);
            exact.update(patches);
            seed.update(("cargo-cache-format=" + LEGACY_FORMAT_VERSION + "\n").getBytes(StandardCharsets.UTF_8));
            seed.update(values[3]);
            // Write LF on every platform: callers append these lines to GITHUB_OUTPUT.
            out.print("tag=cargo-v3-" + target + "-" + HexFormat.of().formatHex(exact.digest()) + "\n");
            out.print("seed_tag=cargo-seed-v2-" + target + "-" + HexFormat.of().formatHex(seed.digest()) + "\n");
            return 0;
        }
        catch (IOException | IllegalArgumentException failure)
        {
            err.println(failure.getMessage());
            return 2;
        }
    }

    /**
     * Derives the layered tags: a dependency layer that holds only third-party crate outputs and a workspace layer that
     * holds the whole output directory, each with an exact tag and a compatible seed.
     * <p>
     * Only what determines the outputs is hashed: {@link #FORMAT_VERSION}, the toolchain record (compiler, Cargo,
     * profile, target, flags and toolchain file), the lockfile record, the build selection (the command line) and the
     * digest of the source tree the build compiles. Workflow files, cache scripts and helper sources are not, because
     * they do not change what Cargo writes; a change to the restored-state format increments the version instead.
     * <ul>
     *   <li>{@code deps_tag}: toolchain and lockfile. A build with the same dependencies restores every one of them.</li>
     *   <li>{@code deps_seed_tag}: toolchain only. After a lockfile change it restores the earlier dependencies, and
     *   Cargo rebuilds only the crates whose versions or features changed.</li>
     *   <li>{@code tag}: toolchain, lockfile, selection and source tree. A hit leaves nothing to compile.</li>
     *   <li>{@code seed_tag}: toolchain, lockfile and selection. After a source change it restores the earlier workspace
     *   outputs, and Cargo rebuilds only the crates whose sources changed.</li>
     * </ul>
     * Each input is framed by its name and length, so moving bytes between inputs changes the tags.
     *
     * @param arguments {@code layered}, the target and the toolchain, lockfile, selection and source record paths
     * @param out borrowed output receiving the four tags after every input has been read
     * @param err borrowed diagnostics
     * @return zero on success or two for invalid or unavailable inputs, or a target so long that a derived registry tag
     *     would exceed 128 characters
     */
    private static int layered(String[] arguments, PrintStream out, PrintStream err)
    {
        if (arguments.length != 6)
        {
            err.println("Expected layered, target, and toolchain, lockfile, selection and source record paths");
            return 2;
        }
        try
        {
            String target = arguments[1];
            if (!target.matches("[A-Za-z0-9_-]+"))
                throw new IllegalArgumentException("Invalid cache target name");
            if (target.length() + LONGEST_LAYERED_TAG_OVERHEAD > LONGEST_TAG_LIMIT)
                throw new IllegalArgumentException("Cache target name " + target + " is longer than " +
                    (LONGEST_TAG_LIMIT - LONGEST_LAYERED_TAG_OVERHEAD) + " characters, the most a " +
                    LONGEST_TAG_LIMIT + "-character registry tag allows");
            byte[] toolchain = Files.readAllBytes(Path.of(arguments[2]));
            byte[] lockfile = Files.readAllBytes(Path.of(arguments[3]));
            byte[] selection = Files.readAllBytes(Path.of(arguments[4]));
            byte[] source = Files.readAllBytes(Path.of(arguments[5]));
            // Write LF on every platform: callers append these lines to GITHUB_OUTPUT.
            out.print("deps_tag=cargo-deps-v1-" + target + "-" +
                layer("dependencies", toolchain, lockfile) + "\n");
            out.print("deps_seed_tag=cargo-deps-v1-" + target + "-" + layer("dependency-seed", toolchain) + "\n");
            out.print("tag=cargo-ws-v1-" + target + "-" +
                layer("workspace", toolchain, lockfile, selection, source) + "\n");
            out.print("seed_tag=cargo-ws-v1-" + target + "-" +
                layer("workspace-seed", toolchain, lockfile, selection) + "\n");
            return 0;
        }
        catch (IOException | IllegalArgumentException failure)
        {
            err.println(failure.getMessage());
            return 2;
        }
    }

    /**
     * Hashes a layer's name, the format version and each input, every one framed by its length.
     *
     * @param name the layer and tag kind, which keeps tags of one family with different inputs apart
     * @param inputs the recorded input bytes, in a fixed order
     * @return the lowercase hexadecimal SHA-256 digest
     */
    private static String layer(String name, byte[]... inputs)
    {
        MessageDigest digest = digest();
        digest.update(("cargo-cache-layer=" + name + "\ncargo-cache-format=" + FORMAT_VERSION + "\n").
            getBytes(StandardCharsets.UTF_8));
        for (byte[] input : inputs)
        {
            digest.update((input.length + "\n").getBytes(StandardCharsets.UTF_8));
            digest.update(input);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Acquires an independent standard digest with no shared mutable algorithm state.
     *
     * @return the required platform SHA-256 implementation
     */
    public static MessageDigest digest()
    {
        try
        {
            return MessageDigest.getInstance("SHA-256");
        }
        catch (NoSuchAlgorithmException impossible)
        {
            throw new IllegalStateException("Required SHA-256 unavailable", impossible);
        }
    }
}
