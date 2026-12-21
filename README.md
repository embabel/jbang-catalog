# Embabel JBang catalog

Run Embabel with [JBang](https://www.jbang.dev). No installer and no Docker.

## Embabel for Spring

> **Experimental.** New and still changing.

```bash
jbang spring@embabel
```

This starts the Embabel appliance as a plain Java process on your machine, with the Spring realms:

- **your Spring application explained**: its beans and profiles, endpoints, settings Spring Boot does
  not recognise or has deprecated, the APIs that block an upgrade, vulnerabilities in what it
  resolves, and how long its Spring Boot line is supported, each finding linked to its line;
- **which change broke production**: a failure in a Java service's logs traced to the line, the
  commit, who wrote it and whether a coding agent helped, and the pull request.

Nothing is installed in your application.

Start it from your project's folder and that folder is read, read-only, as your workspace. Then
ask about it by path, for example `view_run StackCard {project: "/path/to/your/project"}`.

On first run it:

- downloads the appliance jar built for your platform (about 420 MB, once per version) and checks
  its digest, then removes the previous version's;
- makes a data folder, `~/.embabel/spring`, with one user and one MCP token;
- fetches the realms listed in [world-spring](https://github.com/embabel-worlds/world-spring) and
  an embedding model (90 MB) that runs in process, so document search works with no key;
- prints the console address, the MCP address, the token, and the command that adds it to Claude Code.

It listens on `127.0.0.1:7042` only.

| Option | Environment variable | Default |
|---|---|---|
| `--port <n>` | `EMBABEL_PORT` | `7042` |
| `--data <folder>` | `EMBABEL_DATA_DIR` | `~/.embabel/spring` |
| `--world <git URL or owner/repo>` | `EMBABEL_WORLD` | `embabel-worlds/world-spring-starter` |
| `--workspace <folder>` | `EMBABEL_WORKSPACE` | the current folder, if it is a Maven or Gradle project |
| `--store <graph URL>` | `EMBABEL_STORE` | the built-in engine, in the data folder |

`--workspace` is the folder your projects are read from, read-only. A project in it is named by its
path, or by its folder name relative to the workspace.

`--store` keeps the graph in a database you run: `neo4j://user@host[:7687][/database]` or
`falkordb://host[:6379][/graph]`. The password comes from `EMBABEL_STORE_PASSWORD`, never the URL.

To read a project's Maven build, it reads your own `~/.m2/repository` first and never writes to it,
so what your builds already resolved is not downloaded again.

`--world` starts a new world from another repository. It applies only when the data folder has no
world yet, so give a different world its own `--data` folder. Code mode runs TypeScript and
JavaScript; Python scripts need a runtime the Docker appliance carries and this does not yet.

For private repositories, set `GH_TOKEN` before starting.

### What you need

JBang. It fetches Java 25 itself if you do not have it. About 2 GB of memory.

### Your own realms

Your world is in `<data>/embabel/assistant/users/dev/default`. Add realms to its
`config/realms.yml`; they load beside the Spring ones.
