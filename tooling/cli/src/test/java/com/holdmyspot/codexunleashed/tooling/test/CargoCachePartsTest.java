package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.CargoCacheKeys;
import com.holdmyspot.codexunleashed.tooling.CargoCacheParts;
import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.testng.SkipException;
import org.testng.annotations.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;

/** Verifies real grouped tar transfers against an in-process registry that answers ORAS commands. */
public final class CargoCachePartsTest
{
    /** Digest that no fixture file has, written into the index to observe whether a checkpoint reused it. */
    private static final String FORGED = "00".repeat(32);

    /** Creates independent method fixtures. */
    public CargoCachePartsTest()
    {
    }

    /**
     * Reuses an indexed digest only for an unchanged file whose change time predates its hashing by the margin.
     *
     * @throws IOException if fixture filesystem operations fail
     * @throws SkipException if the file system has no POSIX change times
     */
    @Test
    public void reusesAndRehashesChangedDigests() throws IOException
    {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("unix"))
            throw new SkipException("Indexed digests require POSIX change times");
        try (Fixture fixture = new Fixture())
        {
            Path library = fixture.target.resolve("library"); Files.writeString(library, "compiled");
            Path resized = fixture.target.resolve("resized"); Files.writeString(resized, "short");
            Path touched = fixture.target.resolve("touched"); Files.writeString(touched, "touched");
            CargoCacheParts.collect(fixture.scope, fixture.target, "codex");
            forge(fixture, false);
            requireThat(content(CargoCacheParts.collect(fixture.scope, fixture.target, "codex"), "library"),
                "recentChangeRehashed").isEqualTo(digest(library));

            forge(fixture, true);
            Map<String, List<List<Object>>> settled = CargoCacheParts.collect(fixture.scope, fixture.target, "codex");
            requireThat(content(settled, "library"), "settledDigestReused").isEqualTo(FORGED);
            requireThat(settled.values().stream().flatMap(List::stream).map(List::getFirst).toList(),
                "indexNotCollected").doesNotContain(CargoCacheParts.DIGESTS);

            Files.writeString(resized, "a longer value");
            Files.setLastModifiedTime(touched,
                FileTime.fromMillis(Files.getLastModifiedTime(touched).toMillis() - 5000));
            forge(fixture, true);
            Map<String, List<List<Object>>> changed = CargoCacheParts.collect(fixture.scope, fixture.target, "codex");
            requireThat(content(changed, "resized"), "resizedFileRehashed").isEqualTo(digest(resized));
            requireThat(content(changed, "touched"), "retimedFileRehashed").isEqualTo(digest(touched));
            requireThat(content(changed, "library"), "unchangedDigestReused").isEqualTo(FORGED);
        }
    }

    /**
     * Restoring a cache indexes each restored file under its new identity with its archived digest, so the next
     * checkpoint need not hash it again, and leaves no archived entry list behind.
     *
     * @throws IOException if fixture filesystem operations fail
     * @throws SkipException if the file system has no POSIX change times
     */
    @Test
    public void restoreIndexesArchivedDigests() throws IOException
    {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("unix"))
            throw new SkipException("Indexed digests require POSIX change times");
        try (Fixture fixture = new Fixture())
        {
            Files.createDirectories(fixture.target.resolve("release/deps"));
            Path library = fixture.target.resolve("release/deps/library"); Files.writeString(library, "compiled");
            requireThat(fixture.run("push", "repo:verified", "repo:previous", "codex"), "push").isEqualTo(0);
            try (Stream<Path> paths = Files.walk(fixture.target))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    if (!path.equals(fixture.target)) Files.delete(path);
            }
            requireThat(fixture.run("pull", "repo:verified", "repo:verified", "bootstrap"), "pull").isEqualTo(0);
            JsonNode index = fixture.scope.getJsonMapper().readTree(
                Files.readString(fixture.target.resolve(CargoCacheParts.DIGESTS)));
            requireThat(index.path("files").path("release/deps/library").path("digest").asString(),
                "archivedDigest").isEqualTo(digest(library));

            try (Stream<Path> children = Files.list(fixture.target))
            {
                requireThat(children.map(path -> path.getFileName().toString()).toList(), "noEntryListsRetained").
                    doesNotContain(CargoCacheParts.PART_ENTRIES);
            }
            forge(fixture, true);
            Map<String, List<List<Object>>> collected = CargoCacheParts.collect(fixture.scope, fixture.target, "codex");
            requireThat(content(collected, "release/deps/library"), "restoredIdentityAccepted").isEqualTo(FORGED);
        }
    }

    /**
     * Rejects a digest index outside the recorded format without publishing a manifest.
     *
     * @throws IOException if independent fixture allocation or writes fail
     * @throws SkipException if the file system has no POSIX change times
     */
    @Test
    public void malformedDigestIndexBlocksPublication() throws IOException
    {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("unix"))
            throw new SkipException("Indexed digests require POSIX change times");
        try (Fixture fixture = new Fixture())
        {
            Files.writeString(fixture.target.resolve("artifact"), "contents");
            Files.writeString(fixture.target.resolve(CargoCacheParts.DIGESTS),
                "{\"format_version\":1,\"unexpected\":true}");
            requireThat(fixture.run("push", "repo:never", "repo:missing", "codex"), "malformedIndex").isEqualTo(1);
            requireThat(Files.exists(fixture.registry.root.resolve("never")), "noMalformedPublication").isFalse();
        }
    }

    /**
     * Replaces every indexed digest with {@link #FORGED}, optionally dating the index after every recorded change.
     *
     * @param fixture fixture whose target holds a digest index
     * @param settled whether to move the index's hashing time beyond every change time
     * @throws IOException if the index cannot be read or rewritten
     */
    private static void forge(Fixture fixture, boolean settled) throws IOException
    {
        Path index = fixture.target.resolve(CargoCacheParts.DIGESTS);
        ObjectNode document = (ObjectNode) fixture.scope.getJsonMapper().readTree(Files.readString(index));
        for (Map.Entry<String, JsonNode> file : document.path("files").properties())
            ((ObjectNode) file.getValue()).put("digest", FORGED);
        if (settled) document.put("hashed_at_nanos", Long.MAX_VALUE);
        Files.writeString(index, document.toString());
    }

    /**
     * Finds one collected entry's content identity.
     *
     * @param groups collected output groups
     * @param relative entry path relative to the target
     * @return the entry's digest, link target or directory marker
     */
    private static Object content(Map<String, List<List<Object>>> groups, String relative)
    {
        return groups.values().stream().flatMap(List::stream).
            filter(entry -> entry.getFirst().equals(relative)).findFirst().orElseThrow().getLast();
    }

    /**
     * Hashes a file's current bytes with the cache digest.
     *
     * @param path regular file
     * @return lowercase hexadecimal digest
     * @throws IOException if the file cannot be read
     */
    private static String digest(Path path) throws IOException
    {
        return HexFormat.of().formatHex(CargoCacheKeys.digest().digest(Files.readAllBytes(path)));
    }

    /**
     * Archives exact groups, reuses unchanged layers, restores real files and retains unrelated target contents.
     *
     * @throws IOException if fixture allocation or real archive operations fail
     */
    @Test
    public void groupedPushReuseAndOverlayPull() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            Files.createDirectories(fixture.target.resolve("release/deps"));
            Files.writeString(fixture.target.resolve("release/deps/library"), "compiled λ");
            Files.writeString(fixture.target.resolve("release/deps/library.d"), "dependency report");
            requireThat(fixture.run("push", "repo:verified", "repo:previous", "codex"), "firstPush").isEqualTo(0);
            JsonNode first = fixture.scope.getJsonMapper().
                readTree(Files.readString(fixture.registry.root.resolve("last-manifest")));

            requireThat(first.path("layers").size(), "separateMetadataAndBuildGroups").isEqualTo(2);
            fixture.output.reset();
            requireThat(fixture.run("push", "repo:next", "repo:verified", "final"), "reusedPush").isEqualTo(0);
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "unchangedArchivesReused").
                contains("reused_parts=2");

            Files.delete(fixture.target.resolve("release/deps/library"));
            Files.writeString(fixture.target.resolve("unrelated"), "retain me");
            requireThat(fixture.run("pull", "repo:next", "repo:next", "bootstrap"), "overlayRestore").isEqualTo(0);
            requireThat(Files.readString(fixture.target.resolve("release/deps/library")), "actualRestoredBytes").
                isEqualTo("compiled λ");

            requireThat(Files.readString(fixture.target.resolve("unrelated")), "unrelatedRetained").
                isEqualTo("retain me");

            requireThat(fixture.temporaryChildren(), "ownedTransferChildrenRemoved").isEqualTo(0L);
        }
    }

    /**
     * Puts each compilation unit's files in one bucket chosen by its crate name, third-party crates in {@code dep-}
     * buckets and workspace crates in {@code ws-} buckets, and leaves other paths in their build-step group.
     *
     * @throws IOException if fixture storage fails
     */
    @Test public void unitsGoToStableCrateBuckets() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            Map<String, List<List<Object>>> groups = CargoCacheParts.collect(fixture.scope, fixture.target, "codex",
                Set.of("codex_core", "all"));
            Map<String, String> groupOf = new HashMap<>();
            for (Map.Entry<String, List<List<Object>>> group : groups.entrySet())
                for (List<Object> entry : group.getValue()) groupOf.put((String) entry.getFirst(), group.getKey());
            String serde = groupOf.get("ci-test/deps/libserde-0123456789abcdef.rlib");
            requireThat(serde, "serdeBucket").startsWith(CargoCacheParts.DEPENDENCY_GROUP);
            for (String path : List.of("ci-test/deps/serde-0123456789abcdef.d", "ci-test/.fingerprint/serde-0123456789abcdef",
                "ci-test/.fingerprint/serde-0123456789abcdef/lib-serde", "ci-test/build/serde-fedcba9876543210/output"))
                requireThat(groupOf.get(path), path).isEqualTo(serde);
            String libc = groupOf.get("ci-test/deps/liblibc-3333333333333333.rlib");
            requireThat(libc, "libcBucket").startsWith(CargoCacheParts.DEPENDENCY_GROUP);
            requireThat(groupOf.get("ci-test/deps/libc-3333333333333333.d"), "libcDependencyInfo").isEqualTo(libc);
            requireThat(groupOf.get("ci-test/.fingerprint/libc-3333333333333333/lib-libc"), "libcFingerprint").
                isEqualTo(libc);
            String core = groupOf.get("ci-test/deps/libcodex_core-1111111111111111.rlib");
            requireThat(core, "workspaceBucket").startsWith(CargoCacheParts.WORKSPACE_GROUP);
            requireThat(groupOf.get("ci-test/.fingerprint/codex-core-1111111111111111/lib-codex_core"),
                "workspaceFingerprint").isEqualTo(core);
            requireThat(groupOf.get("ci-test/deps/all-2222222222222222"), "workspaceTest").
                startsWith(CargoCacheParts.WORKSPACE_GROUP);
            requireThat(groupOf.get("ci-test/codex"), "outsideUnits").isEqualTo("codex");
            requireThat(groupOf.get("ci-test/deps"), "sharedDirectory").isEqualTo("metadata");
            requireThat(groupOf.get(".codex-native-abi"), "nativeAbi").isEqualTo(CargoCacheParts.NATIVE_ABI_GROUP);

            Map<String, List<List<Object>>> unknown = CargoCacheParts.collect(fixture.scope, fixture.target, "codex");
            for (String group : unknown.keySet())
                requireThat(group.startsWith(CargoCacheParts.DEPENDENCY_GROUP) ||
                    group.startsWith(CargoCacheParts.WORKSPACE_GROUP), "unclassifiedGroup").isFalse();
            requireThat(unknown.keySet().stream().anyMatch(group -> group.startsWith(CargoCacheParts.UNIT_GROUP)),
                "unitBuckets").isTrue();
        }
    }

    /**
     * Publishes a dependency layer with only third-party buckets, reusing the full layer's archives, re-uploads only
     * the bucket of a changed crate, and restores dependencies without workspace outputs.
     *
     * @throws IOException if fixture storage or archive operations fail
     */
    @Test public void dependencyLayerReusesUnchangedBuckets() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            Path metadata = fixture.root.resolve("workspace.json");
            Files.writeString(metadata, "{\"packages\":[{\"name\":\"codex-core\",\"targets\":[{\"name\":" +
                "\"codex_core\"},{\"name\":\"all\"}]}]}");
            fixture.environment.put("CARGO_CACHE_WORKSPACE_METADATA", metadata.toString());
            requireThat(fixture.run("push", "repo:all", "repo:all", "codex"), "fullPush").isEqualTo(0);
            JsonNode full = fixture.lastManifest();
            fixture.output.reset();
            requireThat(fixture.run("push", "repo:deps", "repo:deps", "codex", "--reuse-reference", "repo:all",
                "--layer", "dependencies"), "dependencyPush").isEqualTo(0);
            JsonNode dependencies = fixture.lastManifest();
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "dependencyArchivesReused").
                contains("uploaded_archive_bytes=0 ");
            Set<String> dependencyGroups = new TreeSet<>();
            for (JsonNode layer : dependencies.path("layers"))
                dependencyGroups.add(layer.path("annotations").path("io.holdmyspot.cargo.group").asString());
            Set<String> fullDependencyGroups = new TreeSet<>();
            for (JsonNode layer : full.path("layers"))
            {
                String group = layer.path("annotations").path("io.holdmyspot.cargo.group").asString();
                if (group.startsWith(CargoCacheParts.DEPENDENCY_GROUP)) fullDependencyGroups.add(group);
            }
            requireThat(fullDependencyGroups.isEmpty(), "noDependencyBuckets").isFalse();
            fullDependencyGroups.add(CargoCacheParts.NATIVE_ABI_GROUP);
            requireThat(dependencyGroups, "onlyDependencyBucketsAndAbi").isEqualTo(fullDependencyGroups);

            Files.writeString(fixture.target.resolve("ci-test/deps/liblibc-3333333333333333.rlib"), "rebuilt libc");
            fixture.output.reset();
            requireThat(fixture.run("push", "repo:next", "repo:all", "codex"), "changedPush").isEqualTo(0);
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "onlyChangedBucketUploaded").
                contains("reused_parts=" + (full.path("layers").size() - 1));

            fixture.environment.remove("CARGO_CACHE_WORKSPACE_METADATA");
            requireThat(fixture.run("push", "repo:none", "repo:none", "codex", "--layer", "dependencies"),
                "dependencyLayerNeedsMetadata").isEqualTo(2);

            try (Stream<Path> paths = Files.walk(fixture.target))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    if (!path.equals(fixture.target)) Files.delete(path);
            }
            requireThat(fixture.run("pull", "repo:deps", "repo:deps", "bootstrap"), "dependencyRestore").
                isEqualTo(0);
            requireThat(Files.readString(fixture.target.resolve(".codex-native-abi")), "restoredAbi").
                isEqualTo("os=fixture\n");
            requireThat(Files.readString(fixture.target.resolve("ci-test/deps/libserde-0123456789abcdef.rlib")),
                "restoredDependency").isEqualTo("serde");
            requireThat(Files.exists(fixture.target.resolve("ci-test/deps/libcodex_core-1111111111111111.rlib")),
                "workspaceOutputsExcluded").isFalse();
            requireThat(fixture.temporaryChildren(), "ownedTransferChildrenRemoved").isEqualTo(0L);
        }
    }

    /**
     * Carries prior hardlink owners across changed bytes, keeps symlinks opaque and uses Unicode code-point ordering.
     *
     * @throws IOException if supported fixture filesystem operations fail
     */
    @Test public void ownershipHardlinksMetadataAndUnicode() throws IOException
    {
        try (Fixture f = new Fixture())
        {
            Path first = f.target.resolve("first"); Files.writeString(first, "one");
            Files.createLink(f.target.resolve("linked"), first);
            Files.createSymbolicLink(f.target.resolve("link"), Path.of("../outside"));
            Files.writeString(f.target.resolve("\ue000"), "bmp");
            Files.writeString(f.target.resolve("😀"), "supplementary");
            Map<String, List<List<Object>>> initial = CargoCacheParts.collect(f.scope, f.target, "bwrap");
            Files.writeString(first, "changed");
            Map<String, List<List<Object>>> changed = CargoCacheParts.collect(f.scope, f.target, "codex");
            requireThat(changed.get("bwrap").stream().map(List::getFirst).toList(), "retainedPathOwners").
                isEqualTo(initial.get("bwrap").stream().map(List::getFirst).toList());
            requireThat(changed.get("bwrap").getLast().getFirst(), "pythonCodePointOrder").isEqualTo("😀");
            requireThat(changed.get("bwrap").stream().filter(entry -> entry.getFirst().equals("link")).
                findFirst().orElseThrow().getLast(), "opaqueLinkTarget").isEqualTo("../outside");
        }
    }

    /**
     * Preserves missing, unsupported, failed-command and invalid launcher statuses.
     *
     * @throws IOException if fixture allocation or archive operations fail
     */
    @Test
    public void preservesFailuresWithoutPublication() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            requireThat(fixture.run("pull", "repo:missing", "repo:missing", "bootstrap"), "missingReference").
                isEqualTo(3);

            Files.writeString(fixture.registry.root.resolve("unsupported"), "{}");
            requireThat(fixture.run("pull", "repo:unsupported", "repo:unsupported", "bootstrap"), "unsupportedFormat").
                isEqualTo(4);

            fixture.registry.failBlobPush = 23;
            Files.writeString(fixture.target.resolve("artifact"), "contents");
            requireThat(fixture.run("push", "repo:never", "repo:missing", "codex"), "uploadFailureStatus").
                isEqualTo(23);

            requireThat(Files.exists(fixture.registry.root.resolve("never")), "noManifestBeforeAllBlobs").isFalse();

            requireThat(fixture.temporaryChildren(), "failedTransferChildrenRemoved").isEqualTo(0L);
            fixture.registry.failAll = 19;
            requireThat(fixture.run("pull", "repo:missing", "repo:missing", "bootstrap"), "authenticationNotAMiss").
                isEqualTo(19);

            fixture.environment.put("CARGO_CACHE_ORAS_COMMAND", "not json");
            requireThat(CargoCacheParts.run(fixture.scope,
                new String[]{"pull", "repo", "repo:missing", "repo:missing", fixture.target.toString(),
                    fixture.temporary.toString()}, fixture.environment, fixture.out, fixture.err), "invalidLauncher").
                isEqualTo(2);
        }
    }

    /**
     * Refuses malformed stored ownership without publishing a manifest or escaping the command status boundary.
     *
     * @throws IOException if independent fixture allocation or writes fail
     */
    @Test
    public void malformedOwnershipBlocksPublication() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            Files.writeString(fixture.target.resolve(CargoCacheParts.OWNERS), "{broken");
            requireThat(fixture.run("push", "repo:never", "repo:missing", "codex"), "malformedOwnership").isEqualTo(1);

            requireThat(Files.exists(fixture.registry.root.resolve("never")), "noMalformedPublication").isFalse();

            requireThat(fixture.temporaryChildren(), "noRetainedTransfer").isEqualTo(0L);
        }
    }

    /** Owns one actual filesystem registry fixture and independent transfer inputs. */
    private static final class Fixture implements AutoCloseable
    {
        /** Shared services owned by this method. */
        private final DefaultToolingScope scope = new DefaultToolingScope();
        /** Owned fixture root. */ private final Path root;
        /** Idle Cargo output directory. */ private final Path target;
        /** Owned temporary transfer parent. */ private final Path temporary;
        /** In-process registry. */ private final Registry registry;
        /** Actual inherited environment, which supplies the tar search path. */
        private final Map<String, String> environment = new HashMap<>(System.getenv());
        /** Captured progress. */
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        /** Borrowed progress stream. */
        private final PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
        /** Borrowed diagnostic stream. */
        private final PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        /**
         * Counts retained transfers without retaining a directory descriptor.
         *
         * @return transfer children
         * @throws IOException if enumeration fails
         */
        private long temporaryChildren() throws IOException
        {
            try (Stream<Path> children = Files.list(temporary))
            {
                return children.count();
            }
        }
        /**
         * Writes the outputs of a third-party crate with a build script, a third-party crate whose name starts with
         * {@code lib}, a workspace library and a workspace test, and a file outside every unit.
         *
         * @throws IOException if storage fails
         */
        private void writeUnits() throws IOException
        {
            Path profile = target.resolve("ci-test");
            Map<String, String> files = Map.of(
                "deps/libserde-0123456789abcdef.rlib", "serde",
                "deps/serde-0123456789abcdef.d", "serde dependency info",
                ".fingerprint/serde-0123456789abcdef/lib-serde", "serde fingerprint",
                "build/serde-fedcba9876543210/output", "cargo:rerun-if-changed=build.rs",
                "deps/liblibc-3333333333333333.rlib", "libc",
                "deps/libc-3333333333333333.d", "libc dependency info",
                ".fingerprint/libc-3333333333333333/lib-libc", "libc fingerprint",
                "deps/libcodex_core-1111111111111111.rlib", "codex core",
                ".fingerprint/codex-core-1111111111111111/lib-codex_core", "codex core fingerprint",
                "deps/all-2222222222222222", "test binary");
            for (Map.Entry<String, String> file : files.entrySet())
            {
                Path path = profile.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                Files.writeString(path, file.getValue());
            }
            Files.writeString(profile.resolve("codex"), "uplifted binary");
            Files.writeString(target.resolve(".codex-native-abi"), "os=fixture\n");
        }
        /**
         * Reads the manifest that the registry last published.
         *
         * @return the manifest
         * @throws IOException if it cannot be read
         */
        private JsonNode lastManifest() throws IOException
        {
            return scope.getJsonMapper().readTree(Files.readString(registry.root.resolve("last-manifest")));
        }
        /**
         * Allocates only method-owned trees.
         *
         * @throws IOException if allocation fails
         */
        private Fixture() throws IOException
        {
            root = Files.createTempDirectory("parts-");
            target = Files.createDirectory(root.resolve("target"));
            temporary = Files.createDirectory(root.resolve("temporary"));
            registry = new Registry(Files.createDirectory(root.resolve("registry")));
        }
        /**
         * Invokes the production operation with the in-process registry.
         *
         * @param operation push or pull
         * @param reference publication or read reference
         * @param previous preceding snapshot
         * @param step current saving step
         * @param options further command options
         * @return original production status
         */
        private int run(String operation, String reference, String previous, String step, String... options)
        {
            List<String> arguments = new ArrayList<>(List.of(operation, "repo", reference, previous,
                target.toString(), temporary.toString(), "--step", step));
            arguments.addAll(List.of(options));
            return CargoCacheParts.run(scope, arguments.toArray(String[]::new), environment, registry, out, err);
        }
        /**
         * Deletes only this method's registry, target and transient trees.
         *
         * @throws IOException if owned cleanup fails
         */
        @Override public void close() throws IOException
        {
            scope.close();
            out.close();
            err.close();
            try (Stream<Path> paths = Files.walk(root))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.delete(path);
            }
        }
    }

    /** Answers the ORAS commands that the production helper issues, storing everything under one owned root. */
    private static final class Registry implements CargoCacheParts.Oras
    {
        /** Owned storage root. */
        private final Path root;
        /** Status that every command returns instead of running, or zero. */
        private int failAll;
        /** Status that blob pushes return instead of storing, or zero. */
        private int failBlobPush;
        /**
         * Creates a registry over an owned root.
         *
         * @param root owned storage root
         */
        private Registry(Path root)
        {
            this.root = root;
        }
        @Override public CargoCacheParts.Result run(List<String> arguments) throws IOException
        {
            if (failAll != 0) return new CargoCacheParts.Result(failAll, "", "unauthorized\n");
            String verb = arguments.get(0) + " " + arguments.get(1);
            String last = arguments.getLast();
            switch (verb)
            {
                case "manifest fetch" ->
                {
                    Path path = root.resolve(last.substring(last.lastIndexOf(':') + 1));
                    if (!Files.exists(path)) return new CargoCacheParts.Result(1, "", "MANIFEST_UNKNOWN\n");
                    String content = "{\"content\":" + Files.readString(path) +
                        ",\"digest\":\"sha256:fixture\"}";
                    return new CargoCacheParts.Result(0, content, "");
                }
                case "blob push" ->
                {
                    if (failBlobPush != 0)
                        return new CargoCacheParts.Result(failBlobPush, "", "fixture blob failure\n");
                    byte[] bytes = Files.readAllBytes(Path.of(last));
                    String digest = HexFormat.of().formatHex(CargoCacheKeys.digest().digest(bytes));
                    Files.write(root.resolve("blob-" + digest), bytes);
                    String descriptor = "{\"mediaType\":\"" + arguments.get(4) +
                        "\",\"digest\":\"sha256:" + digest + "\",\"size\":" + bytes.length + "}";
                    return new CargoCacheParts.Result(0, descriptor, "");
                }
                case "manifest push" ->
                {
                    Path input = Path.of(arguments.get(3));
                    Files.copy(input, root.resolve("last-manifest"), StandardCopyOption.REPLACE_EXISTING);
                    String reference = arguments.get(2);
                    for (String alias : reference.substring(reference.lastIndexOf(':') + 1).split(","))
                        Files.copy(input, root.resolve(alias), StandardCopyOption.REPLACE_EXISTING);
                    return new CargoCacheParts.Result(0, "published\n", "");
                }
                case "blob fetch" ->
                {
                    Files.copy(root.resolve("blob-" + last.substring(last.lastIndexOf(':') + 1)),
                        Path.of(arguments.get(3)),
                        StandardCopyOption.REPLACE_EXISTING);
                    return new CargoCacheParts.Result(0, "", "");
                }
                default -> throw new IOException("Unexpected ORAS command: " + arguments);
            }
        }
    }
}
