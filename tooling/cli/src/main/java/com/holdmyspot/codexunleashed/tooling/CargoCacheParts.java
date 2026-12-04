package com.holdmyspot.codexunleashed.tooling;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.node.ObjectNode;

/**
 * Transfers build-step output groups through the authenticated inherited ORAS environment
 * and GNU tar; {@link CargoCacheKeys} names them.
 * <p>
 * Each package's compilation units (every unit's {@code deps} files, {@code build} directory and {@code .fingerprint}
 * directory, all named by the unit's metadata hash) form one group, so a rebuild changes only the groups of the
 * packages it rebuilt, and every other group is reused by signature without an upload. Cargo's fingerprints name each
 * unit's package. With {@code CARGO_CACHE_WORKSPACE_METADATA} naming the workspace's
 * {@code cargo metadata --no-deps} output, each workspace package forms a {@code ws-<package>} group and each
 * third-party package, told apart by version and source through Cargo's package id hash, a
 * {@code dep-<package>-<package id hash>} group; {@code --layer dependencies} publishes only the {@code dep-} groups
 * and the {@code native-abi} group, which holds the root {@code .codex-native-abi} record. Without it every package
 * forms a {@code pkg-} group named like a {@code dep-} group. Other paths, including the outputs of a unit that has
 * no fingerprint, keep their build-step group.
 * <p>
 * Blobs move through {@code oras cp}, between the registry and a local OCI image layout, with
 * {@code CARGO_CACHE_CONCURRENCY} blobs in flight (default {@value #DEFAULT_CONCURRENCY} for a pull and
 * {@value #DEFAULT_PUSH_CONCURRENCY} for a push). A push skips the blobs that the registry already holds; a pull skips
 * the groups that the output directory already holds unchanged, when its digest index makes them cheap to compare.
 * Every registry command runs through {@link RetryingOras}, so a rate limit or a server error is retried with backoff
 * before the transfer fails.
 * <p>
 * Neither direction holds every archive on disk at once. Both move blobs in batches that fit in half the free disk,
 * deleting each batch's archives before the next batch, and fail before writing any blob that the free disk cannot
 * hold.
 */
public final class CargoCacheParts
{
    /** Current multipart artifact format. */
    public static final String ARTIFACT = "application/vnd.codex-unleashed.cargo-target.v2";
    /** The longest tag a registry accepts. */
    private static final int MAXIMUM_TAG_LENGTH = 128;
    /** Compressed tar layer format. */
    private static final String LAYER = "application/vnd.codex-unleashed.cargo-target.tar+zstd";
    /** Durable target-relative ownership record. */
    public static final String OWNERS = ".codex-cache-groups.json";
    /** Target-relative index of earlier checkpoints' file digests, which is never collected. */
    public static final String DIGESTS = CargoOutputDigests.INDEX;
    /** Target-relative directory of archived part entry lists, which is never collected. */
    public static final String PART_ENTRIES = CargoOutputDigests.PART_ENTRIES;
    /** Ownership map field. */
    private static final String PATHS = "target_relative_owners";
    /** Layer annotation identifying the saving step. */
    private static final String GROUP = "io.holdmyspot.cargo.group";
    /** Layer annotation identifying exact content and metadata entries. */
    private static final String INPUTS = "io.holdmyspot.cargo.inputs";
    /** Supported release steps and imported/final/metadata ownership. */
    private static final Set<String> STEPS = Set.of(
        "bootstrap", "bwrap", "codex-responses-api-proxy", "codex-code-mode-host", "codex",
        "codex-app-server", "codex-windows-sandbox-setup", "codex-windows-sandbox-service",
        "codex-command-runner", "final", "metadata");
    /**
     * Group prefix of a third-party package's compilation units, followed by the package name and, when known, its
     * package id hash.
     */
    public static final String DEPENDENCY_GROUP = "dep-";
    /** Group prefix of a workspace package's compilation units, followed by the package name. */
    public static final String WORKSPACE_GROUP = "ws-";
    /**
     * Group of the native ABI record at the output directory's root, which a restore compares with the runner's own;
     * a dependency layer carries it beside the third-party groups.
     */
    public static final String NATIVE_ABI_GROUP = "native-abi";
    /**
     * Group prefix of a package's compilation units when the workspace's packages are unknown, followed by the package
     * name and, when known, its package id hash.
     */
    public static final String PACKAGE_GROUP = "pkg-";
    /** Blobs that one pull moves at once unless {@code CARGO_CACHE_CONCURRENCY} says otherwise. */
    public static final int DEFAULT_CONCURRENCY = 16;
    /**
     * Blobs that one push moves at once unless {@code CARGO_CACHE_CONCURRENCY} says otherwise. Uploading a blob takes
     * several registry requests (an existence check, an upload session and the data), where downloading one takes a
     * single redirect, and GHCR answers {@code toomanyrequests} above 2000 requests a minute (job 143712078267 under
     * sixteen uploads). Every release job pushes at about the same moment, so a push keeps fewer blobs in flight than a
     * pull; {@link RetryingOras} absorbs the refusals that remain.
     */
    public static final int DEFAULT_PUSH_CONCURRENCY = 4;
    /**
     * Most compressed bytes that a pull downloads before it extracts them; the disk holds at most two such batches
     * beside the restored outputs, one being extracted while the next downloads.
     */
    private static final long PULL_BATCH_BYTES = 1L << 30;
    /**
     * Most bytes of archives that a push holds on disk at once, estimated from their uncompressed inputs; each batch is
     * uploaded and deleted before the next is archived.
     */
    private static final long PUSH_BATCH_BYTES = 2L << 30;
    /** Most blobs that one batch moves. */
    private static final int BATCH_BLOBS = 512;
    /** A unit directory under {@code build} or {@code .fingerprint}: the package name and the unit's metadata hash. */
    private static final Pattern UNIT_DIRECTORY = Pattern.compile("([A-Za-z0-9_-]+)-([0-9a-f]{16})");
    /** A unit output file directly under {@code deps}: the crate name, the unit's metadata hash and any extension. */
    private static final Pattern UNIT_FILE = Pattern.compile("([A-Za-z0-9_-]+?)-([0-9a-f]{16})(\\.[A-Za-z0-9.]+)?");
    /** A fingerprint's value as Cargo writes it beside the fingerprint: a 64-bit hash in little-endian hexadecimal. */
    private static final Pattern FINGERPRINT_VALUE = Pattern.compile("[0-9a-f]{16}");
    /** A line of {@code oras cp} reporting a blob that the destination already held. */
    private static final Pattern EXISTING_BLOB = Pattern.compile("(?m)^Exists\\s+([0-9a-f]{12})\\s");
    /** Prevents construction. */
    private CargoCacheParts()
    {
    }

    /**
     * Validates the original helper interface and transfers groups without evaluating command strings in a shell.
     *
     * @param scope borrowed shared JSON values
     * @param arguments operation, repository, reference, previous reference, target, temporary,
     *     and optional reuse/step pairs
     * @param environment actual inherited environment, including authenticated ORAS launcher configuration
     * @param out borrowed progress output
     * @param err borrowed diagnostics
     * @return original subprocess status: three for missing, four for unsupported format, two for invalid CLI, or zero
     *     on success
     */
    public static int run(ToolingScope scope, String[] arguments, Map<String, String> environment,
        PrintStream out, PrintStream err)
    {
        List<String> launcher = new ArrayList<>();
        try
        {
            JsonNode command;
            try
            {
                command = scope.getJsonMapper().
                    readTree(environment.getOrDefault("CARGO_CACHE_ORAS_COMMAND", "[\"oras\"]"));
            }
            catch (tools.jackson.core.JacksonException invalid)
            {
                throw new IllegalArgumentException("Invalid ORAS command JSON", invalid);
            }
            if (!command.isArray() || command.isEmpty())
                throw new IllegalArgumentException("CARGO_CACHE_ORAS_COMMAND must be a nonempty JSON array of strings");
            for (JsonNode part : command)
            {
                if (!part.isString()) throw new IllegalArgumentException("ORAS command parts must be strings");
                launcher.add(part.asString());
            }
        }
        catch (IllegalArgumentException failure)
        {
            err.println(failure.getMessage());
            return 2;
        }
        return run(scope, arguments, environment,
            new RetryingOras(oras(launcher, environment), Thread::sleep, err),
            directory -> Files.getFileStore(directory).getUsableSpace(), out, err);
    }

    /**
     * Transfers groups through the given ORAS, ignoring {@code CARGO_CACHE_ORAS_COMMAND}. The caller owns retrying; the
     * launcher-backed overload wraps its ORAS in {@link RetryingOras}.
     *
     * @param scope borrowed shared JSON values
     * @param arguments operation, repository, reference, previous reference, target, temporary,
     *     and optional reuse/step pairs
     * @param environment inherited environment for tar and the saving-step default
     * @param oras executes one ORAS command
     * @param disk reports the free space that bounds each batch of archives on disk
     * @param out borrowed progress output
     * @param err borrowed diagnostics
     * @return zero on success, three for a missing reference, four for an unsupported format,
     *     two for invalid arguments, or the failed command's status; one when a blob cannot fit on the free disk
     */
    public static int run(ToolingScope scope, String[] arguments, Map<String, String> environment, Oras oras,
        DiskSpace disk, PrintStream out, PrintStream err)
    {
        if (arguments.length < 6 || (!arguments[0].equals("push") && !arguments[0].equals("pull")))
        {
            err.println("Expected push|pull repository reference previous-reference target temporary [--step STEP] " +
                "[--reuse-reference REF] [--layer all|dependencies]");
            return 2;
        }
        try
        {
            String step = environment.getOrDefault("CARGO_CACHE_STAGE", "bootstrap");
            List<String> reuse = new ArrayList<>();
            boolean dependenciesOnly = false;
            for (int i = 6; i < arguments.length; i += 2)
            {
                if (i + 1 == arguments.length) throw new IllegalArgumentException("Missing cache option value");
                if (arguments[i].equals("--step")) step = arguments[i + 1];
                else if (arguments[i].equals("--reuse-reference")) reuse.add(arguments[i + 1]);
                else if (arguments[i].equals("--layer") && Set.of("all", "dependencies").contains(arguments[i + 1]))
                    dependenciesOnly = arguments[i + 1].equals("dependencies");
                else throw new IllegalArgumentException("Unknown cache option: " + arguments[i]);
            }
            if (!STEPS.contains(step)) throw new IllegalArgumentException("Unsupported saving step: " + step);
            Path target = Path.of(arguments[4]).toAbsolutePath().normalize();
            Path temporary = Path.of(arguments[5]).toAbsolutePath().normalize();
            String tar = executable(environment, "gtar", "tar");
            if (arguments[0].equals("push"))
            {
                push(scope, oras, disk, tar, arguments[1], arguments[2], arguments[3], target, temporary, step,
                    reuse, dependenciesOnly, environment, out, err);
                return 0;
            }
            return pull(scope, oras, disk, tar, arguments[1], arguments[2], target, temporary, environment, out,
                err);
        }
        catch (CommandFailure failure)
        {
            if (!failure.diagnostic.isEmpty()) err.print(failure.diagnostic);
            return failure.status;
        }
        catch (IllegalArgumentException failure)
        {
            err.println(failure.getMessage());
            return 2;
        }
        catch (IOException | RuntimeException failure)
        {
            err.println(failure.getMessage());
            return 1;
        }
    }

    /**
     * Serializes Python-compatible ASCII JSON, retaining exact signature bytes and ownership-record spacing.
     *
     * @param scope borrowed configured ASCII mapper
     * @param value JSON-compatible document
     * @param spaced true for default comma/colon spaces, false for compact group signatures
     * @param sorted true for recursively sorted map keys
     * @return JSON with no trailing newline
     */
    static String json(ToolingScope scope, Object value, boolean spaced, boolean sorted)
    {
        ObjectWriter writer = scope.getArtifactJsonMapper().writer();
        writer = writer.without(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        if (sorted) value = sorted(value);
        if (spaced)
        {
            Separators separators = Separators.createDefaultInstance().
                withObjectNameValueSpacing(Separators.Spacing.AFTER).
                withObjectEntrySpacing(Separators.Spacing.AFTER).
                withArrayElementSpacing(Separators.Spacing.AFTER).
                withObjectEmptySeparator("").
                withArrayEmptySeparator("");
            writer = writer.with(new DefaultPrettyPrinter(separators).
                withObjectIndenter(DefaultPrettyPrinter.NopIndenter.instance()).
                withArrayIndenter(DefaultPrettyPrinter.NopIndenter.instance()));
        }
        return writer.writeValueAsString(value);
    }

    /**
     * Sorts mapping keys by Unicode code points, matching Python even for supplementary filenames.
     *
     * @param value JSON-compatible maps, lists, and scalars
     * @return recursively ordered maps retaining the original scalar values
     */
    private static Object sorted(Object value)
    {
        if (value instanceof Map<?, ?> map)
        {
            Map<String, Object> ordered = new TreeMap<>(CargoCacheParts::compareNames);
            for (Map.Entry<?, ?> entry : map.entrySet())
                ordered.put((String) entry.getKey(), sorted(entry.getValue()));
            return ordered;
        }
        if (value instanceof List<?> list) return list.stream().map(CargoCacheParts::sorted).toList();
        return value;
    }

    /**
     * Compares path names by code points rather than UTF-16 surrogate ordering.
     *
     * @param left first exact filename
     * @param right second exact filename
     * @return lexical Unicode code-point order
     */
    private static int compareNames(String left, String right)
    {
        int a = 0;
        int b = 0;
        while (a < left.length() && b < right.length())
        {
            int x = left.codePointAt(a);
            int y = right.codePointAt(b);
            if (x != y) return Integer.compare(x, y);
            a += Character.charCount(x);
            b += Character.charCount(y);
        }
        return Integer.compare(left.length() - a, right.length() - b);
    }

    /**
     * Describes all owned paths using the original level-by-level sorted traversal and exact metadata.
     *
     * @param scope borrowed serialization and timestamp services
     * @param target idle existing output directory
     * @param step saving step for previously unseen files
     * @return sorted groups of sorted content/metadata entries, with each package's compilation units in one
     *     {@code pkg-} group
     * @throws IOException if stored owners, path types or filesystem operations are invalid
     */
    public static Map<String, List<List<Object>>> collect(ToolingScope scope, Path target, String step)
        throws IOException
    {
        return collect(scope, target, step, null);
    }

    /**
     * Describes all owned paths using the original level-by-level sorted traversal and exact metadata, putting the
     * paths of each package's compilation units in one group.
     *
     * @param scope borrowed serialization and timestamp services
     * @param target idle existing output directory
     * @param step saving step for previously unseen files
     * @param workspace the names of the workspace's packages, which separate {@code ws-} from {@code dep-} groups, or
     *     null to put every package in a {@code pkg-} group
     * @return sorted groups of sorted content/metadata entries
     * @throws IOException if stored owners, path types or filesystem operations are invalid
     */
    public static Map<String, List<List<Object>>> collect(ToolingScope scope, Path target, String step,
        Set<String> workspace) throws IOException
    {
        Path ownership = target.resolve(OWNERS);
        Map<String, String> previous = new HashMap<>();
        if (Files.exists(ownership))
        {
            JsonNode stored = scope.getJsonMapper().readTree(Files.readString(ownership)).get(PATHS);
            if (stored == null || !stored.isObject()) throw new IOException("Invalid stored ownership map");
            for (Map.Entry<String, JsonNode> entry : stored.properties())
            {
                if (!entry.getValue().isString() || !STEPS.contains(entry.getValue().asString()))
                    throw new IOException("Invalid stored cache owner: " + entry.getKey());
                previous.put(entry.getKey(), entry.getValue().asString());
            }
        }
        CargoOutputDigests digests = new CargoOutputDigests(scope, target);
        Path index = target.resolve(DIGESTS);
        Path lists = target.resolve(PART_ENTRIES);
        List<Path> traversal = new ArrayList<>(); walk(target, traversal);
        List<Callable<Observation>> observations = new ArrayList<>(traversal.size());
        for (Path path : traversal)
        {
            if (path.equals(ownership) || path.equals(index) || path.startsWith(lists)) continue;
            observations.add(() ->
            {
                BasicFileAttributes status = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
                return new Observation(path, status, describe(scope, target, path, status, digests));
            });
        }
        // Hashing every output dominates a checkpoint, so read files on every processor; results keep traversal order.
        List<Observation> observed = completeAll(observations, Runtime.getRuntime().availableProcessors(),
            "cache output inspection");
        Map<String, List<Object>> entries = new TreeMap<>(CargoCacheParts::compareNames);
        Map<String, String> owners = new TreeMap<>(CargoCacheParts::compareNames);
        Map<Object, List<String>> hardlinks = new LinkedHashMap<>();
        digests.write(scope);
        for (Observation observation : observed)
        {
            Path path = observation.path();
            BasicFileAttributes status = observation.status();
            List<Object> entry = observation.entry();
            String relative = (String) entry.getFirst();
            boolean metadata = status.isDirectory() || path.getFileName().toString().endsWith(".d");
            for (Path component : target.relativize(path))
                metadata |= Set.of(".codex-source-inputs", "cargo-timings", ".rustc_info.json").
                    contains(component.toString());
            entries.put(relative, entry);
            if (metadata)
                owners.put(relative, "metadata");
            else
                owners.put(relative, previous.getOrDefault(relative, step));
            if (status.isRegularFile() && status.fileKey() != null)
                hardlinks.computeIfAbsent(status.fileKey(), ignored -> new ArrayList<>()).add(relative);
        }
        for (List<String> paths : hardlinks.values())
        {
            String owner = paths.stream().filter(previous::containsKey).map(previous::get).findFirst().
                orElse(owners.get(paths.getFirst()));
            for (String path : paths) owners.put(path, owner);
        }
        Map<String, CargoPackage> packages = packages(scope, target, entries.keySet());
        Map<String, String> units = new HashMap<>();
        for (String relative : entries.keySet())
        {
            CargoPackage owner = packages.get(unitHash(relative));
            // A unit without a fingerprint cannot be attributed to a package, so it stays in its build-step group.
            if (owner != null) units.put(relative, owner.group(workspace));
        }
        if (entries.containsKey(".codex-native-abi")) units.put(".codex-native-abi", NATIVE_ABI_GROUP);
        // GNU tar archives a hard link as a link only to a member of the same archive, so a linked set stays together.
        for (List<String> paths : hardlinks.values())
        {
            String unit = paths.stream().map(units::get).filter(java.util.Objects::nonNull).findFirst().orElse(null);
            if (unit != null) for (String path : paths) units.put(path, unit);
        }
        byte[] record = json(scope, Map.of(PATHS, owners), true, true).getBytes(StandardCharsets.UTF_8);
        if (!Files.exists(ownership) || !java.util.Arrays.equals(Files.readAllBytes(ownership), record))
        {
            try (OwnedDirectory scratch = new OwnedDirectory(target, ".cache-owners-"))
            {
                Path pending = scratch.path.resolve("owners.json"); Files.write(pending, record);
                Files.move(pending, ownership, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
        }
        BasicFileAttributes ownershipStatus = Files.readAttributes(ownership, BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        entries.put(OWNERS, describe(scope, target, ownership, ownershipStatus, null));
        owners.put(OWNERS, "metadata");
        Map<String, List<List<Object>>> groups = new TreeMap<>();
        for (Map.Entry<String, List<Object>> entry : entries.entrySet())
            groups.computeIfAbsent(units.getOrDefault(entry.getKey(), owners.get(entry.getKey())),
                ignored -> new ArrayList<>()).add(entry.getValue());
        return groups;
    }

    /**
     * Returns the metadata hash of the compilation unit that a path belongs to: the unit's {@code build} or
     * {@code .fingerprint} directory and everything below it, or one of its files directly under {@code deps}.
     *
     * @param relative a target-relative path with {@code /} separators
     * @return the unit's metadata hash, or null for a path outside every unit
     */
    private static String unitHash(String relative)
    {
        String[] components = relative.split("/");
        for (int i = 0; i + 1 < components.length; ++i)
        {
            Matcher unit;
            if (components[i].equals("build") || components[i].equals(".fingerprint"))
                unit = UNIT_DIRECTORY.matcher(components[i + 1]);
            else if (components[i].equals("deps") && i + 2 == components.length)
                unit = UNIT_FILE.matcher(components[i + 1]);
            else
                continue;
            if (unit.matches()) return unit.group(2);
        }
        return null;
    }

    /**
     * Identifies the package of each compilation unit that has a fingerprint directory.
     * <p>
     * Cargo names a unit's fingerprint directory {@code <package>-<metadata hash>}. Beside each {@code <kind>.json}
     * fingerprint it writes a {@code <kind>} file holding the fingerprint's value in little-endian hexadecimal, and
     * each fingerprint lists its dependencies as {@code [package id hash, crate name, public, fingerprint value]}. A
     * unit's package id hash, which Cargo derives from the package's name, version and source, is therefore read from
     * any fingerprint that depends on it; a unit that nothing depends on, such as a test binary, has none.
     *
     * @param scope borrowed JSON parser
     * @param target the output directory
     * @param relatives the output directory's target-relative paths
     * @return each unit's metadata hash mapped to its package
     * @throws IOException if a fingerprint file cannot be read
     */
    private static Map<String, CargoPackage> packages(ToolingScope scope, Path target, Set<String> relatives)
        throws IOException
    {
        Map<String, String> names = new HashMap<>();
        Map<Long, String> unitOfFingerprint = new HashMap<>();
        Map<Long, Long> packageOfFingerprint = new HashMap<>();
        for (String relative : relatives)
        {
            String[] components = relative.split("/");
            int last = components.length - 1;
            int directory = last;
            while (directory >= 0 && !components[directory].equals(".fingerprint")) --directory;
            if (directory < 0 || directory == last) continue;
            Matcher unit = UNIT_DIRECTORY.matcher(components[directory + 1]);
            if (!unit.matches()) continue;
            names.put(unit.group(2), unit.group(1));
            if (directory + 2 != last || !components[last].endsWith(".json")) continue;
            String value = relative.substring(0, relative.length() - ".json".length());
            if (!relatives.contains(value)) continue;
            String text = Files.readString(target.resolve(value), StandardCharsets.ISO_8859_1).strip();
            if (!FINGERPRINT_VALUE.matcher(text).matches()) continue;
            unitOfFingerprint.put(Long.reverseBytes(Long.parseUnsignedLong(text, 16)), unit.group(2));
            JsonNode fingerprint;
            try
            {
                fingerprint = scope.getJsonMapper().readTree(Files.readString(target.resolve(relative)));
            }
            catch (tools.jackson.core.JacksonException unreadable)
            {
                // A fingerprint of a format that this helper does not know only leaves its dependencies unidentified.
                continue;
            }
            for (JsonNode dependency : fingerprint.path("deps"))
                if (dependency.path(0).isIntegralNumber() && dependency.path(3).isIntegralNumber())
                    packageOfFingerprint.put(dependency.path(3).bigIntegerValue().longValue(),
                        dependency.path(0).bigIntegerValue().longValue());
        }
        Map<String, String> ids = new HashMap<>();
        for (Map.Entry<Long, Long> dependency : packageOfFingerprint.entrySet())
        {
            String hash = unitOfFingerprint.get(dependency.getKey());
            if (hash != null) ids.put(hash, String.format(java.util.Locale.ROOT, "%016x", dependency.getValue()));
        }
        Map<String, CargoPackage> packages = new HashMap<>();
        for (Map.Entry<String, String> unit : names.entrySet())
            packages.put(unit.getKey(), new CargoPackage(unit.getValue(), ids.get(unit.getKey())));
        return packages;
    }

    /**
     * Reads the package names from the workspace metadata that {@code CARGO_CACHE_WORKSPACE_METADATA} names.
     *
     * @param scope borrowed JSON parser
     * @param environment inherited environment
     * @return the workspace's package names, or null when the variable is unset or empty
     * @throws IOException if the metadata cannot be read or has no packages
     */
    private static Set<String> workspaceNames(ToolingScope scope, Map<String, String> environment) throws IOException
    {
        String metadata = environment.getOrDefault("CARGO_CACHE_WORKSPACE_METADATA", "");
        if (metadata.isEmpty()) return null;
        JsonNode packages = scope.getJsonMapper().readTree(Files.readString(Path.of(metadata))).path("packages");
        if (!packages.isArray() || packages.isEmpty())
            throw new IOException("Workspace metadata lists no packages: " + metadata);
        Set<String> names = new HashSet<>();
        for (JsonNode workspacePackage : packages) names.add(workspacePackage.path("name").asString());
        return names;
    }

    /**
     * Visits one directory's sorted entries before its sorted real subdirectories, never following directory symlinks.
     *
     * @param directory current owned directory
     * @param result original traversal order
     * @throws IOException if enumeration fails
     */
    private static void walk(Path directory, List<Path> result) throws IOException
    {
        List<Path> children;
        try (Stream<Path> stream = Files.list(directory))
        {
            children = stream.sorted((left, right) ->
                compareNames(left.getFileName().toString(), right.getFileName().toString())).toList();
        }
        result.addAll(children);
        for (Path child : children)
            if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))
                walk(child, result);
    }

    /**
     * Reads lstat-like identity without following symlinks and rejects special files before tar can see them.
     *
     * @param scope borrowed exact timestamp services
     * @param target owning root
     * @param path owned child
     * @param attributes no-follow filesystem observation
     * @param digests checkpoint digest index that may reuse an unchanged file's digest, or null to hash every file
     * @return relative path, original mode, exact epoch nanoseconds, size and digest/link/directory content
     * @throws IOException if a special file or unavailable exact metadata is encountered
     */
    private static List<Object> describe(ToolingScope scope, Path target, Path path, BasicFileAttributes attributes,
        CargoOutputDigests digests) throws IOException
    {
        String relative = target.relativize(path).toString().replace(path.getFileSystem().getSeparator(), "/");
        Instant modified = SourceInputTimes.lastModified(scope, path, LinkOption.NOFOLLOW_LINKS);
        Object content;
        if (attributes.isRegularFile())
        {
            if (digests == null)
                content = CargoOutputDigests.hash(path);
            else
                content = digests.digest(path, relative, attributes, modified);
        }
        else if (attributes.isSymbolicLink())
        {
            // Record link targets with "/" so an entry has one identity on every platform.
            content = Files.readSymbolicLink(path).toString().replace(path.getFileSystem().getSeparator(), "/");
        }
        else if (attributes.isDirectory()) content = "directory";
        else throw new IOException("Unsupported cache output type: " + relative);
        int mode;
        if (path.getFileSystem().supportedFileAttributeViews().contains("unix"))
            mode = ((Number) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS)).intValue();
        else
        {
            DosFileAttributes dos = Files.readAttributes(path, DosFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            int permissions;
            if (dos.isReadOnly())
                permissions = 0444;
            else
                permissions = 0666;
            String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
            if (attributes.isDirectory() || name.matches(".*\\.(exe|bat|cmd|com)$")) permissions |= 0111;
            int type;
            if (attributes.isSymbolicLink())
                type = 0120000;
            else if (attributes.isDirectory())
                type = 0040000;
            else
                type = 0100000;
            mode = type | permissions;
        }
        long size;
        if (attributes.isRegularFile())
            size = attributes.size();
        else
            size = 0L;
        return List.of(relative, mode, SourceInputTimes.nanos(modified), size, content);
    }

    /**
     * Archives the groups that no earlier manifest holds and uploads them through {@code oras cp} in batches that fit
     * on the free disk, deleting each batch's archives before archiving the next, then publishes aliases only after
     * every required blob succeeds.
     *
     * @param scope borrowed JSON services
     * @param command executes one ORAS command
     * @param disk reports the free space that bounds each batch
     * @param tar resolved GNU tar executable
     * @param repository blob repository
     * @param reference publication aliases
     * @param previous original previous reference
     * @param target idle existing output tree
     * @param temporary owned scratch parent
     * @param step current saving step
     * @param reuse additional compatible references
     * @param dependenciesOnly true to publish only the third-party unit groups
     * @param environment inherited authenticated environment
     * @param out progress output
     * @param err subprocess diagnostics
     * @throws IOException if any collection, upload or publication fails, or a group's archive cannot fit on the free
     *     disk
     */
    private static void push(ToolingScope scope, Oras command, DiskSpace disk, String tar, String repository,
        String reference, String previous, Path target, Path temporary, String step, List<String> reuse,
        boolean dependenciesOnly, Map<String, String> environment, PrintStream out, PrintStream err) throws IOException
    {
        long started = System.nanoTime();
        int concurrency = concurrency(environment, DEFAULT_PUSH_CONCURRENCY);
        Set<String> workspace = workspaceNames(scope, environment);
        if (dependenciesOnly && workspace == null)
            throw new IllegalArgumentException("A dependency layer needs CARGO_CACHE_WORKSPACE_METADATA");
        if (!Files.isDirectory(target)) throw new IOException("Cargo output directory does not exist: " + target);
        Map<String, JsonNode> reusable = new HashMap<>();
        Set<String> candidates = new java.util.LinkedHashSet<>();
        for (String prior : Stream.concat(Stream.of(previous), reuse.stream()).toList())
        {
            String verified;
            if (prior.endsWith("-partial"))
                verified = prior.substring(0, prior.length() - 8);
            else
                verified = prior;
            candidates.add(verified + "-partial"); candidates.add(verified);
        }
        for (String candidate : candidates)
        {
            // A registry refuses a tag of more than 128 characters, so no entry exists under one, and ORAS reports it
            // as an invalid reference rather than a missing one. The partial variant of a long verified tag is such a
            // tag; skipping it keeps the layer's verified save from failing on a candidate that cannot exist.
            if (candidate.length() - candidate.lastIndexOf(':') - 1 > MAXIMUM_TAG_LENGTH)
                continue;
            Manifest fetched = fetch(scope, command, candidate);
            if (fetched != null && ARTIFACT.equals(fetched.content.path("artifactType").asString()))
                for (JsonNode layer : fetched.content.path("layers"))
                    reusable.put(layer.path("annotations").path(GROUP).asString() + ":" +
                        layer.path("annotations").path(INPUTS).asString(), layer);
        }
        Map<String, List<List<Object>>> groups = collect(scope, target, step, workspace);
        if (dependenciesOnly)
            groups.keySet().removeIf(group -> !group.startsWith(DEPENDENCY_GROUP) && !group.equals(NATIVE_ABI_GROUP));
        List<String> names = new ArrayList<>(groups.keySet());
        JsonNode[] layers = new JsonNode[names.size()];
        List<Integer> pending = new ArrayList<>();
        List<Long> estimates = new ArrayList<>();
        Map<Integer, byte[]> pendingEntries = new HashMap<>();
        Map<Integer, String> pendingSignatures = new HashMap<>();
        int skipped = 0;
        for (int i = 0; i < names.size(); ++i)
        {
            List<List<Object>> entries = groups.get(names.get(i));
            byte[] list = json(scope, entries, false, false).getBytes(StandardCharsets.UTF_8);
            String signature = HexFormat.of().formatHex(CargoCacheKeys.digest().digest(list));
            JsonNode retained = reusable.get(names.get(i) + ":" + signature);
            if (retained != null)
            {
                layers[i] = retained;
                ++skipped;
                continue;
            }
            pending.add(i);
            pendingEntries.put(i, list);
            pendingSignatures.put(i, signature);
            estimates.add(archiveBound(entries, list.length));
        }
        Path lists = target.resolve(PART_ENTRIES);
        long transferred = 0;
        try (OwnedDirectory scratch = new OwnedDirectory(temporary, "cargo-push-"))
        {
            OciLayout layout = new OciLayout(scratch.path.resolve("layout"));
            byte[] config = "{}".getBytes(StandardCharsets.UTF_8);
            Map<String, Object> configDescriptor = new LinkedHashMap<>();
            configDescriptor.put("mediaType", "application/vnd.oci.empty.v1+json");
            configDescriptor.put("digest", layout.add(config));
            configDescriptor.put("size", config.length);
            requireSpace(disk, temporary, estimates, "push");
            byte[] manifest = null;
            String manifestDigest = null;
            Files.createDirectories(lists);
            try
            {
                for (int start = 0; start < pending.size(); )
                {
                    int end = batchEnd(disk, temporary, estimates, start, PUSH_BATCH_BYTES, "push");
                    List<Integer> batch = pending.subList(start, end);
                    List<Callable<Void>> tasks = new ArrayList<>();
                    for (int index : batch) tasks.add(() ->
                    {
                        layers[index] = archive(scope, tar, target, temporary, layout, names.get(index),
                            groups.get(names.get(index)), pendingEntries.get(index), pendingSignatures.get(index),
                            environment, err);
                        return null;
                    });
                    // Compression dominates archiving, so archive on every processor.
                    completeAll(tasks, Runtime.getRuntime().availableProcessors(), "cache archiving");
                    List<JsonNode> batchLayers = batch.stream().map(index -> layers[index]).toList();
                    boolean last = end == pending.size();
                    byte[] copied;
                    if (last)
                    {
                        manifest = manifest(scope, configDescriptor, List.of(layers));
                        copied = manifest;
                    }
                    else
                    {
                        // An earlier batch travels under a manifest of its own, since a registry accepts a manifest
                        // only after its blobs; the retention workflow deletes such untagged manifests.
                        copied = manifest(scope, configDescriptor, batchLayers);
                    }
                    String copiedDigest = layout.add(copied);
                    if (last) manifestDigest = copiedDigest;
                    layout.tag(copiedDigest, copied.length);
                    // Untagged until the aliases below; oras copies only the blobs the registry lacks, and the blobs
                    // of earlier batches, already uploaded, need not stay in the layout.
                    Set<String> existing = existingBlobs(orasResult(command, err, "cp", "--concurrency",
                        String.valueOf(concurrency), "--from-oci-layout", layout.root + ":" + OciLayout.TAG,
                        repository + "@" + copiedDigest));
                    for (JsonNode layer : batchLayers)
                    {
                        String digest = layer.path("digest").asString();
                        if (existing.contains(digest.substring(digest.indexOf(':') + 1, digest.indexOf(':') + 13)))
                            ++skipped;
                        else
                            transferred += layer.path("size").longValue();
                        layout.remove(digest);
                    }
                    start = end;
                }
            }
            finally
            {
                try (Stream<Path> paths = Files.walk(lists))
                {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                }
            }
            if (manifest == null)
            {
                manifest = manifest(scope, configDescriptor, List.of(layers));
                manifestDigest = layout.add(manifest);
            }
            // GHCR can answer not found for a tag just pushed, so every alias is published from the local manifest.
            Path manifestFile = scratch.path.resolve("manifest.json");
            Files.write(manifestFile, manifest);
            out.print(oras(command, err, "manifest", "push", reference, manifestFile.toString()));
            long bytes = 0;
            for (JsonNode layer : layers) bytes += layer.path("size").longValue();
            out.println(summary("push", layers.length, bytes, transferred, skipped, started));
        }
    }

    /**
     * Archives one group into the layout.
     *
     * @param scope borrowed JSON services
     * @param tar resolved GNU tar executable
     * @param target idle existing output tree
     * @param temporary owned scratch parent
     * @param layout the layout that receives the archive
     * @param group the group's name
     * @param entries the group's entries
     * @param list the group's serialized entry list
     * @param signature the digest of {@code list}
     * @param environment inherited environment for tar
     * @param err subprocess diagnostics
     * @return the archive's layer descriptor
     * @throws IOException if archiving fails
     */
    private static JsonNode archive(ToolingScope scope, String tar, Path target, Path temporary, OciLayout layout,
        String group, List<List<Object>> entries, byte[] list, String signature, Map<String, String> environment,
        PrintStream err) throws IOException
    {
        try (OwnedDirectory part = new OwnedDirectory(temporary, "cargo-part-"))
        {
            // Archive the part's entry list, digests included, so a restore can index the files without hashing.
            String listPath = PART_ENTRIES + "/" + group + ".json";
            Files.write(target.resolve(listPath), list);
            Path paths = part.path.resolve("paths");
            StringBuilder names = new StringBuilder();
            for (List<Object> entry : entries) names.append(entry.getFirst()).append('\0');
            names.append(listPath).append('\0');
            Files.writeString(paths, names, StandardCharsets.UTF_8);
            Path archive = part.path.resolve("part.tar.zst");
            checked(List.of(tar, "--format=pax", "--zstd", "--no-recursion", "--null", "-T", paths.toString(), "-cf",
                "-"), target, environment, null, archive, err);
            ObjectNode layer = scope.getJsonMapper().createObjectNode();
            layer.put("mediaType", LAYER);
            layer.put("digest", layout.add(archive));
            layer.put("size", Files.size(layout.blob(layer.path("digest").asString())));
            layer.set("annotations", scope.getJsonMapper().valueToTree(Map.of(GROUP, group, INPUTS, signature)));
            return layer;
        }
    }

    /**
     * Serializes a cache manifest.
     *
     * @param scope borrowed JSON services
     * @param config the config blob's descriptor
     * @param layers the layer descriptors, in order
     * @return the manifest's bytes
     */
    private static byte[] manifest(ToolingScope scope, Map<String, Object> config, List<JsonNode> layers)
    {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("schemaVersion", 2);
        document.put("mediaType", "application/vnd.oci.image.manifest.v1+json");
        document.put("artifactType", ARTIFACT);
        document.put("config", config);
        document.put("layers", layers);
        return json(scope, document, true, false).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Bounds the size of a group's archive: its file bytes with a margin for incompressible content, plus tar headers.
     *
     * @param entries the group's entries
     * @param listBytes the size of its archived entry list
     * @return an upper bound of the archive's size
     */
    private static long archiveBound(List<List<Object>> entries, long listBytes)
    {
        long bound = listBytes + 65_536;
        for (List<Object> entry : entries) bound += ((Number) entry.get(3)).longValue() * 65 / 64 + 2048;
        return bound;
    }

    /**
     * Fails before a transfer starts if one of its blobs cannot fit on the free disk at all.
     *
     * @param disk reports free space
     * @param directory the directory that holds the transfer's archives
     * @param sizes each blob's size or size bound
     * @param operation push or pull
     * @throws IOException if the free space cannot be read or the largest blob exceeds it
     */
    private static void requireSpace(DiskSpace disk, Path directory, List<Long> sizes, String operation)
        throws IOException
    {
        long largest = 0;
        for (long size : sizes) largest = Math.max(largest, size);
        if (largest > 0) requireSpace(disk.usable(directory), directory, largest, operation);
    }

    /**
     * Fails if a blob cannot fit on the free disk.
     *
     * @param usable the free bytes
     * @param directory the directory that holds the transfer's archives
     * @param needed the blob's size or size bound
     * @param operation push or pull
     * @throws IOException if {@code needed} exceeds {@code usable}
     */
    private static void requireSpace(long usable, Path directory, long needed, String operation) throws IOException
    {
        if (needed > usable)
            throw new IOException("::error::The cache " + operation + " needs " + needed + " bytes free in " +
                directory + " for one blob, but only " + usable + " bytes are free.");
    }

    /**
     * Chooses the next batch: up to {@value #BATCH_BLOBS} blobs that fit in the smaller of a limit and half the free
     * disk, and always at least one blob.
     *
     * @param disk reports free space
     * @param directory the directory that holds the transfer's archives
     * @param sizes each pending blob's size or size bound
     * @param start the batch's first index in {@code sizes}
     * @param limit most bytes in one batch
     * @param operation push or pull
     * @return the index after the batch's last blob
     * @throws IOException if the free space cannot be read or the first blob exceeds it
     */
    private static int batchEnd(DiskSpace disk, Path directory, List<Long> sizes, int start, long limit,
        String operation) throws IOException
    {
        long usable = disk.usable(directory);
        long total = sizes.get(start);
        requireSpace(usable, directory, total, operation);
        // Half the free disk leaves room for what else writes during the transfer, such as an extraction.
        long budget = Math.min(limit, usable / 2);
        int end = start + 1;
        while (end < sizes.size() && end - start < BATCH_BLOBS && total + sizes.get(end) <= budget)
            total += sizes.get(end++);
        return end;
    }

    /**
     * Reads the number of blobs that one transfer moves at once.
     *
     * @param environment inherited environment, whose {@code CARGO_CACHE_CONCURRENCY} may override the default
     * @param defaultConcurrency the count when the environment names none: {@link #DEFAULT_CONCURRENCY} or
     *     {@link #DEFAULT_PUSH_CONCURRENCY}
     * @return a positive blob count
     * @throws IllegalArgumentException if {@code CARGO_CACHE_CONCURRENCY} is set but is not a positive integer
     */
    private static int concurrency(Map<String, String> environment, int defaultConcurrency)
    {
        String value = environment.getOrDefault("CARGO_CACHE_CONCURRENCY", "");
        if (value.isEmpty()) return defaultConcurrency;
        if (!value.matches("[1-9][0-9]{0,3}"))
            throw new IllegalArgumentException("CARGO_CACHE_CONCURRENCY must be a positive integer: " + value);
        return Integer.parseInt(value);
    }

    /**
     * Returns the short digests of the blobs that an {@code oras cp} found already present at its destination.
     *
     * @param copied the command's result
     * @return the first twelve hexadecimal digits of each such blob's digest
     */
    private static Set<String> existingBlobs(Result copied)
    {
        Set<String> existing = new HashSet<>();
        Matcher line = EXISTING_BLOB.matcher(copied.output);
        while (line.find()) existing.add(line.group(1));
        return existing;
    }

    /**
     * Formats the line that every save and restore logs.
     *
     * @param operation push or pull
     * @param blobs the manifest's blob count
     * @param bytes the manifest's total blob bytes
     * @param transferred the blob bytes this transfer moved
     * @param skipped the blobs this transfer did not move: on a push, those the registry already held; on a pull,
     *     those the output directory already held
     * @param started {@link System#nanoTime()} when the transfer began
     * @return the summary line
     */
    private static String summary(String operation, int blobs, long bytes, long transferred, int skipped,
        long started)
    {
        return String.format(java.util.Locale.ROOT,
            "cache_transfer operation=%s blobs=%d bytes=%d transferred_bytes=%d skipped_blobs=%d seconds=%.1f",
            operation, blobs, bytes, transferred, skipped, (System.nanoTime() - started) / 1e9);
    }

    /**
     * Runs independent tasks on a bounded pool and waits for all of them.
     *
     * @param <T> task result type
     * @param tasks tasks in result order
     * @param threads maximum concurrently running tasks
     * @param operation operation name for interruption and checked-failure diagnostics
     * @return each task's result, in the order of {@code tasks}
     * @throws IOException if the wait is interrupted or a task fails; a task's own {@link IOException} or
     *     {@link RuntimeException} propagates unchanged
     */
    private static <T> List<T> completeAll(List<Callable<T>> tasks, int threads, String operation) throws IOException
    {
        List<T> results = new ArrayList<>(tasks.size());
        try (ExecutorService workers = Executors.newFixedThreadPool(threads))
        {
            for (Future<T> future : workers.invokeAll(tasks)) results.add(future.get());
        }
        catch (InterruptedException failure)
        {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted " + operation, failure);
        }
        catch (ExecutionException failure)
        {
            if (failure.getCause() instanceof IOException original) throw original;
            if (failure.getCause() instanceof RuntimeException original) throw original;
            throw new IOException("Failed " + operation, failure.getCause());
        }
        return results;
    }

    /**
     * Downloads layers in batches that fit on the free disk through {@code oras cp} and extracts each batch while the
     * next one downloads, deleting each archive once extracted, preserving unrelated existing target files and skipping
     * the groups that the target already holds unchanged.
     *
     * @param scope borrowed JSON services
     * @param command executes one ORAS command
     * @param disk reports the free space that bounds each batch
     * @param tar resolved GNU tar
     * @param repository blob repository
     * @param reference selected artifact
     * @param target output tree
     * @param temporary owned scratch parent
     * @param environment inherited authentication
     * @param out borrowed progress
     * @param err borrowed diagnostics
     * @return zero for restored, three for missing, four for unsupported artifact format
     * @throws IOException if download, parse or extraction fails, or a blob cannot fit on the free disk
     */
    private static int pull(ToolingScope scope, Oras command, DiskSpace disk, String tar, String repository,
        String reference, Path target, Path temporary, Map<String, String> environment, PrintStream out,
        PrintStream err) throws IOException
    {
        long started = System.nanoTime();
        int concurrency = concurrency(environment, DEFAULT_CONCURRENCY);
        Manifest manifest = fetch(scope, command, reference);
        if (manifest == null) return 3;
        if (!Set.of(ARTIFACT, "application/vnd.codex-unleashed.cargo-target.v1").
            contains(manifest.content.path("artifactType").asString()))
            return 4;
        Files.createDirectories(target);
        Set<String> present = presentSignatures(scope, target);
        Map<String, String> signatures = new HashMap<>();
        Map<String, JsonNode> wanted = new LinkedHashMap<>();
        JsonNode directories = null;
        long bytes = 0;
        int skipped = 0;
        for (JsonNode layer : manifest.content.path("layers"))
        {
            bytes += layer.path("size").longValue();
            String group = layer.path("annotations").path(GROUP).asString();
            String signature = layer.path("annotations").path(INPUTS).asString();
            if (STEPS.contains(group) || group.startsWith(DEPENDENCY_GROUP) || group.startsWith(WORKSPACE_GROUP) ||
                group.startsWith(PACKAGE_GROUP) || group.equals(NATIVE_ABI_GROUP))
                signatures.put(group, signature);
            if (present.contains(signature))
            {
                ++skipped;
                continue;
            }
            // The metadata group holds the shared directories, so it extracts last: creating files in a directory
            // would otherwise change its restored time.
            if (group.equals("metadata"))
                directories = layer;
            else
                wanted.put(layer.path("digest").asString(), layer);
        }
        List<JsonNode> ordered = new ArrayList<>(wanted.values());
        List<Long> sizes = new ArrayList<>();
        for (JsonNode layer : ordered) sizes.add(layer.path("size").longValue());
        if (directories != null) sizes.add(directories.path("size").longValue());
        requireSpace(disk, temporary, sizes, "pull");
        long transferred = 0;
        try (OwnedDirectory scratch = new OwnedDirectory(temporary, "cargo-pull-");
            ExecutorService extractor = Executors.newSingleThreadExecutor())
        {
            OciLayout layout = new OciLayout(scratch.path.resolve("layout"));
            // oras copies only the blobs its destination lacks, so every blob outside the batch being downloaded
            // stands in the layout as an empty placeholder.
            for (JsonNode layer : manifest.content.path("layers")) layout.placeholder(layer.path("digest").asString());
            Future<Void> extraction = null;
            for (int start = 0; start <= ordered.size(); )
            {
                List<JsonNode> batch;
                if (start < ordered.size())
                {
                    int end = batchEnd(disk, temporary, sizes.subList(0, ordered.size()), start, PULL_BATCH_BYTES,
                        "pull");
                    batch = ordered.subList(start, end);
                    start = end;
                }
                else
                {
                    // After the other batches, the metadata group forms a batch of its own.
                    ++start;
                    if (directories == null) continue;
                    requireSpace(disk.usable(temporary), temporary, directories.path("size").longValue(), "pull");
                    batch = List.of(directories);
                }
                for (JsonNode layer : batch) layout.remove(layer.path("digest").asString());
                // oras copies nothing below a manifest that its destination holds, so each batch copies it again.
                layout.remove(manifest.digest);
                download(command, err, concurrency, repository + "@" + manifest.digest, layout);
                for (JsonNode layer : batch)
                {
                    if (Files.size(layout.blob(layer.path("digest").asString())) != layer.path("size").longValue())
                        throw new IOException("Downloaded cache blob has the wrong size: " + layer.path("digest"));
                    transferred += layer.path("size").longValue();
                }
                // Batches extract in order, one while the next downloads, so the metadata batch extracts last.
                await(extraction, "cache extraction");
                extraction = extractor.submit(() ->
                {
                    List<Callable<Void>> extractions = new ArrayList<>();
                    for (JsonNode layer : batch) extractions.add(() ->
                    {
                        String digest = layer.path("digest").asString();
                        checked(List.of(tar, "--zstd", "-xf", "-"), target, environment, layout.blob(digest), null, err);
                        // An extracted blob keeps only its placeholder, so the disk holds few archives at once.
                        layout.placeholder(digest);
                        return null;
                    });
                    // Groups hold disjoint paths, so a batch extracts on every processor.
                    completeAll(extractions, Runtime.getRuntime().availableProcessors(), "cache extraction");
                    return null;
                });
            }
            await(extraction, "cache extraction");
        }
        new CargoOutputDigests(scope, target).restore(scope, target, signatures);
        if (!Files.exists(target.resolve(OWNERS))) collect(scope, target, "bootstrap");
        out.println("cache_result=hit digest=" + manifest.digest);
        out.println(summary("pull", manifest.content.path("layers").size(), bytes, transferred, skipped, started));
        return 0;
    }

    /**
     * Returns the signatures of the groups that the output directory already holds, which a pull need not download.
     * <p>
     * Only a directory with a digest index is compared: its index spares rehashing the files that a restore or
     * checkpoint already hashed, so the comparison costs little beside a download. An empty directory, such as a fresh
     * restore's, has none.
     *
     * @param scope borrowed JSON and timestamp services
     * @param target output directory
     * @return each present group's signature, the digest of its exact entry list
     * @throws IOException if the directory's index or ownership record is invalid or cannot be read
     */
    private static Set<String> presentSignatures(ToolingScope scope, Path target) throws IOException
    {
        if (!Files.exists(target.resolve(DIGESTS), LinkOption.NOFOLLOW_LINKS)) return Set.of();
        Set<String> present = new HashSet<>();
        for (List<List<Object>> entries : collect(scope, target, "bootstrap").values())
        {
            byte[] list = json(scope, entries, false, false).getBytes(StandardCharsets.UTF_8);
            present.add(HexFormat.of().formatHex(CargoCacheKeys.digest().digest(list)));
        }
        return present;
    }

    /**
     * Copies a manifest's missing blobs into the layout; the retries of a failed copy, each of which copies only what
     * is still missing, belong to the ORAS that {@link #run(ToolingScope, String[], Map, PrintStream, PrintStream)}
     * wraps in {@link RetryingOras}.
     *
     * @param command executes one ORAS command
     * @param err borrowed diagnostics
     * @param concurrency blobs in flight
     * @param source the manifest's digest reference
     * @param layout destination layout
     * @throws IOException if the copy fails
     */
    private static void download(Oras command, PrintStream err, int concurrency, String source, OciLayout layout)
        throws IOException
    {
        // GHCR occasionally resets a blob stream mid-download (HTTP/2 PROTOCOL_ERROR, run 45930574103), which
        // RetryingOras retries like a rate limit.
        oras(command, err, "cp", "--concurrency", String.valueOf(concurrency), source, "--to-oci-layout",
            layout.root + ":" + OciLayout.TAG);
    }

    /**
     * Waits for a task and rethrows its failure.
     *
     * @param task the task, or null for none
     * @param operation operation name for interruption and checked-failure diagnostics
     * @throws IOException if the wait is interrupted or the task fails; a task's own {@link IOException} or
     *     {@link RuntimeException} propagates unchanged
     */
    private static void await(Future<Void> task, String operation) throws IOException
    {
        if (task == null) return;
        try
        {
            task.get();
        }
        catch (InterruptedException failure)
        {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted " + operation, failure);
        }
        catch (ExecutionException failure)
        {
            if (failure.getCause() instanceof IOException original) throw original;
            if (failure.getCause() instanceof RuntimeException original) throw original;
            throw new IOException("Failed " + operation, failure.getCause());
        }
    }

    /**
     * Fetches an authenticated manifest and distinguishes only the original supported missing-reference diagnostics.
     *
     * @param scope borrowed JSON parser
     * @param command executes one ORAS command
     * @param reference registry reference
     * @return parsed manifest or null for a genuine missing reference
     * @throws IOException if ORAS fails otherwise or its response is invalid
     */
    private static Manifest fetch(ToolingScope scope, Oras command, String reference) throws IOException
    {
        Result result = command.run(List.of("manifest", "fetch", "--format", "json", reference));
        if (result.status != 0)
        {
            if (java.util.regex.Pattern.compile("not found|MANIFEST_UNKNOWN|NAME_UNKNOWN|404 Not Found").
                matcher(result.error).find())
                return null;
            throw new CommandFailure(result.status, result.error);
        }
        JsonNode resolved = scope.getJsonMapper().readTree(result.output);
        JsonNode content = resolved.get("content");
        JsonNode digest = resolved.get("digest");
        if (content == null || !content.isObject() || digest == null || !digest.isString())
            throw new IOException("Invalid ORAS resolved manifest response");
        return new Manifest(content, digest.asString());
    }

    /**
     * Returns an ORAS that runs the launcher as a child process with the inherited environment.
     *
     * @param launcher exact launcher argv prefix
     * @param environment inherited authenticated environment
     * @return process-backed ORAS
     */
    private static Oras oras(List<String> launcher, Map<String, String> environment)
    {
        List<String> prefix = List.copyOf(launcher);
        return arguments ->
        {
            List<String> argv = new ArrayList<>(prefix);
            argv.addAll(arguments);
            return execute(argv, null, environment, null, null);
        };
    }

    /**
     * Invokes ORAS and returns its stdout, failing with its original status.
     *
     * @param oras executes one ORAS command
     * @param err borrowed diagnostic output
     * @param arguments literal ORAS arguments
     * @return original stdout text
     * @throws IOException if ORAS fails
     */
    private static String oras(Oras oras, PrintStream err, String... arguments) throws IOException
    {
        return orasResult(oras, err, arguments).output;
    }

    /**
     * Invokes ORAS and returns its result, failing with its original status.
     *
     * @param oras executes one ORAS command
     * @param err borrowed diagnostic output, which receives the command's stderr
     * @param arguments literal ORAS arguments
     * @return the successful result
     * @throws IOException if ORAS fails
     */
    private static Result orasResult(Oras oras, PrintStream err, String... arguments) throws IOException
    {
        Result result = oras.run(List.of(arguments));
        if (result.status != 0) throw new CommandFailure(result.status, result.error);
        err.print(result.error);
        return result;
    }

    /**
     * Retains subprocess failures without swallowing or rewriting their status.
     *
     * @param argv exact executable and arguments
     * @param directory optional actual working directory
     * @param environment authenticated inherited values
     * @param input optional archive input
     * @param output optional archive output
     * @param err borrowed diagnostics
     * @return stdout when not redirected
     * @throws IOException if subprocess acquisition or completion fails
     */
    private static String checked(List<String> argv, Path directory, Map<String, String> environment,
        Path input, Path output, PrintStream err) throws IOException
    {
        Result result = execute(argv, directory, environment, input, output);
        if (result.status != 0) throw new CommandFailure(result.status, result.error);
        err.print(result.error);
        return result.output;
    }

    /**
     * Owns one child process and drains both pipes concurrently to avoid diagnostic backpressure deadlocks.
     *
     * @param argv literal process argv
     * @param directory optional working directory
     * @param environment inherited environment additions
     * @param input optional redirected input
     * @param output optional redirected output
     * @return actual status and complete stdout/stderr
     * @throws IOException if process creation, collection or pipe reading fails
     */
    private static Result execute(List<String> argv, Path directory, Map<String, String> environment, Path input,
        Path output) throws IOException
    {
        ProcessBuilder builder = new ProcessBuilder(argv);
        builder.environment().putAll(environment);
        if (directory != null) builder.directory(directory.toFile());
        if (input != null) builder.redirectInput(input.toFile());
        if (output != null) builder.redirectOutput(output.toFile());
        try (Process child = builder.start(); ExecutorService drains = Executors.newFixedThreadPool(2))
        {
            Future<byte[]> stdout = drains.submit(() -> child.getInputStream().readAllBytes());
            Future<byte[]> stderr = drains.submit(() -> child.getErrorStream().readAllBytes());
            if (input == null) child.getOutputStream().close();
            int status = child.waitFor();
            return new Result(status, new String(stdout.get(), StandardCharsets.UTF_8),
                new String(stderr.get(), StandardCharsets.UTF_8));
        }
        catch (InterruptedException failure)
        {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted cache child process", failure);
        }
        catch (ExecutionException failure)
        {
            throw new IOException("Cannot read cache child process output", failure.getCause());
        }
    }

    /**
     * Resolves gtar before tar using the actual process PATH, including executable suffixes on Windows.
     *
     * @param environment inherited executable search path
     * @param names preferred executable names
     * @return resolved absolute executable, falling back to the final bare name for its original launch failure
     */
    private static String executable(Map<String, String> environment, String... names)
    {
        boolean windows = java.io.File.separatorChar == '\\';
        List<String> suffixes;
        if (windows)
            suffixes = List.of("", ".exe", ".cmd", ".bat");
        else
            suffixes = List.of("");
        for (String name : names)
            for (String directory : environment.getOrDefault("PATH", "").
                split(java.util.regex.Pattern.quote(java.io.File.pathSeparator)))
                for (String suffix : suffixes)
                {
                    Path candidate = Path.of(directory).resolve(name + suffix);
                    if (Files.isRegularFile(candidate) && (windows || Files.isExecutable(candidate)))
                        return candidate.toAbsolutePath().toString();
                }
        return names[names.length - 1];
    }

    /**
     * Retains a resolved manifest.
     *
     * @param content actual artifact document
     * @param digest original resolved digest
     */
    private record Manifest(JsonNode content, String digest)
    {
    }

    /**
     * A Cargo package that owns compilation units.
     *
     * @param name the package name
     * @param id Cargo's package id hash in hexadecimal, or null when no fingerprint names it
     */
    private record CargoPackage(String name, String id)
    {
        /**
         * Returns the group of the package's units.
         *
         * @param workspace the workspace's package names, or null when they are unknown
         * @return the group's name
         */
        private String group(Set<String> workspace)
        {
            if (workspace != null && workspace.contains(name)) return WORKSPACE_GROUP + name;
            String prefix;
            if (workspace == null)
                prefix = PACKAGE_GROUP;
            else
                prefix = DEPENDENCY_GROUP;
            if (id == null) return prefix + name;
            return prefix + name + "-" + id;
        }
    }

    /**
     * One output path's no-follow attributes and recorded entry.
     *
     * @param path observed output path
     * @param status attributes read without following symbolic links
     * @param entry relative path, mode, modification nanoseconds, size and content identity
     */
    private record Observation(Path path, BasicFileAttributes status, List<Object> entry)
    {
    }
    /**
     * Retains one command's completion and pipe text.
     *
     * @param status original exit status
     * @param output complete stdout
     * @param error complete stderr
     */
    public record Result(int status, String output, String error)
    {
    }

    /** Reports free disk space. */
    @FunctionalInterface
    public interface DiskSpace
    {
        /**
         * Returns the bytes that a directory's file system can still store.
         *
         * @param directory an existing directory
         * @return the usable bytes
         * @throws IOException if the file system cannot be queried
         */
        long usable(Path directory) throws IOException;
    }

    /** Executes one ORAS command. */
    @FunctionalInterface
    public interface Oras
    {
        /**
         * Executes ORAS with the given arguments.
         *
         * @param arguments literal ORAS arguments, without the executable
         * @return the command's status, stdout and stderr
         * @throws IOException if the command cannot run
         */
        Result run(List<String> arguments) throws IOException;
    }

    /** Preserves a failed child's original status and diagnostic bytes. */
    private static final class CommandFailure extends IOException
    {
        /** Serialization identifier; no native authority is serialized. */
        private static final long serialVersionUID = 1L;
        /** Original exit status. */
        private final int status;
        /** Original stderr text. */
        private final String diagnostic;
        /**
         * Retains original subprocess failure.
         *
         * @param status original status
         * @param diagnostic original stderr
         */
        private CommandFailure(int status, String diagnostic)
        {
            super("Cache subprocess failed with status " + status);
            this.status = status;
            this.diagnostic = diagnostic;
        }
    }

    /** Owns only one exclusively created temporary child and its no-follow deletion. */
    private static final class OwnedDirectory implements AutoCloseable
    {
        /** Exact exclusively created path. */
        private final Path path;
        /**
         * Allocates the owner before subprocesses receive its paths.
         *
         * @param parent existing owned temporary parent
         * @param prefix exclusive name prefix
         * @throws IOException if allocation fails
         */
        private OwnedDirectory(Path parent, String prefix) throws IOException
        {
            path = Files.createTempDirectory(parent, prefix);
        }
        /**
         * Removes only this owner's tree, including failure leftovers, without following symlinks.
         *
         * @throws IOException if owned deletion fails
         */
        @Override public void close() throws IOException
        {
            try (Stream<Path> paths = Files.walk(path))
            {
                for (Path entry : paths.sorted(Comparator.reverseOrder()).toList()) delete(entry);
            }
        }
    }

    /**
     * Deletes a path that ORAS may have written read-only, which Windows refuses to delete.
     *
     * @param path a file or empty directory that this helper owns
     * @throws IOException if deletion fails
     */
    private static void delete(Path path) throws IOException
    {
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isWritable(path))
            path.toFile().setWritable(true);
        Files.deleteIfExists(path);
    }

    /**
     * An OCI image layout that {@code oras cp} reads blobs from or writes them to.
     * <p>
     * A blob that ORAS should treat as present without moving it, because the other side holds it or because it was
     * already extracted, stands in the layout as an empty placeholder: ORAS checks a layout blob's presence, not its
     * content, before copying it.
     */
    private static final class OciLayout
    {
        /** Tag of the one manifest the layout holds. */
        private static final String TAG = "cache";
        /** A blob digest; a manifest supplies it, so it is checked before naming a file. */
        private static final Pattern DIGEST = Pattern.compile("sha256:([0-9a-f]{64})");
        /** Layout directory. */
        private final Path root;
        /** Blob directory. */
        private final Path blobs;

        /**
         * Creates an empty layout.
         *
         * @param root layout directory, which must not exist
         * @throws IOException if the layout cannot be written
         */
        private OciLayout(Path root) throws IOException
        {
            this.root = Files.createDirectory(root);
            this.blobs = Files.createDirectories(root.resolve("blobs/sha256"));
            Files.writeString(root.resolve("oci-layout"), "{\"imageLayoutVersion\":\"1.0.0\"}");
        }

        /**
         * Returns a blob's file.
         *
         * @param digest the blob's digest
         * @return its path in the layout
         * @throws IOException if the digest is not a SHA-256 digest
         */
        private Path blob(String digest) throws IOException
        {
            Matcher valid = DIGEST.matcher(digest);
            if (!valid.matches()) throw new IOException("Unsupported cache blob digest: " + digest);
            return blobs.resolve(valid.group(1));
        }

        /**
         * Moves a file into the layout as a blob.
         *
         * @param file a file on the layout's file system, which this call consumes
         * @return the blob's digest
         * @throws IOException if the file cannot be read or moved
         */
        private String add(Path file) throws IOException
        {
            String digest = "sha256:" + CargoOutputDigests.hash(file);
            Path blob = blob(digest);
            if (Files.exists(blob, LinkOption.NOFOLLOW_LINKS))
                Files.delete(file);
            else
                Files.move(file, blob);
            return digest;
        }

        /**
         * Writes bytes into the layout as a blob.
         *
         * @param bytes blob content
         * @return the blob's digest
         * @throws IOException if the blob cannot be written
         */
        private String add(byte[] bytes) throws IOException
        {
            String digest = "sha256:" + HexFormat.of().formatHex(CargoCacheKeys.digest().digest(bytes));
            Files.write(blob(digest), bytes);
            return digest;
        }

        /**
         * Empties a blob in place, creating it if absent, so that it stands as a placeholder.
         * <p>
         * The blob's path never goes missing: a pull empties each extracted blob while {@code oras cp} downloads the
         * next batch, and ORAS would download again a blob that it found missing.
         *
         * @param digest the blob's digest
         * @throws IOException if the placeholder cannot be written
         */
        private void placeholder(String digest) throws IOException
        {
            Path blob = blob(digest);
            // ORAS stores each blob read-only.
            if (Files.isRegularFile(blob, LinkOption.NOFOLLOW_LINKS) && !Files.isWritable(blob))
                blob.toFile().setWritable(true);
            Files.write(blob, new byte[0]);
        }

        /**
         * Removes a blob or its placeholder, so that ORAS copies it.
         *
         * @param digest the blob's digest
         * @throws IOException if it cannot be removed
         */
        private void remove(String digest) throws IOException
        {
            delete(blob(digest));
        }

        /**
         * Tags the layout's manifest.
         *
         * @param digest the manifest blob's digest
         * @param size its size
         * @throws IOException if the index cannot be written
         */
        private void tag(String digest, long size) throws IOException
        {
            Files.writeString(root.resolve("index.json"), "{\"schemaVersion\":2,\"manifests\":[{\"mediaType\":" +
                "\"application/vnd.oci.image.manifest.v1+json\",\"digest\":\"" + digest + "\",\"size\":" + size +
                ",\"annotations\":{\"org.opencontainers.image.ref.name\":\"" + TAG + "\"}}]}");
        }
    }
}
