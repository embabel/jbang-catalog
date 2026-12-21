///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 25+

import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Embabel for Spring: the Embabel appliance as a plain Java process, with the Spring realms.
 *
 * It downloads the stock appliance jar once, makes a data folder with a user and an MCP token, and
 * starts the appliance on localhost. Nothing is installed anywhere else.
 *
 *   jbang spring@embabel [--port 7042] [--data <folder>] [--world <git URL or owner/repo>] [--store <graph URL>]
 *                        [--workspace <folder>]
 *
 * EMBABEL_PORT, EMBABEL_DATA_DIR, EMBABEL_WORLD, EMBABEL_STORE and EMBABEL_WORKSPACE do the same as the options.
 *
 * --workspace is the folder your projects are read from, read-only: a project in it is named by its
 * folder name or its path. Started from inside a Maven or Gradle project, that project's folder is the
 * workspace unless you name another.
 *
 * --store keeps the graph in your own database instead of the appliance's built-in engine:
 *   neo4j://[user@]host[:7687][/database]   Neo4j, over Bolt
 *   falkordb://host[:6379][/graph]          FalkorDB
 * The password comes from EMBABEL_STORE_PASSWORD, never the command line, where other users of the
 * machine could read it. A world stays in the store it was made in: for another store, use another --data folder.
 */
public class spring {

    /*
     * The appliance build this launcher starts, and where its jars are published. The appliance jar is
     * cut to one platform's native libraries, a quarter smaller than the stock jar that carries every
     * platform's: this machine downloads only its own.
     */
    static final String BUILD = "sha-bac30e0";
    static final String DOWNLOADS = System.getenv().getOrDefault("EMBABEL_JBANG_DOWNLOADS",
            "https://github.com/embabel/jbang-catalog/releases/download/appliance-" + BUILD + "/");
    static final java.util.Map<String, String> APPLIANCE_SHA256 = java.util.Map.of(
            "osx-arm64", "f9c88d50066bdf13681a0b79442fd7804249c7192d4a0fdd255a9e4b42d69e4e",
            "osx-x64", "cadec948c1a99f90d1db6dcad942b15ced40b56331b7ab6df4d3dad69a6463a5",
            "linux-arm64", "eb0b169397267aeffb68b21be0e86c137207f86d1c7fd86bb2e63580d0893781",
            "linux-x64", "615c563f0a737616d431839226c718bc4de9b1412374e7463dacf79bcc6118cd",
            "windows-x64", "ea5bde3303fdeb155bab8852ea4b38558a0d292b74b10cef10316cc5367b4761");
    static final String APPLIANCE_JAR = "assistant.jar";
    static final String CONSOLE_JAR = "worlds-console-static.jar";
    static final String CONSOLE_SHA256 = "212741557b4046325902343d38ea88075bdf7a26f537261de58e930e3ec14851";

    /* The embedding model the appliance runs in process, with no key and no Docker, as the appliance image does. */
    static final String BUILT_IN_EMBEDDING = "all-MiniLM-L6-v2";

    /* The world a new user starts from: it extends embabel-worlds/world-spring, which lists the realms. */
    static final String STARTER_WORLD = "https://github.com/embabel-worlds/world-spring-starter.git";
    static final int DEFAULT_PORT = 7042;
    static final String USER = "dev";

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(option(args, "--port", System.getenv("EMBABEL_PORT"), String.valueOf(DEFAULT_PORT)));
        Path data = Path.of(option(args, "--data", System.getenv("EMBABEL_DATA_DIR"),
                Path.of(System.getProperty("user.home"), ".embabel", "spring").toString())).toAbsolutePath();

        String world = worldUrl(option(args, "--world", System.getenv("EMBABEL_WORLD"), STARTER_WORLD));
        /* The world is cloned only when the data folder has none: one that is already there is used as it is. */
        boolean existing = Files.isDirectory(data.resolve("embabel/assistant/users").resolve(USER));

        Store store = Store.parse(option(args, "--store", System.getenv("EMBABEL_STORE"), ""));
        Path workspace = workspace(option(args, "--workspace", System.getenv("EMBABEL_WORKSPACE"), ""));
        String platform = platform();

        requireFree(port);
        Path app = Files.createDirectories(data.resolve("app").resolve(BUILD));
        Path plugins = Files.createDirectories(app.resolve("plugins"));
        Path run = Files.createDirectories(data.resolve("run"));
        fetch("assistant-" + platform + ".jar", APPLIANCE_SHA256.get(platform), app.resolve(APPLIANCE_JAR));
        fetch(CONSOLE_JAR, CONSOLE_SHA256, plugins.resolve(CONSOLE_JAR));
        removeOtherBuilds(data.resolve("app"));
        String token = userAndToken(run);

        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED",
                "--add-modules=jdk.incubator.vector",
                "-Duser.home=" + data,
                "-Dloader.path=" + plugins,
                "-Dserver.address=127.0.0.1",
                "-Dassistant.virtualcypher.project-workspace=" + (workspace == null ? "" : workspace),
                /* What Maven downloads to read a project stays in the data folder, not the temp folder a reboot empties. */
                "-Dassistant.virtualcypher.maven-cache=" + data.resolve("cache").resolve("maven"),
                /* Your own ~/.m2, read and never written: what your builds resolved is not downloaded again. */
                "-Dassistant.virtualcypher.maven-read-only-repositories=" + mavenRepository(),
                "-cp", app.resolve(APPLIANCE_JAR).toString(),
                "org.springframework.boot.loader.launch.PropertiesLauncher"));
        ProcessBuilder builder = new ProcessBuilder(command).directory(run.toFile()).inheritIO();
        builder.environment().put("SERVER_PORT", String.valueOf(port));
        builder.environment().put("EMBABEL_MODE", "worlds");
        builder.environment().put("ASSISTANT_BOOTSTRAP_WORLD", world);
        builder.environment().put("ASSISTANT_INFRASTRUCTURE_MCP_DEVELOPER_ENDPOINT_ENABLED", "true");
        builder.environment().put("ASSISTANT_INFRASTRUCTURE_MCP_DEFAULT_MODE", "DEVELOPER");
        /* The person who started it owns the world. With no identity provider every account
           resolves to this role, which the server defaults to `user`: the log, machine health and
           model sources then answer 403 to the only person there is. The appliance's compose
           files default it to `admin` for the same reason. */
        builder.environment().putIfAbsent("ORG_ROLE_FALLBACK", "admin");
        /* Document search, memory recall and entity search need vectors before any key is given. A
           key's own embedding model is chosen by setting EMBABEL_MODELS_DEFAULT_EMBEDDING_MODEL. */
        builder.environment().putIfAbsent("EMBABEL_MODELS_DEFAULT_EMBEDDING_MODEL", BUILT_IN_EMBEDDING);
        builder.environment().putIfAbsent("EMBABEL_MODELS_EMBEDDINGSERVICES_HOSTED", BUILT_IN_EMBEDDING);
        store.configure(builder.environment());

        System.out.println();
        System.out.println("Embabel for Spring (experimental), appliance build " + BUILD);
        System.out.println("  Data in      " + data);
        System.out.println("  World        " + (existing ? "the one already in the data folder" : "new, from " + world));
        if (existing && !world.equals(STARTER_WORLD)) {
            System.out.println("               --world is ignored: this data folder has a world. Use another --data folder to start one from " + world);
        }
        System.out.println("  Graph        " + store.described());
        System.out.println("  Projects     " + (workspace == null
                ? "repositories by URL; add --workspace <folder> to read your own folders"
                : "repositories by URL, and folders in " + workspace + " (read-only)"));
        System.out.println("  Console      http://127.0.0.1:" + port + "/ui/");
        System.out.println("  MCP          http://127.0.0.1:" + port + "/mcp/code");
        System.out.println("  MCP token    " + token);
        System.out.println("  Add it to Claude Code:");
        System.out.println("    claude mcp add --transport http embabel http://127.0.0.1:" + port + "/mcp/code --header \"Authorization: Bearer " + token + "\"");
        System.out.println("  Starting; the first start also fetches the realms and an embedding model (90 MB).");
        System.out.println();

        Process appliance = builder.start();
        Runtime.getRuntime().addShutdownHook(new Thread(appliance::destroy));
        System.exit(appliance.waitFor());
    }

    /*
     * Where the graph lives: the built-in engine (no URL), or a Neo4j or FalkorDB the user runs. Becomes
     * the appliance's GRAPH_TYPE and NEO4J_* settings, which name the connection for either server.
     */
    record Store(String type, String host, int port, String user, String database) {

        static Store parse(String given) {
            if (given == null || given.isBlank()) return new Store("EMBABEL", null, 0, null, null);
            URI uri;
            try {
                uri = URI.create(given.trim());
            } catch (IllegalArgumentException e) {
                return refuse(given);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            String type;
            int defaultPort;
            String defaultDatabase;
            switch (scheme) {
                case "neo4j", "bolt" -> { type = "NEO4J"; defaultPort = 7687; defaultDatabase = "neo4j"; }
                case "falkordb", "redis" -> { type = "FALKORDB"; defaultPort = 6379; defaultDatabase = "embabel"; }
                default -> { return refuse(given); }
            }
            if (uri.getHost() == null) return refuse(given);
            String user = uri.getUserInfo();
            if (user != null && user.contains(":")) {
                System.err.println("--store must not carry a password: set EMBABEL_STORE_PASSWORD instead.");
                System.exit(2);
            }
            String path = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
            return new Store(type, uri.getHost(), uri.getPort() > 0 ? uri.getPort() : defaultPort, user,
                    path.isBlank() ? defaultDatabase : path);
        }

        static Store refuse(String given) {
            System.err.println("--store takes neo4j://host[:port][/database] or falkordb://host[:port][/graph], and was given '" + given + "'.");
            System.exit(2);
            return null;
        }

        void configure(java.util.Map<String, String> environment) {
            /* No --store: the environment is left as it was, so a GRAPH_TYPE already exported still counts. */
            if (host == null) return;
            environment.put("GRAPH_TYPE", type);
            environment.put("NEO4J_HOST", host);
            environment.put("NEO4J_PORT", String.valueOf(port));
            environment.put("NEO4J_DATABASE", database);
            if (user != null) environment.put("NEO4J_USERNAME", user);
            String password = System.getenv("EMBABEL_STORE_PASSWORD");
            if (password != null) environment.put("NEO4J_PASSWORD", password);
        }

        String described() {
            if (host == null) {
                String exported = System.getenv("GRAPH_TYPE");
                return exported == null || exported.isBlank() ? "the built-in engine, in the data folder" : "as GRAPH_TYPE=" + exported + " says";
            }
            return type.toLowerCase() + " at " + host + ":" + port + ", database '" + database + "'";
        }
    }

    /* The value after [name] on the command line, else [fromEnvironment], else [otherwise]. */
    static String option(String[] args, String name, String fromEnvironment, String otherwise) {
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].equals(name)) return args[i + 1];
        }
        return fromEnvironment != null && !fromEnvironment.isBlank() ? fromEnvironment : otherwise;
    }

    /* A world as a git URL: a full URL as given, `owner/repo` on GitHub. */
    static String worldUrl(String given) {
        String world = given.trim();
        if (world.contains("://") || world.startsWith("git@")) return world;
        if (world.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) return "https://github.com/" + world.replaceFirst("\\.git$", "") + ".git";
        System.err.println("--world takes a git URL or owner/repo, and was given '" + given + "'.");
        System.exit(2);
        return world;
    }

    static void requireFree(int port) {
        try (ServerSocket probe = new ServerSocket(port, 1, java.net.InetAddress.getLoopbackAddress())) {
            probe.setReuseAddress(true);
        } catch (IOException taken) {
            System.err.println("Port " + port + " is in use. Stop what holds it, or choose another with --port.");
            System.exit(2);
        }
    }

    /* The folder projects are read from: the one given, else the current folder when it is a Maven or Gradle project, else none. */
    static Path workspace(String given) throws IOException {
        if (!given.isBlank()) {
            Path folder = Path.of(given).toAbsolutePath().normalize();
            if (!Files.isDirectory(folder)) {
                System.err.println("--workspace takes a folder, and " + folder + " is not one.");
                System.exit(2);
            }
            return folder.toRealPath();
        }
        Path here = Path.of("").toAbsolutePath();
        boolean project = List.of("pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")
                .stream().anyMatch(name -> Files.exists(here.resolve(name)));
        return project ? here.toRealPath() : null;
    }

    /* The local Maven repository your own builds use, if there is one. */
    static String mavenRepository() {
        Path repository = Path.of(System.getProperty("user.home"), ".m2", "repository");
        return Files.isDirectory(repository) ? repository.toString() : "";
    }

    /* This machine's platform, as the appliance jars are named for it. */
    static String platform() {
        String os = System.getProperty("os.name").toLowerCase();
        String arch = System.getProperty("os.arch").toLowerCase();
        String system = os.contains("mac") ? "osx" : os.contains("linux") ? "linux" : os.contains("windows") ? "windows" : os;
        String cpu = arch.equals("aarch64") || arch.equals("arm64") ? "arm64" : arch.equals("amd64") || arch.equals("x86_64") ? "x64" : arch;
        String platform = system + "-" + cpu;
        if (!APPLIANCE_SHA256.containsKey(platform)) {
            System.err.println("No appliance build for " + os + " on " + arch + ". Builds exist for: " + String.join(", ", new java.util.TreeSet<>(APPLIANCE_SHA256.keySet())) + ".");
            System.exit(2);
        }
        return platform;
    }

    /* Each build's jars take about 400 MB: once this build's are in place, earlier builds' go. */
    static void removeOtherBuilds(Path builds) throws IOException {
        try (var each = Files.list(builds)) {
            for (Path old : each.filter(p -> Files.isDirectory(p) && !p.getFileName().toString().equals(BUILD)).toList()) {
                try (var files = Files.walk(old)) {
                    for (Path f : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(f);
                }
            }
        }
    }

    /* Download [name] to [target] unless it is already there with the right digest. */
    static void fetch(String name, String sha256, Path target) throws Exception {
        if (Files.exists(target) && sha256.equals(digest(target))) return;
        System.out.println("Downloading " + name + " (" + BUILD + ") ...");
        Path part = target.resolveSibling(target.getFileName() + ".part");
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpResponse<InputStream> response = client.send(HttpRequest.newBuilder(URI.create(DOWNLOADS + name)).build(), HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            System.err.println("Could not download " + DOWNLOADS + name + ": HTTP " + response.statusCode());
            System.exit(3);
        }
        try (InputStream body = response.body()) {
            long size = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            copyShowingProgress(body, part, size);
        }
        String got = digest(part);
        if (!sha256.equals(got)) {
            Files.deleteIfExists(part);
            System.err.println(name + " did not arrive intact (sha256 " + got + "). Run again.");
            System.exit(3);
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /* Copies the download, saying every few seconds how far it has got: it is a few hundred megabytes. */
    static void copyShowingProgress(InputStream body, Path part, long size) throws IOException {
        try (var out = Files.newOutputStream(part)) {
            byte[] buffer = new byte[1 << 16];
            long done = 0;
            long started = System.nanoTime();
            long said = started;
            for (int n; (n = body.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                done += n;
                long now = System.nanoTime();
                if (now - said > 5_000_000_000L) {
                    said = now;
                    double rate = done / ((now - started) / 1e9);
                    String of = size > 0 ? " of " + size / 1_048_576 + " MB, about " + Math.round((size - done) / rate) + " s to go" : " MB";
                    System.out.println("  " + done / 1_048_576 + of);
                }
            }
        }
    }

    static String digest(Path file) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) sha.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    /* The first run makes one user and one MCP token, kept in the data folder; later runs read the token back. */
    static String userAndToken(Path run) throws IOException {
        Path users = run.resolve("users-local.yml");
        Path tokens = run.resolve("mcp-tokens-local.yml");
        if (!Files.exists(users)) {
            Files.writeString(users, "assistant:\n  users:\n    - username: " + USER + "\n      display-name: Developer\n      email: " + USER + "@localhost\n");
        }
        if (Files.exists(tokens)) {
            for (String line : Files.readAllLines(tokens)) {
                if (line.trim().startsWith("mcp-api-token:")) return line.substring(line.indexOf(':') + 1).trim();
            }
        }
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String token = HexFormat.of().formatHex(random);
        Files.writeString(tokens, "assistant:\n  mcp-api-token: " + token + "\n  mcp-api-token-user: " + USER + "\n");
        try {
            Files.setPosixFilePermissions(tokens, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException notPosix) {
            // Windows: the file keeps the folder's permissions.
        }
        return token;
    }
}
