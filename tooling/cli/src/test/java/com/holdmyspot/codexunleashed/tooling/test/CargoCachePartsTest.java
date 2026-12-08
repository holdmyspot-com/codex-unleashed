package com.holdmyspot.codexunleashed.tooling.test;

import com.holdmyspot.codexunleashed.tooling.CargoCacheKeys;
import com.holdmyspot.codexunleashed.tooling.CargoCacheParts;
import com.holdmyspot.codexunleashed.tooling.DefaultToolingScope;
import com.holdmyspot.codexunleashed.tooling.RetryingOras;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.testng.SkipException;
import org.testng.annotations.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;
import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;

/** Verifies real grouped tar transfers against an in-process registry that answers ORAS commands. */
public final class CargoCachePartsTest
{
    /** Digest that no fixture file has, written into the index to observe whether a checkpoint reused it. */
    private static final String FORGED = "00".repeat(32);
    /** The refusal that failed run 46950277721's Windows build, as ORAS prints it. */
    private static final String RATE_LIMIT = "Error from destination registry for " +
        "\"ghcr.io/holdmyspot-com/cargo-cache-main-new@sha256:04a5\": toomanyrequests: retry-after: " +
        "11.609017ms, allowed: 2000/minute\n";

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
                contains("transferred_bytes=0 skipped_blobs=2 ");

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
     * Puts the files of all of a package's compilation units in one group: third-party packages in {@code dep-}
     * groups named by package and package id hash, workspace packages in {@code ws-} groups named by package, and paths
     * outside every fingerprinted unit in their build-step group.
     *
     * @throws IOException if fixture storage fails
     */
    @Test public void eachPackageFormsOneGroup() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            Map<String, List<List<Object>>> groups = CargoCacheParts.collect(fixture.scope, fixture.target, "codex",
                Set.of("codex-core"));
            Map<String, String> groupOf = new HashMap<>();
            for (Map.Entry<String, List<List<Object>>> group : groups.entrySet())
                for (List<Object> entry : group.getValue()) groupOf.put((String) entry.getFirst(), group.getKey());
            // The library, the build script and the build script's run are three units of one package.
            String serde = CargoCacheParts.DEPENDENCY_GROUP + "serde-ffffffffffffffff";
            List<String> serdePaths = List.of("ci-test/deps/libserde-0123456789abcdef.rlib",
                "ci-test/deps/serde-0123456789abcdef.d", "ci-test/.fingerprint/serde-0123456789abcdef",
                "ci-test/.fingerprint/serde-0123456789abcdef/lib-serde",
                "ci-test/.fingerprint/serde-0123456789abcdef/lib-serde.json",
                "ci-test/build/serde-aaaaaaaaaaaaaaaa/build-script-build",
                "ci-test/.fingerprint/serde-aaaaaaaaaaaaaaaa/build-script-build-script-build.json",
                "ci-test/build/serde-fedcba9876543210/output",
                "ci-test/.fingerprint/serde-fedcba9876543210/run-build-script-build-script-build");
            for (String path : serdePaths) requireThat(groupOf.get(path), path).isEqualTo(serde);
            String libc = CargoCacheParts.DEPENDENCY_GROUP + "libc-0000000000000022";
            requireThat(groupOf.get("ci-test/deps/liblibc-3333333333333333.rlib"), "libcUnit").isEqualTo(libc);
            requireThat(groupOf.get("ci-test/deps/libc-3333333333333333.d"), "libcDependencyInfo").isEqualTo(libc);
            requireThat(groupOf.get("ci-test/.fingerprint/libc-3333333333333333/lib-libc"), "libcFingerprint").
                isEqualTo(libc);
            String core = CargoCacheParts.WORKSPACE_GROUP + "codex-core";
            requireThat(groupOf.get("ci-test/deps/libcodex_core-1111111111111111.rlib"), "workspaceLibrary").
                isEqualTo(core);
            requireThat(groupOf.get("ci-test/.fingerprint/codex-core-1111111111111111/lib-codex_core"),
                "workspaceFingerprint").isEqualTo(core);
            // A test binary that nothing depends on has no package id, but its fingerprint names its package.
            requireThat(groupOf.get("ci-test/deps/codex_core-2222222222222222"), "workspaceTest").isEqualTo(core);
            requireThat(groupOf.get("ci-test/.fingerprint/codex-core-2222222222222222/test-lib-codex_core"),
                "workspaceTestFingerprint").isEqualTo(core);
            requireThat(groupOf.get("ci-test/deps/liborphan-4444444444444444.rlib"), "unfingerprintedUnit").
                isEqualTo("codex");
            requireThat(groupOf.get("ci-test/codex"), "outsideUnits").isEqualTo("codex");
            requireThat(groupOf.get("ci-test/deps"), "sharedDirectory").isEqualTo("metadata");
            requireThat(groupOf.get(".codex-native-abi"), "nativeAbi").isEqualTo(CargoCacheParts.NATIVE_ABI_GROUP);

            Map<String, List<List<Object>>> unknown = CargoCacheParts.collect(fixture.scope, fixture.target, "codex");
            for (String group : unknown.keySet())
                requireThat(group.startsWith(CargoCacheParts.DEPENDENCY_GROUP) ||
                    group.startsWith(CargoCacheParts.WORKSPACE_GROUP), "unclassifiedGroup").isFalse();
            requireThat(unknown.get(CargoCacheParts.PACKAGE_GROUP + "serde-ffffffffffffffff"), "unclassifiedPackage").
                isEqualTo(groups.get(serde));
        }
    }

    /**
     * Skips the groups that a pull's output directory already holds unchanged, and downloads only a changed one.
     *
     * @throws IOException if fixture storage or archive operations fail
     * @throws SkipException if the file system has no POSIX change times, so no digest index is written
     */
    @Test public void pullSkipsGroupsAlreadyPresent() throws IOException
    {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("unix"))
            throw new SkipException("Comparing present groups requires the digest index");
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            requireThat(fixture.run("push", "repo:all", "repo:all", "codex"), "push").isEqualTo(0);
            int layers = fixture.lastManifest().path("layers").size();
            try (Stream<Path> paths = Files.walk(fixture.target))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    if (!path.equals(fixture.target)) Files.delete(path);
            }
            fixture.output.reset();
            requireThat(fixture.run("pull", "repo:all", "repo:all", "bootstrap"), "freshPull").isEqualTo(0);
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "freshPullSkipsNothing").
                contains("blobs=" + layers + " ").contains(" skipped_blobs=0 ");

            Path libc = fixture.target.resolve("ci-test/deps/liblibc-3333333333333333.rlib");
            Files.writeString(libc, "locally rebuilt");
            fixture.output.reset();
            requireThat(fixture.run("pull", "repo:all", "repo:all", "bootstrap"), "repeatedPull").isEqualTo(0);
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "onlyChangedGroupDownloaded").
                contains(" skipped_blobs=" + (layers - 1) + " ");
            requireThat(Files.readString(libc), "changedGroupRestored").isEqualTo("libc");
            requireThat(Files.readString(fixture.target.resolve("ci-test/deps/libserde-0123456789abcdef.rlib")),
                "skippedGroupIntact").isEqualTo("serde");
            requireThat(fixture.temporaryChildren(), "ownedTransferChildrenRemoved").isEqualTo(0L);
        }
    }

    /**
     * Rejects a transfer concurrency that is not a positive integer.
     *
     * @throws IOException if fixture allocation fails
     */
    @Test public void rejectsInvalidConcurrency() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.environment.put("CARGO_CACHE_CONCURRENCY", "0");
            requireThat(fixture.run("pull", "repo:missing", "repo:missing", "bootstrap"), "zeroConcurrency").
                isEqualTo(2);
            fixture.environment.put("CARGO_CACHE_CONCURRENCY", "4");
            requireThat(fixture.run("pull", "repo:missing", "repo:missing", "bootstrap"), "explicitConcurrency").
                isEqualTo(3);
        }
    }

    /**
     * Moves blobs in batches that fit in half the free disk, uploading and deleting each push batch before archiving
     * the next, and restores the batched artifact.
     *
     * @throws IOException if fixture storage or archive operations fail
     */
    @Test public void transfersInDiskSizedBatches() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            // Every archive's bound exceeds 64 KiB, so each batch holds one blob.
            fixture.free = 200_000;
            requireThat(fixture.run("push", "repo:all", "repo:all", "codex"), "batchedPush").isEqualTo(0);
            JsonNode manifest = fixture.lastManifest();
            int layers = manifest.path("layers").size();
            requireThat(fixture.registry.uploads, "copyPerBlob").isEqualTo(layers);
            for (JsonNode layer : manifest.path("layers"))
                requireThat(Files.exists(fixture.registry.root.resolve(
                    "blob-" + layer.path("digest").asString().substring(7))), "everyLayerUploaded").isTrue();
            try (Stream<Path> paths = Files.walk(fixture.target))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    if (!path.equals(fixture.target)) Files.delete(path);
            }
            // Each layer is far smaller than half the free disk, so one batch holds them all.
            fixture.free = 1L << 40;
            requireThat(fixture.run("pull", "repo:all", "repo:all", "bootstrap"), "singleBatchPull").isEqualTo(0);
            requireThat(fixture.registry.downloads, "metadataDownloadedLast").isEqualTo(2);
            fixture.registry.downloads = 0;
            try (Stream<Path> paths = Files.walk(fixture.target))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    if (!path.equals(fixture.target)) Files.delete(path);
            }
            long largest = 0;
            for (JsonNode layer : manifest.path("layers")) largest = Math.max(largest, layer.path("size").asLong());
            fixture.free = largest + 1;
            requireThat(fixture.run("pull", "repo:all", "repo:all", "bootstrap"), "batchedPull").isEqualTo(0);
            requireThat(fixture.registry.downloads, "severalPullBatches").isGreaterThan(2);
            requireThat(Files.readString(fixture.target.resolve("ci-test/deps/libserde-0123456789abcdef.rlib")),
                "batchedRestore").isEqualTo("serde");
            requireThat(fixture.temporaryChildren(), "ownedTransferChildrenRemoved").isEqualTo(0L);
        }
    }

    /**
     * Fails a transfer, before it moves any blob, when one blob cannot fit on the free disk, naming the numbers in a
     * workflow error annotation.
     *
     * @throws IOException if fixture storage or archive operations fail
     */
    @Test public void failsEarlyWithoutDiskForOneBlob() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            fixture.free = 1000;
            requireThat(fixture.run("push", "repo:all", "repo:all", "codex"), "pushWithoutDisk").isEqualTo(1);
            requireThat(fixture.errors.toString(StandardCharsets.UTF_8), "pushDiagnostic").
                startsWith("::error::The cache push needs ").contains(" but only 1000 bytes are free.");
            requireThat(fixture.registry.uploads, "nothingUploaded").isEqualTo(0);
            requireThat(Files.exists(fixture.registry.root.resolve("all")), "nothingPublished").isFalse();

            fixture.free = 1L << 40;
            requireThat(fixture.run("push", "repo:all", "repo:all", "codex"), "push").isEqualTo(0);
            // A target that holds the groups would skip them, so the pull starts empty.
            try (Stream<Path> paths = Files.walk(fixture.target))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    if (!path.equals(fixture.target)) Files.delete(path);
            }
            fixture.errors.reset();
            fixture.free = 10;
            requireThat(fixture.run("pull", "repo:all", "repo:all", "bootstrap"), "pullWithoutDisk").isEqualTo(1);
            requireThat(fixture.errors.toString(StandardCharsets.UTF_8), "pullDiagnostic").
                startsWith("::error::The cache pull needs ").contains(" but only 10 bytes are free.");
            requireThat(fixture.registry.downloads, "nothingDownloaded").isEqualTo(0);
            requireThat(fixture.temporaryChildren(), "ownedTransferChildrenRemoved").isEqualTo(0L);
        }
    }

    /**
     * Keeps every extracted blob present in the pull's layout while the next batch downloads: ORAS copies each blob
     * that its destination lacks, so a blob that went missing for a moment would be downloaded again and could
     * collide with the extraction that replaces it (Linux run 46774323361).
     *
     * @throws IOException if fixture storage, archive or watch operations fail
     * @throws SkipException if the file system does not report the layout's changes promptly
     */
    @Test public void pullKeepsExtractedBlobsPresent() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            requireThat(fixture.run("push", "repo:all", "repo:all", "codex"), "push").isEqualTo(0);
            try (Stream<Path> paths = Files.walk(fixture.target))
            {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    if (!path.equals(fixture.target)) Files.delete(path);
            }
            try (LayoutWatch watch = new LayoutWatch())
            {
                fixture.registry.watch = watch;
                requireThat(fixture.run("pull", "repo:all", "repo:all", "bootstrap"), "pull").isEqualTo(0);
                // One batch of every group but the metadata group, which then downloads while that batch extracts.
                requireThat(fixture.registry.downloads, "downloads").isEqualTo(2);
                if (!watch.observed)
                    throw new SkipException("The file system did not report the layout's changes promptly");
                requireThat(watch.recreated(), "blobsRecreatedAfterRemoval").isEmpty();
            }
            requireThat(Files.readString(fixture.target.resolve("ci-test/deps/libserde-0123456789abcdef.rlib")),
                "restored").isEqualTo("serde");
        }
    }

    /**
     * Publishes a dependency layer with only third-party units, reusing the full layer's archives, re-uploads only
     * the group of a changed unit, and restores dependencies without workspace outputs.
     *
     * @throws IOException if fixture storage or archive operations fail
     */
    @Test public void dependencyLayerReusesUnchangedUnits() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            Path metadata = fixture.root.resolve("workspace.json");
            Files.writeString(metadata, "{\"packages\":[{\"name\":\"codex-core\"}]}");
            fixture.environment.put("CARGO_CACHE_WORKSPACE_METADATA", metadata.toString());
            requireThat(fixture.run("push", "repo:all", "repo:all", "codex"), "fullPush").isEqualTo(0);
            JsonNode full = fixture.lastManifest();
            fixture.output.reset();
            requireThat(fixture.run("push", "repo:deps", "repo:deps", "codex", "--reuse-reference", "repo:all",
                "--layer", "dependencies"), "dependencyPush").isEqualTo(0);
            JsonNode dependencies = fixture.lastManifest();
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "dependencyArchivesReused").
                contains("transferred_bytes=0 ");
            Set<String> dependencyGroups = new TreeSet<>();
            for (JsonNode layer : dependencies.path("layers"))
                dependencyGroups.add(layer.path("annotations").path("io.holdmyspot.cargo.group").asString());
            Set<String> fullDependencyGroups = new TreeSet<>();
            for (JsonNode layer : full.path("layers"))
            {
                String group = layer.path("annotations").path("io.holdmyspot.cargo.group").asString();
                if (group.startsWith(CargoCacheParts.DEPENDENCY_GROUP)) fullDependencyGroups.add(group);
            }
            requireThat(fullDependencyGroups.isEmpty(), "noDependencyUnits").isFalse();
            fullDependencyGroups.add(CargoCacheParts.NATIVE_ABI_GROUP);
            requireThat(dependencyGroups, "onlyDependencyUnitsAndAbi").isEqualTo(fullDependencyGroups);

            Files.writeString(fixture.target.resolve("ci-test/deps/liblibc-3333333333333333.rlib"), "rebuilt libc");
            fixture.output.reset();
            requireThat(fixture.run("push", "repo:next", "repo:all", "codex"), "changedPush").isEqualTo(0);
            requireThat(fixture.output.toString(StandardCharsets.UTF_8), "onlyChangedPackageUploaded").
                contains("skipped_blobs=" + (full.path("layers").size() - 1) + " ");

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
     * Publishes a layer whose verified tag is accepted by the registry while its partial variant is not (129
     * characters, as the aarch64 musl dependency layer's was), without fetching the partial variant.
     *
     * @throws IOException if fixture storage or archive operations fail
     */
    @Test public void longTagWhosePartialVariantExceedsTheRegistryLimitStillPublishes() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.writeUnits();
            String tag = "t".repeat(121);
            requireThat(fixture.run("push", "repo:" + tag, "repo:" + tag, "codex"), "longTagPush").isEqualTo(0);
            requireThat(Files.exists(fixture.root.resolve("registry").resolve(tag)), "longTagPublished").isTrue();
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
     * A push that GHCR rate-limits waits and uploads again, and publishes only after the upload succeeded.
     *
     * @throws IOException if fixture allocation or archive operations fail
     */
    @Test
    public void pushRetriesRateLimit() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            Files.writeString(fixture.target.resolve("artifact"), "contents");
            fixture.registry.rateLimits = 2;
            List<Duration> pauses = new ArrayList<>();
            CargoCacheParts.Oras retrying = new RetryingOras(fixture.registry, pauses::add, fixture.err);
            requireThat(fixture.run(retrying, "push", "repo:saved", "repo:missing", "codex"), "push").isEqualTo(0);

            requireThat(pauses.size(), "pauses").isEqualTo(2);
            requireThat(fixture.registry.concurrencies.size(), "copies").isEqualTo(3);
            requireThat(Files.exists(fixture.registry.root.resolve("saved")), "published").isTrue();
            requireThat(fixture.errors.toString(StandardCharsets.UTF_8), "retryDiagnostics").
                contains("ORAS cp attempt 2 of 5");
        }
    }

    /**
     * A push that GHCR keeps rate-limiting fails with the registry's status after the bounded attempts, publishing
     * nothing and leaving no scratch behind.
     *
     * @throws IOException if fixture allocation or archive operations fail
     */
    @Test
    public void pushGivesUpUnderPersistentRateLimit() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            Files.writeString(fixture.target.resolve("artifact"), "contents");
            fixture.registry.rateLimits = Integer.MAX_VALUE;
            List<Duration> pauses = new ArrayList<>();
            CargoCacheParts.Oras retrying = new RetryingOras(fixture.registry, pauses::add, fixture.err);
            requireThat(fixture.run(retrying, "push", "repo:never", "repo:missing", "codex"), "push").isEqualTo(1);

            requireThat(pauses.size(), "pauses").isEqualTo(RetryingOras.MAX_ATTEMPTS - 1);
            requireThat(Files.exists(fixture.registry.root.resolve("never")), "nothingPublished").isFalse();
            requireThat(fixture.errors.toString(StandardCharsets.UTF_8), "registryDiagnostic").
                contains("toomanyrequests");
            requireThat(fixture.temporaryChildren(), "scratchRemoved").isEqualTo(0L);
        }
    }

    /**
     * A pull whose blob download GHCR rate-limits waits and downloads again.
     *
     * @throws IOException if fixture allocation or archive operations fail
     */
    @Test
    public void pullRetriesRateLimit() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            Files.writeString(fixture.target.resolve("artifact"), "contents");
            requireThat(fixture.run("push", "repo:saved", "repo:missing", "codex"), "push").isEqualTo(0);
            Files.delete(fixture.target.resolve("artifact"));
            Files.deleteIfExists(fixture.target.resolve(CargoCacheParts.OWNERS));

            fixture.registry.rateLimits = 1;
            List<Duration> pauses = new ArrayList<>();
            CargoCacheParts.Oras retrying = new RetryingOras(fixture.registry, pauses::add, fixture.err);
            requireThat(fixture.run(retrying, "pull", "repo:saved", "repo:saved", "bootstrap"), "pull").isEqualTo(0);

            requireThat(pauses.size(), "pauses").isEqualTo(1);
            requireThat(Files.readString(fixture.target.resolve("artifact")), "restored").isEqualTo("contents");
        }
    }

    /**
     * A push keeps fewer blobs in flight than a pull unless the environment says otherwise, which both then follow.
     *
     * @throws IOException if fixture allocation or archive operations fail
     */
    @Test
    public void pushDefaultsToFewerBlobsInFlightThanPull() throws IOException
    {
        try (Fixture fixture = new Fixture())
        {
            fixture.environment.remove("CARGO_CACHE_CONCURRENCY");
            Files.writeString(fixture.target.resolve("artifact"), "contents");
            requireThat(fixture.run("push", "repo:saved", "repo:missing", "codex"), "push").isEqualTo(0);
            requireThat(new HashSet<>(fixture.registry.concurrencies), "pushDefault").
                isEqualTo(Set.of(String.valueOf(CargoCacheParts.DEFAULT_PUSH_CONCURRENCY)));
            fixture.registry.concurrencies.clear();
            Files.delete(fixture.target.resolve("artifact"));
            Files.deleteIfExists(fixture.target.resolve(CargoCacheParts.OWNERS));
            requireThat(fixture.run("pull", "repo:saved", "repo:saved", "bootstrap"), "pull").isEqualTo(0);
            requireThat(new HashSet<>(fixture.registry.concurrencies), "pullDefault").
                isEqualTo(Set.of(String.valueOf(CargoCacheParts.DEFAULT_CONCURRENCY)));
            requireThat(CargoCacheParts.DEFAULT_PUSH_CONCURRENCY, "pushDefault").
                isLessThan(CargoCacheParts.DEFAULT_CONCURRENCY);

            fixture.registry.concurrencies.clear();
            fixture.environment.put("CARGO_CACHE_CONCURRENCY", "7");
            Files.writeString(fixture.target.resolve("artifact"), "changed");
            requireThat(fixture.run("push", "repo:again", "repo:saved", "codex"), "push").isEqualTo(0);
            Files.delete(fixture.target.resolve("artifact"));
            Files.deleteIfExists(fixture.target.resolve(CargoCacheParts.OWNERS));
            requireThat(fixture.run("pull", "repo:again", "repo:again", "bootstrap"), "pull").isEqualTo(0);
            requireThat(new HashSet<>(fixture.registry.concurrencies), "overridden").isEqualTo(Set.of("7"));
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
        /** Captured diagnostics. */
        private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
        /** Borrowed diagnostic stream. */
        private final PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8);
        /** Free bytes that the transfer's disk reports. */
        private long free = 1L << 40;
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
         * Writes the outputs of a third-party package with a library, a build script and its run, a third-party
         * package whose crate name starts with {@code lib}, a workspace library and its test, a unit without a
         * fingerprint and a file outside every unit, with Cargo's fingerprints linking each unit to its package.
         *
         * @throws IOException if storage fails
         */
        private void writeUnits() throws IOException
        {
            Path profile = target.resolve("ci-test");
            Map<String, String> files = new LinkedHashMap<>();
            files.put("deps/libserde-0123456789abcdef.rlib", "serde");
            files.put("deps/serde-0123456789abcdef.d", "serde dependency info");
            files.put("build/serde-aaaaaaaaaaaaaaaa/build-script-build", "serde build script");
            files.put("build/serde-fedcba9876543210/output", "cargo:rerun-if-changed=build.rs");
            files.put("deps/liblibc-3333333333333333.rlib", "libc");
            files.put("deps/libc-3333333333333333.d", "libc dependency info");
            files.put("deps/libcodex_core-1111111111111111.rlib", "codex core");
            files.put("deps/codex_core-2222222222222222", "test binary");
            files.put("deps/liborphan-4444444444444444.rlib", "orphan");
            files.put("codex", "uplifted binary");
            for (Map.Entry<String, String> file : files.entrySet())
            {
                Path path = profile.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                Files.writeString(path, file.getValue());
            }
            // Package id hashes: serde's exceeds a signed 64-bit integer.
            String serde = "18446744073709551615";
            String libc = "34";
            String core = "51";
            fingerprint(profile, "serde-aaaaaaaaaaaaaaaa", "build-script-build-script-build", "a200000000000000");
            fingerprint(profile, "serde-fedcba9876543210", "run-build-script-build-script-build", "a300000000000000",
                "[" + serde + ",\"build_script_build\",false," + 0xa2 + "]");
            fingerprint(profile, "serde-0123456789abcdef", "lib-serde", "a100000000000000",
                "[" + serde + ",\"build_script_build\",false," + 0xa3 + "]");
            fingerprint(profile, "libc-3333333333333333", "lib-libc", "a400000000000000");
            fingerprint(profile, "codex-core-1111111111111111", "lib-codex_core", "a500000000000000",
                "[" + serde + ",\"serde\",false," + 0xa1 + "]", "[" + libc + ",\"libc\",false," + 0xa4 + "]");
            fingerprint(profile, "codex-core-2222222222222222", "test-lib-codex_core", "a600000000000000",
                "[" + core + ",\"codex_core\",false," + 0xa5 + "]");
            Files.writeString(target.resolve(".codex-native-abi"), "os=fixture\n");
        }
        /**
         * Writes one unit's fingerprint as Cargo does: its value in little-endian hexadecimal beside a JSON document
         * listing its dependencies.
         *
         * @param profile the profile directory
         * @param unit the unit's fingerprint directory name
         * @param kind the fingerprint's file name
         * @param value the fingerprint's value as Cargo writes it
         * @param dependencies each dependency's JSON array
         * @throws IOException if storage fails
         */
        private static void fingerprint(Path profile, String unit, String kind, String value, String... dependencies)
            throws IOException
        {
            Path directory = Files.createDirectories(profile.resolve(".fingerprint").resolve(unit));
            Files.writeString(directory.resolve(kind), value);
            Files.writeString(directory.resolve(kind + ".json"), "{\"rustc\":1,\"deps\":[" +
                String.join(",", dependencies) + "],\"local\":[]}");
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
            registry = new Registry(Files.createDirectory(root.resolve("registry")), scope.getJsonMapper());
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
            return run(registry, operation, reference, previous, step, options);
        }
        /**
         * Invokes the production operation through the given ORAS.
         *
         * @param oras executes each ORAS command
         * @param operation push or pull
         * @param reference publication or read reference
         * @param previous preceding snapshot
         * @param step current saving step
         * @param options further command options
         * @return original production status
         */
        private int run(CargoCacheParts.Oras oras, String operation, String reference, String previous, String step,
            String... options)
        {
            List<String> arguments = new ArrayList<>(List.of(operation, "repo", reference, previous,
                target.toString(), temporary.toString(), "--step", step));
            arguments.addAll(List.of(options));
            return CargoCacheParts.run(scope, arguments.toArray(String[]::new), environment, oras,
                directory -> free, out, err);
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

    /**
     * Answers the ORAS commands that the production helper issues, storing everything under one owned root: each
     * blob as {@code blob-<hex>}, each manifest as {@code manifest-<hex>} and each tag as a file of its name.
     */
    private static final class Registry implements CargoCacheParts.Oras
    {
        /** Owned storage root. */
        private final Path root;
        /** Borrowed manifest parser. */
        private final JsonMapper mapper;
        /** Status that every command returns instead of running, or zero. */
        private int failAll;
        /** Status that copies to the registry return instead of storing, or zero. */
        private int failBlobPush;
        /** Copies that the registry still refuses with a rate limit before it accepts them, whichever direction. */
        private int rateLimits;
        /** The {@code --concurrency} of each copy, in order. */
        private final List<String> concurrencies = new ArrayList<>();
        /** Copies to the registry. */
        private int uploads;
        /** Copies from the registry. */
        private int downloads;
        /** Observes the destination layout of each copy from the registry, or null. */
        private LayoutWatch watch;
        /**
         * Creates a registry over an owned root.
         *
         * @param root owned storage root
         * @param mapper borrowed manifest parser
         */
        private Registry(Path root, JsonMapper mapper)
        {
            this.root = root;
            this.mapper = mapper;
        }
        @Override public CargoCacheParts.Result run(List<String> arguments) throws IOException
        {
            if (failAll != 0) return new CargoCacheParts.Result(failAll, "", "unauthorized\n");
            String last = arguments.getLast();
            if (arguments.getFirst().equals("cp"))
            {
                concurrencies.add(arguments.get(arguments.indexOf("--concurrency") + 1));
                if (rateLimits > 0)
                {
                    --rateLimits;
                    return new CargoCacheParts.Result(1, "", RATE_LIMIT);
                }
                if (arguments.contains("--from-oci-layout")) return upload(arguments);
                return download(arguments);
            }
            switch (arguments.get(0) + " " + arguments.get(1))
            {
                case "manifest fetch" ->
                {
                    if (last.length() - last.lastIndexOf(':') - 1 > 128)
                        return new CargoCacheParts.Result(1, "", "Error: \"" + last + "\": invalid reference: " +
                            "invalid tag\n");
                    Path path = root.resolve(last.substring(last.lastIndexOf(':') + 1));
                    if (!Files.exists(path)) return new CargoCacheParts.Result(1, "", "MANIFEST_UNKNOWN\n");
                    String content = "{\"content\":" + Files.readString(path) + ",\"digest\":\"sha256:" +
                        hex(Files.readAllBytes(path)) + "\"}";
                    return new CargoCacheParts.Result(0, content, "");
                }
                case "manifest push" ->
                {
                    Path input = Path.of(arguments.get(3));
                    Files.copy(input, root.resolve("last-manifest"), StandardCopyOption.REPLACE_EXISTING);
                    Files.copy(input, root.resolve("manifest-" + hex(Files.readAllBytes(input))),
                        StandardCopyOption.REPLACE_EXISTING);
                    String reference = arguments.get(2);
                    for (String alias : reference.substring(reference.lastIndexOf(':') + 1).split(","))
                        Files.copy(input, root.resolve(alias), StandardCopyOption.REPLACE_EXISTING);
                    return new CargoCacheParts.Result(0, "published\n", "");
                }
                default -> throw new IOException("Unexpected ORAS command: " + arguments);
            }
        }

        /**
         * Copies a layout's tagged manifest to the registry by digest, uploading only the blobs the registry lacks.
         *
         * @param arguments {@code cp} arguments naming the source layout and the destination digest
         * @return the command's result, listing each blob as copied or existing
         * @throws IOException if storage fails
         */
        private CargoCacheParts.Result upload(List<String> arguments) throws IOException
        {
            ++uploads;
            String source = arguments.get(arguments.indexOf("--from-oci-layout") + 1);
            Path layout = Path.of(source.substring(0, source.lastIndexOf(':')));
            JsonNode index = mapper.readTree(Files.readString(layout.resolve("index.json")));
            String manifestHex = index.path("manifests").get(0).path("digest").asString().substring(7);
            byte[] manifest = Files.readAllBytes(layout.resolve("blobs/sha256/" + manifestHex));
            StringBuilder report = new StringBuilder();
            for (String digest : blobs(manifest))
            {
                Path stored = root.resolve("blob-" + digest);
                if (Files.exists(stored))
                {
                    report.append("Exists  ").append(digest, 0, 12).append(" blob\n");
                    continue;
                }
                if (failBlobPush != 0)
                    return new CargoCacheParts.Result(failBlobPush, "", "fixture blob failure\n");
                Files.copy(layout.resolve("blobs/sha256/" + digest), stored);
                report.append("Copied  ").append(digest, 0, 12).append(" blob\n");
            }
            Files.write(root.resolve("manifest-" + manifestHex), manifest);
            return new CargoCacheParts.Result(0, report.toString(), "");
        }

        /**
         * Copies a manifest from the registry into a layout, downloading only the blobs the layout lacks.
         *
         * @param arguments {@code cp} arguments naming the source digest and the destination layout
         * @return the command's result
         * @throws IOException if storage fails or the manifest is unknown
         */
        private CargoCacheParts.Result download(List<String> arguments) throws IOException
        {
            ++downloads;
            String source = arguments.get(arguments.indexOf("--to-oci-layout") - 1);
            String destination = arguments.get(arguments.indexOf("--to-oci-layout") + 1);
            Path blobs = Files.createDirectories(
                Path.of(destination.substring(0, destination.lastIndexOf(':'))).resolve("blobs/sha256"));
            String manifestHex = source.substring(source.lastIndexOf(':') + 1);
            byte[] manifest = Files.readAllBytes(root.resolve("manifest-" + manifestHex));
            // Like oras, copy nothing below a manifest that the destination already holds.
            if (Files.exists(blobs.resolve(manifestHex))) return new CargoCacheParts.Result(0, "", "");
            if (watch != null) watch.start(blobs);
            Set<String> earlier = new TreeSet<>();
            if (watch != null) earlier.addAll(watch.copies.keySet());
            List<String> digests = blobs(manifest);
            for (String digest : digests)
            {
                if (Files.exists(blobs.resolve(digest))) continue;
                Files.copy(root.resolve("blob-" + digest), blobs.resolve(digest));
                if (watch != null) watch.copied(digest);
            }
            Files.write(blobs.resolve(manifestHex), manifest);
            if (watch == null) return new CargoCacheParts.Result(0, "", "");
            watch.copied(manifestHex);
            if (watch.copies.keySet().containsAll(digests))
            {
                // This copy completes the pull's downloads; the layers downloaded earlier extract meanwhile.
                earlier.retainAll(digests.subList(1, digests.size()));
                watch.finish(blobs, earlier);
            }
            return new CargoCacheParts.Result(0, "", "");
        }

        /**
         * Lists a manifest's config and layer digests.
         *
         * @param manifest manifest bytes
         * @return hexadecimal digests
         */
        private List<String> blobs(byte[] manifest)
        {
            JsonNode document = mapper.readTree(manifest);
            List<String> digests = new ArrayList<>();
            digests.add(document.path("config").path("digest").asString().substring(7));
            for (JsonNode layer : document.path("layers")) digests.add(layer.path("digest").asString().substring(7));
            return digests;
        }

        /**
         * Hashes bytes with the registry's digest.
         *
         * @param bytes content
         * @return lowercase hexadecimal digest
         */
        private static String hex(byte[] bytes)
        {
            return HexFormat.of().formatHex(CargoCacheKeys.digest().digest(bytes));
        }
    }

    /**
     * Records the files that appear in a pull's layout from its first download until its last, telling the blobs that
     * a download copied from those that the pull created again after removing them. A recreated blob was missing for a
     * moment, during which a concurrent {@code oras cp} would have copied it again.
     */
    private static final class LayoutWatch implements AutoCloseable
    {
        /** Longest wait for the earlier batches to extract and for the file system to report the changes. */
        private static final Duration TIMEOUT = Duration.ofSeconds(30);
        /** File whose creation, reported after every earlier change, shows that all of them were reported. */
        private static final String SENTINEL = "sentinel";
        /** Times the registry copied each blob into the layout. */
        private final Map<String, Integer> copies = new HashMap<>();
        /** Times each file appeared in the layout. */
        private final Map<String, Integer> creations = new HashMap<>();
        /** Reports the layout's changes, or null before the first download. */
        private WatchService service;
        /** Whether every change up to the end of the last download was reported. */
        private boolean observed;

        /** Creates an idle watch. */
        private LayoutWatch()
        {
        }

        /**
         * Starts watching a pull's layout, if not already watching it.
         *
         * @param blobs the layout's blob directory
         * @throws IOException if the directory cannot be watched
         */
        private void start(Path blobs) throws IOException
        {
            if (service != null) return;
            service = blobs.getFileSystem().newWatchService();
            blobs.register(service, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE);
        }

        /**
         * Counts one copy of a blob into the layout.
         *
         * @param digest the blob's hexadecimal digest
         */
        private void copied(String digest)
        {
            copies.merge(digest, 1, Integer::sum);
        }

        /**
         * Waits until the given blobs are extracted, which leaves each one empty, records every change reported until
         * then and stops watching. Leaves {@link #observed} false if either does not happen within {@link #TIMEOUT}.
         *
         * @param blobs the layout's blob directory
         * @param extracted hexadecimal digests of the blobs that earlier downloads copied
         * @throws IOException if the layout cannot be read or written, or the wait is interrupted
         */
        private void finish(Path blobs, Set<String> extracted) throws IOException
        {
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (!emptied(blobs, extracted))
                if (!record(deadline)) return;
            Files.createFile(blobs.resolve(SENTINEL));
            Files.delete(blobs.resolve(SENTINEL));
            while (!creations.containsKey(SENTINEL))
                if (!record(deadline)) return;
            observed = true;
            close();
        }

        /**
         * Returns whether every given blob is empty.
         *
         * @param blobs the layout's blob directory
         * @param digests hexadecimal digests
         * @return false if any of them is missing or holds bytes
         * @throws IOException if a blob's size cannot be read
         */
        private static boolean emptied(Path blobs, Set<String> digests) throws IOException
        {
            for (String digest : digests)
            {
                try
                {
                    if (Files.size(blobs.resolve(digest)) != 0) return false;
                }
                catch (NoSuchFileException missing)
                {
                    return false;
                }
            }
            return true;
        }

        /**
         * Waits for the next reported changes and counts the files they create.
         *
         * @param deadline {@link System#nanoTime()} after which to stop waiting
         * @return false if no change was reported before the deadline
         * @throws IOException if the file system lost changes or the wait is interrupted
         */
        private boolean record(long deadline) throws IOException
        {
            WatchKey key;
            try
            {
                key = service.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while watching the pull's layout");
            }
            if (key == null) return false;
            for (WatchEvent<?> event : key.pollEvents())
            {
                if (event.kind() == OVERFLOW) throw new IOException("The file system lost the layout's changes");
                if (event.kind() == ENTRY_CREATE)
                    creations.merge(event.context().toString(), event.count(), Integer::sum);
            }
            key.reset();
            return true;
        }

        /**
         * Returns the blobs that appeared more often than the registry copied them.
         *
         * @return hexadecimal digests
         */
        private Set<String> recreated()
        {
            Set<String> recreated = new TreeSet<>();
            for (Map.Entry<String, Integer> creation : creations.entrySet())
            {
                String name = creation.getKey();
                if (!name.equals(SENTINEL) && creation.getValue() > copies.getOrDefault(name, 0))
                    recreated.add(name);
            }
            return recreated;
        }

        @Override public void close() throws IOException
        {
            if (service != null) service.close();
        }
    }
}
