package br.com.febasi.ingot.lsp;

import static br.com.febasi.ingot.lsp.Protocol.integer;
import static br.com.febasi.ingot.lsp.Protocol.list;
import static br.com.febasi.ingot.lsp.Protocol.map;
import static br.com.febasi.ingot.lsp.Protocol.obj;
import static br.com.febasi.ingot.lsp.Protocol.range;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.freshness.FreshnessRecords;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Explanation;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * {@code ingot lsp}: a language server for {@code ingot.toml} over the LSP base protocol.
 *
 * <p>The reader thread only decodes messages and records document text; every request and
 * every diagnostics pass runs on its own virtual thread, so a slow {@code git ls-remote}
 * never holds up the editor. Opening, editing, hovering and code actions read the buffer,
 * {@code ingot.lock}, the git cache and the freshness records only. The git host is contacted
 * for two things the user asks for: version completion (tag listing) and the {@code ingot.lock}
 * command; both keep what they read as freshness records, which the diagnostics then show.
 */
public final class LanguageServer {
    /** The command behind the "Run ingot lock" code action. */
    public static final String LOCK_COMMAND = "ingot.lock";

    private static final int PARSE_ERROR = -32700;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INTERNAL_ERROR = -32603;
    private static final int SERVER_NOT_INITIALIZED = -32002;
    private static final int INVALID_REQUEST = -32600;

    private record Document(String uri, int version, String text) {}

    private final Transport transport;
    private final Path home;
    private final GitRunner git;
    private final String serverVersion;
    private final ExecutorService work = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Document> documents = new ConcurrentHashMap<>();
    private final Map<String, List<Map<String, Object>>> published = new ConcurrentHashMap<>();
    private final Tags tags;
    private volatile boolean initialized;
    private volatile boolean shutdown;

    /**
     * @param home the Ingot cache directory ({@code INGOT_HOME})
     * @param serverVersion reported to the client in {@code serverInfo}
     */
    public LanguageServer(InputStream in, OutputStream out, Path home, GitRunner git, String serverVersion) {
        this.transport = new Transport(in, out);
        this.home = home.toAbsolutePath();
        this.git = git;
        this.serverVersion = serverVersion;
        this.tags = new Tags(this::online);
    }

    /**
     * Serves until {@code exit} or the end of the input. Returns 0 when {@code shutdown}
     * came first, 1 otherwise, as the LSP specification asks of the process exit code.
     */
    public int run() {
        try {
            while (true) {
                String body = transport.read();
                if (body == null) {
                    break;
                }
                Map<String, Object> message;
                try {
                    message = map(JsonReader.parse(body));
                } catch (IllegalArgumentException e) {
                    send(obj("jsonrpc", "2.0", "id", null, "error", obj("code", PARSE_ERROR, "message", e.getMessage())));
                    continue;
                }
                if ("exit".equals(message.get("method"))) {
                    break;
                }
                dispatch(message);
            }
        } catch (IOException e) {
            // The client went away; there is no one left to tell.
        } finally {
            work.shutdown();
            try {
                work.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return shutdown ? 0 : 1;
    }

    private void dispatch(Map<String, Object> message) {
        Object method = message.get("method");
        boolean request = message.containsKey("id");
        if (!(method instanceof String name)) {
            if (request && !message.containsKey("result") && !message.containsKey("error")) {
                error(message.get("id"), INVALID_REQUEST, "a request needs a method");
            }
            return;
        }
        Map<String, Object> params = map(message.get("params"));
        Object id = message.get("id");
        if (!request) {
            notification(name, params);
            return;
        }
        switch (name) {
            case "initialize" -> {
                initialized = true;
                respond(id, initializeResult());
            }
            case "shutdown" -> {
                shutdown = true;
                respond(id, null);
            }
            default -> {
                if (!initialized) {
                    error(id, SERVER_NOT_INITIALIZED, "initialize first");
                    return;
                }
                work.execute(() -> {
                    try {
                        switch (name) {
                            case "textDocument/completion" -> respond(id, completion(params));
                            case "textDocument/hover" -> respond(id, hover(params));
                            case "textDocument/codeAction" -> respond(id, codeActions(params));
                            case "workspace/executeCommand" -> respond(id, executeCommand(params));
                            default -> error(id, METHOD_NOT_FOUND, "unsupported method " + name);
                        }
                    } catch (RuntimeException e) {
                        error(id, INTERNAL_ERROR, String.valueOf(e.getMessage()));
                    }
                });
            }
        }
    }

    private void notification(String name, Map<String, Object> params) {
        Map<String, Object> doc = map(params.get("textDocument"));
        String uri = doc.get("uri") instanceof String s ? s : null;
        switch (name) {
            case "textDocument/didOpen" -> {
                if (uri != null && doc.get("text") instanceof String text) {
                    changed(new Document(uri, integer(doc.get("version")), text));
                }
            }
            case "textDocument/didChange" -> {
                // Full synchronization: the last change carries the whole text.
                List<?> changes = list(params.get("contentChanges"));
                if (uri != null && !changes.isEmpty() && map(changes.getLast()).get("text") instanceof String text) {
                    changed(new Document(uri, integer(doc.get("version")), text));
                }
            }
            case "textDocument/didSave" -> {
                // ingot.lock may have been written by a terminal next to the editor.
                Document d = uri == null ? null : documents.get(uri);
                if (d != null) {
                    diagnose(d);
                }
            }
            case "textDocument/didClose" -> {
                if (uri != null) {
                    documents.remove(uri);
                    published.remove(uri);
                    send(notificationMessage("textDocument/publishDiagnostics", obj("uri", uri, "diagnostics", List.of())));
                }
            }
            default -> {
                // initialized, $/cancelRequest, $/setTrace and others need no action.
            }
        }
    }

    private void changed(Document d) {
        // Clients often attach a TOML server to every *.toml file; only manifests are ours.
        if (!isManifest(d.uri())) {
            return;
        }
        documents.put(d.uri(), d);
        diagnose(d);
    }

    private void diagnose(Document d) {
        work.execute(() -> {
            List<Map<String, Object>> diagnostics;
            try {
                diagnostics = Diagnostics.of(d.text(), directory(d.uri()), this::offline, new FreshnessRecords(home));
            } catch (RuntimeException e) {
                log(1, "cannot compute diagnostics for " + d.uri() + ": " + e.getMessage());
                return;
            }
            // A newer version of the text supersedes this pass; its own pass publishes.
            if (documents.get(d.uri()) != d) {
                return;
            }
            published.put(d.uri(), diagnostics);
            Map<String, Object> params = obj("uri", d.uri());
            if (d.version() >= 0) {
                params.put("version", d.version());
            }
            params.put("diagnostics", diagnostics);
            send(notificationMessage("textDocument/publishDiagnostics", params));
        });
    }

    private Map<String, Object> initializeResult() {
        Map<String, Object> capabilities = obj(
                "textDocumentSync", obj("openClose", true, "change", 1, "save", obj("includeText", false)),
                "completionProvider", obj("triggerCharacters", List.of("\"", ".")),
                "hoverProvider", true,
                "codeActionProvider", obj("codeActionKinds", List.of("quickfix", "source")),
                "executeCommandProvider", obj("commands", List.of(LOCK_COMMAND)));
        return obj("capabilities", capabilities, "serverInfo", obj("name", "ingot", "version", serverVersion));
    }

    // Completion

    /** What each kind means, shown next to it in completion (docs/manifest.md#dependency-kinds). */
    private static final Map<DependencyKind, String> KIND_DETAILS = Map.of(
            DependencyKind.COMPILE, "default: compiled and run with, inherited by consumers",
            DependencyKind.COMPILE_ONLY, "provided by the runtime: compiled against, never inherited (Maven provided)",
            DependencyKind.RUNTIME_ONLY, "run with, never compiled against (Maven runtime)");

    private Map<String, Object> completion(Map<String, Object> params) {
        Optional<Target> target = target(params);
        List<Map<String, Object>> items = new ArrayList<>();
        if (target.isEmpty()) {
            processorCompletion(params, items);
            return obj("isIncomplete", false, "items", items);
        }
        Target t = target.get();
        ManifestText.Dependency dep = t.dependency();
        ManifestText.Str kind = dep.fields().get("kind");
        if (kind != null && kind.contains(t.character())) {
            // ADR-0017: kinds are a fixed set, offered without the network; [dev-dependencies] take none.
            if (dep.table().equals("dependencies")) {
                for (DependencyKind k : List.of(DependencyKind.COMPILE, DependencyKind.COMPILE_ONLY, DependencyKind.RUNTIME_ONLY)) {
                    items.add(obj(
                            "label", k.key(),
                            "kind", 20,
                            "detail", KIND_DETAILS.get(k),
                            "textEdit", obj("range", range(dep.line(), kind.contentStart(), kind.end()), "newText", k.key())));
                }
            }
            return obj("isIncomplete", false, "items", items);
        }
        Optional<Map.Entry<String, ManifestText.Str>> req = dep.requirement();
        if (dep.isMaven() || PackagePath.problem(dep.key()) != null || req.isEmpty() || !req.get().getValue().contains(t.character())) {
            return obj("isIncomplete", false, "items", items);
        }
        boolean tagForm = req.get().getKey().equals("tag");
        ManifestText.Str value = req.get().getValue();
        List<TaggedVersion> versions;
        try {
            versions = new ArrayList<>(tags.remote(dep.ref()));
        } catch (IngotException e) {
            log(2, e.getMessage());
            return obj("isIncomplete", false, "items", items);
        }
        versions.sort(Comparator.comparing(TaggedVersion::version).reversed());
        for (int i = 0; i < versions.size(); i++) {
            TaggedVersion v = versions.get(i);
            String text = tagForm ? v.tag() : v.version().toString();
            items.add(obj(
                    "label", text,
                    "kind", 12,
                    "detail", v.tag() + " at " + v.commit().substring(0, Math.min(12, v.commit().length()))
                            + (v.version().isPreRelease() ? " (pre-release)" : ""),
                    "sortText", String.format("%05d", i),
                    "filterText", text,
                    "textEdit", obj("range", range(dep.line(), value.contentStart(), value.end()), "newText", text)));
        }
        return obj("isIncomplete", false, "items", items);
    }

    /** What each key of {@code [build]} means, shown next to it in completion (ADR-0020). */
    private static final Map<String, String> BUILD_KEYS = Map.of(
            "annotation-processors", "[\"maven:group:artifact:version\"]: processors this package's sources need; consumers must allow them",
            "processor-options", "{ \"key\" = \"value\" }: passed to the processors as -Akey=value");

    /**
     * ADR-0020: on a key line of {@code [build]}, its keys; on a key line of
     * {@code [allow-processors]}, the line that allows each package of the cached build list
     * whose processors are not all allowed yet. Nothing is fetched.
     */
    private void processorCompletion(Map<String, Object> params, List<Map<String, Object>> items) {
        String uri = (String) map(params.get("textDocument")).get("uri");
        Document doc = uri == null ? null : documents.get(uri);
        if (doc == null) {
            return;
        }
        Map<String, Object> pos = map(params.get("position"));
        int line = integer(pos.get("line"));
        String[] lines = ManifestText.lines(doc.text());
        if (line < 0 || line >= lines.length) {
            return;
        }
        String typed = lines[line].substring(0, Math.min(integer(pos.get("character")), lines[line].length()));
        if (typed.contains("=")) {
            return;
        }
        String table = ManifestText.tableAt(lines, line);
        if ("build".equals(table)) {
            for (Map.Entry<String, String> k : new java.util.TreeMap<>(BUILD_KEYS).entrySet()) {
                items.add(obj("label", k.getKey(), "kind", 10, "detail", k.getValue(),
                        "textEdit", obj("range", range(line, 0, lines[line].length()), "newText", k.getKey() + " = ")));
            }
        } else if ("allow-processors".equals(table)) {
            Path dir = directory(uri);
            Manifest manifest;
            Manifest root;
            java.util.Set<String> members;
            try {
                manifest = ManifestParser.parse(ManifestParser.FILE_NAME, doc.text());
                List<Workspace.Member> local = dir == null ? List.of() : Workspace.members(manifest, dir);
                members = Workspace.memberPaths(local);
                root = Workspace.resolutionRoot(manifest, local);
            } catch (IngotException e) {
                return;
            }
            Optional<Resolution> resolution = Diagnostics.cachedResolution(root, members, offline());
            if (resolution.isEmpty()) {
                return;
            }
            for (Processors.Denied d : Processors.denied(manifest, resolution.get())) {
                List<String> all = new ArrayList<>(manifest.allowedProcessors().getOrDefault(d.path(), List.of()));
                d.processors().forEach(ap -> all.add(ap.coordinate()));
                String text = Processors.line(d.path(), all);
                items.add(obj("label", d.path(), "kind", 9,
                        "detail", "allows " + String.join(", ", d.processors().stream().map(ap -> ap.spelling()).toList())
                                + " to run at build time",
                        "filterText", "\"" + d.path(),
                        "textEdit", obj("range", range(line, 0, lines[line].length()), "newText", text)));
            }
        }
    }

    // Hover

    private Object hover(Map<String, Object> params) {
        Optional<Target> target = target(params);
        if (target.isEmpty()) {
            return null;
        }
        ManifestText.Dependency dep = target.get().dependency();
        Map<String, Object> range = range(dep.line(), dep.keyStart(), dep.keyEnd());
        StringBuilder md = new StringBuilder();
        if (dep.isMaven()) {
            md.append("**").append(dep.key()).append("**\n\nA Maven artifact: Gradle or Maven resolve it from their repositories.");
            return obj("contents", obj("kind", "markdown", "value", md.toString()), "range", range);
        }
        md.append("**").append(dep.key()).append("**\n\n");
        Path dir = directory(target.get().uri());
        Optional<Lockfile> lock;
        try {
            lock = dir == null ? Optional.empty() : Lockfile.read(lockDirectory(dir));
        } catch (IngotException e) {
            md.append(Lockfile.FILE_NAME).append(" cannot be read: ").append(e.getMessage());
            return obj("contents", obj("kind", "markdown", "value", md.toString()), "range", range);
        }
        Optional<LockEntry> entry = lock.flatMap(l -> l.find(dep.key()));
        if (entry.isEmpty()) {
            md.append("Not in ").append(Lockfile.FILE_NAME).append(" yet. Run `ingot lock` to resolve it.");
            return obj("contents", obj("kind", "markdown", "value", md.toString()), "range", range);
        }
        LockEntry e = entry.get();
        md.append("| | |\n| :-- | :-- |\n");
        md.append("| Resolved | ").append(e.version()).append(e.tag().isEmpty() ? "" : " (tag `" + e.tag() + "`)").append(" |\n");
        md.append("| Commit | `").append(e.commit()).append("` |\n");
        md.append("| Source | ").append(e.source()).append(" |\n");
        if (!e.subdir().isEmpty()) {
            md.append("| Subdirectory | `").append(e.subdir()).append("` |\n");
        }
        List<String> requirers = new ArrayList<>();
        requirers.add("this manifest");
        for (LockEntry other : lock.get().entries()) {
            if (other.dependencies().contains(dep.key())) {
                requirers.add(other.path() + " " + other.version());
            }
        }
        md.append("| Required by | ").append(String.join(", ", requirers)).append(" |\n");
        decisive(lockDirectory(dir), dep.key()).ifPresent(r -> md.append("| Selected by | ").append(r.describe()).append(" |\n\n")
                .append("`ingot why ").append(dep.key()).append("` shows the whole chain; `ingot why-not ").append(dep.key())
                .append(" <version>` says why another version is not selected."));
        return obj("contents", obj("kind", "markdown", "value", md.toString()), "range", range);
    }

    /**
     * The requirement that set the version of {@code path} (ING-48, docs/why.md), explained from
     * the saved manifests and the local mirrors without contacting a host; empty when the cache
     * cannot answer.
     */
    private Optional<Explanation.Requirement> decisive(Path dir, String path) {
        try {
            return Optional.ofNullable(new Workspace(dir, online()).explain(false).why(path).decisive());
        } catch (IngotException e) {
            return Optional.empty();
        }
    }

    // Code actions

    private List<Map<String, Object>> codeActions(Map<String, Object> params) {
        List<Map<String, Object>> actions = new ArrayList<>();
        String uri = (String) map(params.get("textDocument")).get("uri");
        Document doc = uri == null ? null : documents.get(uri);
        if (doc == null) {
            return actions;
        }
        int line = integer(map(map(params.get("range")).get("start")).get("line"));
        ManifestText.dependencyAt(doc.text(), line).ifPresent(dep -> update(uri, dep).ifPresent(actions::add));
        if (directory(uri) != null && needsLock(uri, params)) {
            actions.add(obj("title", "Run ingot lock", "kind", "source",
                    "command", obj("title", "Run ingot lock", "command", LOCK_COMMAND, "arguments", List.of(uri))));
        }
        return actions;
    }

    /**
     * "Update to the latest compatible tag", from tags already known: a recent listing, the
     * freshness record of the last host read (ING-41), or the tags in the mirror.
     */
    private Optional<Map<String, Object>> update(String uri, ManifestText.Dependency dep) {
        if (dep.isMaven() || PackagePath.problem(dep.key()) != null) {
            return Optional.empty();
        }
        Optional<Map.Entry<String, ManifestText.Str>> req = dep.requirement();
        if (req.isEmpty()) {
            return Optional.empty();
        }
        boolean tagForm = req.get().getKey().equals("tag");
        ManifestText.Str value = req.get().getValue();
        PackageRef ref = dep.ref();
        Optional<Version> current = tagForm ? Version.fromTag(value.content(), ref.subdir()) : Version.tryParse(value.content());
        if (current.isEmpty()) {
            return Optional.empty();
        }
        List<TaggedVersion> known = tags.known(ref)
                .or(() -> new FreshnessRecords(home).read(ref.url()).map(r -> r.tags(ref.subdir())))

                .orElseGet(() -> offline().map(cache -> {
                    try {
                        return cache.versions(ref);
                    } catch (IngotException e) {
                        return List.<TaggedVersion>of();
                    }
                }).orElse(List.of()));
        Version now = current.get();
        Optional<TaggedVersion> latest = known.stream()
                .filter(v -> v.version().major() == now.major() && !v.version().isPreRelease() && v.version().compareTo(now) > 0)
                .max(Comparator.comparing(TaggedVersion::version));
        return latest.map(v -> {
            String text = tagForm ? v.tag() : v.version().toString();
            Map<String, Object> edit = obj("range", range(dep.line(), value.contentStart(), value.end()), "newText", text);
            return obj("title", "Update " + dep.key() + " to " + text, "kind", "quickfix", "isPreferred", true,
                    "edit", obj("changes", obj(uri, List.of(edit))));
        });
    }

    private boolean needsLock(String uri, Map<String, Object> params) {
        for (Object o : list(map(params.get("context")).get("diagnostics"))) {
            if (Diagnostics.LOCK_CODES.contains(map(o).get("code"))) {
                return true;
            }
        }
        return published.getOrDefault(uri, List.of()).stream().anyMatch(d -> Diagnostics.LOCK_CODES.contains(d.get("code")));
    }

    // Commands

    private Object executeCommand(Map<String, Object> params) {
        if (!LOCK_COMMAND.equals(params.get("command"))) {
            throw new IngotException("unknown command " + params.get("command"));
        }
        List<?> args = list(params.get("arguments"));
        Path manifestDir = args.isEmpty() || !(args.getFirst() instanceof String uri) ? null : directory(uri);
        if (manifestDir == null) {
            throw new IngotException(LOCK_COMMAND + " needs the URI of an ingot.toml file");
        }
        // A member's lock is its workspace's, as on the command line (ADR-0016, ING-45).
        Path dir = lockDirectory(manifestDir);
        String message;
        int type;
        try {
            // The user asked for it: this is the one place the server resolves against the hosts.
            Workspace.LockResult r = new Workspace(dir, online()).lock(false, true);
            message = r.changed() ? "wrote " + Lockfile.FILE_NAME : Lockfile.FILE_NAME + " is up to date";
            type = 3;
        } catch (IngotException e) {
            message = "ingot lock failed: " + e.getMessage();
            type = 1;
        }
        send(notificationMessage("window/showMessage", obj("type", type, "message", message)));
        for (Document d : documents.values()) {
            Path other = directory(d.uri());
            if (other != null && dir.equals(lockDirectory(other))) {
                diagnose(d);
            }
        }
        return message;
    }

    // Helpers

    private record Target(String uri, ManifestText.Dependency dependency, int character) {}

    private Optional<Target> target(Map<String, Object> params) {
        String uri = (String) map(params.get("textDocument")).get("uri");
        Document doc = uri == null ? null : documents.get(uri);
        if (doc == null) {
            return Optional.empty();
        }
        Map<String, Object> pos = map(params.get("position"));
        int line = integer(pos.get("line"));
        int character = integer(pos.get("character"));
        return ManifestText.dependencyAt(doc.text(), line).map(d -> new Target(uri, d, character));
    }

    /** Whether the last path segment of {@code uri} is {@code ingot.toml}, for any scheme. */
    private static boolean isManifest(String uri) {
        try {
            String path = URI.create(uri).getPath();
            return path != null && (path.equals(ManifestParser.FILE_NAME) || path.endsWith("/" + ManifestParser.FILE_NAME));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Where the lock of the manifest in {@code dir} lives: the root of the workspace it is a member of, else {@code dir}. */
    private static Path lockDirectory(Path dir) {
        return Workspace.enclosing(dir).map(Workspace.Enclosing::root).orElse(dir);
    }

    /** The directory of a {@code file:} URI naming an {@code ingot.toml}, or {@code null}. */
    private static Path directory(String uri) {
        try {
            URI u = URI.create(uri);
            if (!"file".equals(u.getScheme())) {
                return null;
            }
            Path file = Path.of(u);
            if (!Objects.equals(String.valueOf(file.getFileName()), ManifestParser.FILE_NAME)) {
                return null;
            }
            return file.getParent();
        } catch (IllegalArgumentException | java.nio.file.FileSystemNotFoundException e) {
            return null;
        }
    }

    private PackageSource online() {
        return new GitSource(home, git, w -> log(2, w));
    }

    private Optional<PackageSource> offline() {
        return online().offline();
    }

    private void log(int type, String message) {
        send(notificationMessage("window/logMessage", obj("type", type, "message", message)));
    }

    private static Map<String, Object> notificationMessage(String method, Object params) {
        return obj("jsonrpc", "2.0", "method", method, "params", params);
    }

    private void respond(Object id, Object result) {
        Map<String, Object> m = obj("jsonrpc", "2.0", "id", id);
        m.put("result", result);
        send(m);
    }

    private void error(Object id, int code, String message) {
        send(obj("jsonrpc", "2.0", "id", id, "error", obj("code", code, "message", message)));
    }

    private void send(Map<String, Object> message) {
        try {
            transport.write(message);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
