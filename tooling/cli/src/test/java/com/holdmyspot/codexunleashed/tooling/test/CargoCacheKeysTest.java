package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.CargoCacheKeys;
import com.holdmyspot.codexunleashed.tooling.Main;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.testng.annotations.Test;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/** Verifies public cache identities from independent immutable method fixtures. */
public final class CargoCacheKeysTest
{
    /** Creates independent method fixtures. */
    public CargoCacheKeysTest()
    {
    }

    /**
     * Retains exact input byte order, including binary bytes and line endings, in the exact tag. The compatible tag
     * hashes only the cache format version and the compiler inputs, so upstream, wrapper and helper changes keep it.
     *
     * @throws IOException if fixture storage fails
     * @throws NoSuchAlgorithmException if SHA-256 is unavailable
     */
    @Test public void exactBytesAndCompatibleSeeds() throws IOException, NoSuchAlgorithmException
    {
        try (Fixture fixture = new Fixture())
        {
            byte[][] bytes = {
                new byte[] {65, 0, 13, 10},
                "wrapper\n".getBytes(StandardCharsets.UTF_8),
                "helper\r\n".getBytes(StandardCharsets.UTF_8),
                "compiler λ".getBytes(StandardCharsets.UTF_8)
            };
            for (int i = 0; i < bytes.length; ++i) Files.write(fixture.inputs.get(i), bytes[i]);
            requireThat(fixture.run("target"), "publicStatus").isEqualTo(0);
            MessageDigest exact = MessageDigest.getInstance("SHA-256");
            MessageDigest seed = MessageDigest.getInstance("SHA-256");
            for (byte[] value : bytes) exact.update(value);
            seed.update(("cargo-cache-format=" + CargoCacheKeys.LEGACY_FORMAT_VERSION + "\n").getBytes(
                StandardCharsets.UTF_8));
            seed.update(bytes[3]);
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "orderedIdentityBytes").isEqualTo(
                "tag=cargo-v3-target-" + HexFormat.of().formatHex(exact.digest()) +
                    "\nseed_tag=cargo-seed-v2-target-" + HexFormat.of().formatHex(seed.digest()) + "\n");
            String originalSeed = fixture.output.toString(StandardCharsets.UTF_8).lines().toList().getLast();
            for (int changed = 0; changed < 3; ++changed)
            {
                fixture.output.reset();
                Files.writeString(fixture.inputs.get(changed), "changed " + changed, StandardCharsets.UTF_8);
                requireThat(fixture.run("target"), "changedStatus").isEqualTo(0);
                requireThat(fixture.output.toString(StandardCharsets.UTF_8).lines().toList().getLast(),
                    "compilerOnlySeed").isEqualTo(originalSeed);
            }
            fixture.output.reset();
            Files.writeString(fixture.inputs.get(3), "new compiler", StandardCharsets.UTF_8);
            fixture.run("target");
            requireThat(fixture.output.toString(StandardCharsets.UTF_8).lines().toList().getLast().equals(originalSeed),
                "compilerPartitionsSeed").isFalse();
        }
    }

    /**
     * An empty applied-patch record keeps the pristine tags, and applied patches partition only the exact tag, so a
     * patched build seeds from pristine outputs without ever matching them exactly.
     *
     * @throws IOException if fixture storage fails
     */
    @Test public void appliedPatchesPartitionOnlyExactTags() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            requireThat(fixture.run("target"), "pristineStatus").isEqualTo(0);
            List<String> pristine = fixture.output.toString(StandardCharsets.UTF_8).lines().toList();
            Path patches = fixture.root.resolve("patches");
            Files.writeString(patches, "", StandardCharsets.UTF_8);
            fixture.output.reset();
            requireThat(fixture.run("target", patches), "emptyPatchesStatus").isEqualTo(0);
            requireThat(fixture.output.toString(StandardCharsets.UTF_8).lines().toList(), "emptyPatchesTags").
                isEqualTo(pristine);

            Files.writeString(patches, "0123  patches/one.patch\n", StandardCharsets.UTF_8);
            fixture.output.reset();
            requireThat(fixture.run("target", patches), "patchedStatus").isEqualTo(0);
            List<String> patched = fixture.output.toString(StandardCharsets.UTF_8).lines().toList();
            requireThat(patched.getFirst(), "patchedExactTag").isNotEqualTo(pristine.getFirst());
            requireThat(patched.getLast(), "sharedSeedTag").isEqualTo(pristine.getLast());
        }
    }

    /**
     * Invalid targets and unreadable inputs return two without publishing partial tags.
     *
     * @throws IOException if fixture storage fails
     */
    @Test public void invalidInputsPublishNoTags() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            for (String target : List.of("", "../target", "target:other", "λ", "target with spaces"))
                requireThat(fixture.run(target), "invalidTarget").isEqualTo(2);
            Files.delete(fixture.inputs.getLast());
            requireThat(fixture.run("target"), "missingInput").isEqualTo(2);
            requireThat(fixture.output.size(), "noPartialOutputs").isEqualTo(0);
        }
    }

    /**
     * A registry tag holds at most 128 characters, and the longest derived tag is the compatible tag plus the
     * {@code -parts-v2-partial} suffix. A target that would exceed it returns two before publishing any tag.
     *
     * @throws IOException if fixture storage fails
     */
    @Test public void tooLongTargetPublishesNoTags() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            String longest = "a".repeat(128 - "cargo-seed-v2-".length() - 1 - 64 - "-parts-v2-partial".length());
            requireThat(fixture.run(longest), "longestStatus").isEqualTo(0);
            String seed = fixture.output.toString(StandardCharsets.UTF_8).lines().toList().getLast().substring(
                "seed_tag=".length());
            requireThat((seed + "-parts-v2-partial").length(), "longestTag").isEqualTo(128);
            fixture.output.reset();
            requireThat(fixture.run(longest + "a"), "tooLongStatus").isEqualTo(2);
            requireThat(fixture.output.size(), "noTooLongOutputs").isEqualTo(0);
        }
    }

    /**
     * Each layered tag changes with exactly the inputs that determine its outputs: the dependency tags ignore the
     * selection and the source tree, the seeds ignore the lockfile or the source tree, and the exact workspace tag
     * changes with every input.
     *
     * @throws IOException if fixture storage fails
     */
    @Test public void layeredTagsFollowOnlyTheirInputs() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            Map<String, String> original = fixture.layered("target");
            requireThat(original.keySet(), "layeredTagNames").
                isEqualTo(Set.of("deps_tag", "deps_seed_tag", "tag", "seed_tag"));
            requireThat(original.get("deps_tag"), "dependencyTag").startsWith("cargo-deps-v1-target-");
            requireThat(original.get("deps_seed_tag"), "dependencySeed").startsWith("cargo-deps-v1-target-");
            requireThat(original.get("tag"), "workspaceTag").startsWith("cargo-ws-v1-target-");
            requireThat(original.get("seed_tag"), "workspaceSeed").startsWith("cargo-ws-v1-target-");
            requireThat(new HashSet<>(original.values()).size(), "distinctTags").isEqualTo(4);
            // toolchain, lockfile, selection, source: which tags each input changes
            Map<Integer, Set<String>> changes = Map.of(
                0, Set.of("deps_tag", "deps_seed_tag", "tag", "seed_tag"),
                1, Set.of("deps_tag", "tag", "seed_tag"),
                2, Set.of("tag", "seed_tag"),
                3, Set.of("tag"));
            for (Map.Entry<Integer, Set<String>> change : changes.entrySet())
            {
                Path input = fixture.inputs.get(change.getKey());
                byte[] before = Files.readAllBytes(input);
                Files.writeString(input, "changed", StandardCharsets.UTF_8);
                Map<String, String> changed = fixture.layered("target");
                Files.write(input, before);
                Set<String> differing = new HashSet<>();
                for (String name : original.keySet())
                    if (!original.get(name).equals(changed.get(name))) differing.add(name);
                requireThat(differing, "tagsChangedByInput" + change.getKey()).isEqualTo(change.getValue());
            }
            // Moving a byte from one input to the next changes the tags, because every input is framed by its length.
            Files.writeString(fixture.inputs.get(0), "upstreamw", StandardCharsets.UTF_8);
            Files.writeString(fixture.inputs.get(1), "rappers", StandardCharsets.UTF_8);
            Files.writeString(fixture.inputs.get(0), "upstream", StandardCharsets.UTF_8);
            Files.writeString(fixture.inputs.get(1), "wrappers", StandardCharsets.UTF_8);
            requireThat(fixture.layered("target"), "restoredInputs").isEqualTo(original);
            Files.writeString(fixture.inputs.get(0), "upstreamw", StandardCharsets.UTF_8);
            Files.writeString(fixture.inputs.get(1), "rappers", StandardCharsets.UTF_8);
            requireThat(fixture.layered("target").get("deps_tag").equals(original.get("deps_tag")),
                "framedInputs").isFalse();
        }
    }

    /**
     * A layered tag holds at most 128 characters, the longest being a dependency tag with the {@code -partial} suffix,
     * and a target that would exceed it returns two before publishing any tag.
     *
     * @throws IOException if fixture storage fails
     */
    @Test public void tooLongLayeredTargetPublishesNoTags() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            String longest = "a".repeat(128 - "cargo-deps-v1-".length() - 1 - 64 - "-partial".length());
            Map<String, String> tags = fixture.layered(longest);
            requireThat((tags.get("deps_tag") + "-partial").length(), "longestLayeredTag").isEqualTo(128);
            fixture.output.reset();
            requireThat(fixture.runLayered(longest + "a"), "tooLongStatus").isEqualTo(2);
            requireThat(fixture.output.size(), "noTooLongOutputs").isEqualTo(0);
            Files.delete(fixture.inputs.getLast());
            requireThat(fixture.runLayered("target"), "missingInput").isEqualTo(2);
            requireThat(fixture.output.size(), "noPartialOutputs").isEqualTo(0);
        }
    }

    /** Owns independent recorded input bytes and borrowed command output. */
    private static final class Fixture implements AutoCloseable
    {
        /** Owned source root. */ private final Path root;
        /** Exact input files. */ private final List<Path> inputs = new ArrayList<>();
        /** Public command output. */ private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        /** Borrowed output wrapper. */
        private final PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
        /** Independent diagnostics. */
        private final PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        /**
         * Writes four independent source records.
         *
         * @throws IOException if storage fails
         */
        private Fixture() throws IOException
        {
            root = Files.createTempDirectory("keys-");
            for (String name : List.of("upstream", "wrappers", "helper", "compiler"))
            {
                Path file = root.resolve(name);
                Files.writeString(file, name, StandardCharsets.UTF_8);
                inputs.add(file);
            }
        }
        /**
         * Invokes the actual public command without closing borrowed streams.
         *
         * @param target supplied target name
         * @param extra optional trailing input paths
         * @return public status
         */
        private int run(String target, Path... extra)
        {
            List<String> args = new ArrayList<>(List.of("cargo-cache-keys", target));
            inputs.forEach(path -> args.add(path.toString()));
            for (Path path : extra) args.add(path.toString());
            return Main.run(args.toArray(String[]::new), new ByteArrayInputStream(new byte[0]), out, err);
        }
        /**
         * Invokes the public layered command with the four inputs as toolchain, lockfile, selection and source.
         *
         * @param target supplied target name
         * @return public status
         */
        private int runLayered(String target)
        {
            List<String> args = new ArrayList<>(List.of("cargo-cache-keys", "layered", target));
            inputs.forEach(path -> args.add(path.toString()));
            return Main.run(args.toArray(String[]::new), new ByteArrayInputStream(new byte[0]), out, err);
        }
        /**
         * Derives the layered tags and parses them.
         *
         * @param target supplied target name
         * @return each tag by its output name
         */
        private Map<String, String> layered(String target)
        {
            output.reset();
            requireThat(runLayered(target), "layeredStatus").isEqualTo(0);
            Map<String, String> tags = new HashMap<>();
            for (String line : output.toString(StandardCharsets.UTF_8).lines().toList())
            {
                int separator = line.indexOf('=');
                tags.put(line.substring(0, separator), line.substring(separator + 1));
            }
            return tags;
        }
        /**
         * Deletes only the owned fixture.
         *
         * @throws IOException if deletion fails
         */
        @Override public void close() throws IOException
        {
            out.close();
            err.close();
            for (Path input : inputs)
                Files.deleteIfExists(input);
            Files.deleteIfExists(root.resolve("patches")); Files.delete(root);
        }
    }
}
