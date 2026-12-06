# Version matrix spike (2026-12-06) — latest JE + LTS targets

Status: T-028 spike result. Read-only: no build matrix changes were made yet.
Owner decision being served: 5-file matrix (Paper merged, Fabric x2, NeoForge x2).

## Facts (verified live)

| Item | Value | Evidence |
|---|---|---|
| Latest JE release | **26.3** (snapshot 26.4-rc-1) | Mojang `version_manifest_v2.json` |
| MC 26.3 Java | **Java 25** (`java-runtime-epsilon`, majorVersion 25) | 26.3 version JSON from piston-meta |
| Paper 26.3 build | **273** (STABLE), 55,322,066 B | Fill v3 `projects/paper/versions/26.3/builds/latest` |
| NeoForge 26.3 | **26.3.0.119** (latest overall) | maven.neoforged.net metadata |
| Fabric loader 26.3 | **0.20.1** (stable) | meta.fabricmc.net `versions/loader/26.3` |
| Fabric mappings 26.3 | **Yarn: none; intermediary 0.0.0** -> Fabric uses Mojang official mappings | meta yarn list stops at 1.21.11 |
| Fabric API 26.3 | **0.153.1+26.3** (latest overall 0.169.0+26.4) | fabric-api maven metadata |
| Loom | latest stable **1.19.7** (alpha 1.20.0-alpha.36) | fabric-loom maven metadata |
| ModDevGradle | latest **2.0.149** | moddev plugin metadata |
| LTS trio (still valid) | Paper 1.21.1 build 133, Yarn 1.21.1+build.3, loader 0.16.5, Fabric API 0.107.0+1.21.1, NeoForge 21.1.77, JDK 21 | v0.3/v0.4 builds + this session |

Bedrock: no public version-manifest API used here; Phase 4 keeps "current major
only" and will pin the exact BDS version when the bridge lands.

## Paper dual-version compat test (26.3)

- Ran Paper 26.3-273 under Temurin 25.0.5.1 with `mc-ai-mcp-paper-0.4.0.jar`
  (built against paper-api 1.21.1): plugin **loads** (`Loading server plugin
  mc-ai-mcp v0.4.0`) and the jar/classpath links, but **enable fails**:
  `UnsupportedOperationException: You are trying to call JavaPlugin#getCommand on a
  Paper plugin during startup ... Paper plugins do not support YAML-based command
  declarations` at `PaperPlugin.onEnable` (getCommand("aibuild")).
- paper-api 1.21.1 already ships `JavaPlugin#getLifecycleManager` and
  `io.papermc.paper.command.brigadier.Commands` (bytecode check), so one jar can
  register `/aibuild` through the Brigadier/lifecycle API for both 1.21 and 26.3,
  removing YAML commands.
- Verdict: **conditional GO for the 5-file plan** — requires a Paper command
  registration migration task (T-031); everything else up to command setup loaded
  on 26.3 without class errors (full smoke must run after the migration).

## Breaking-change list (adapter impact)

| Area | Change | Impact |
|---|---|---|
| Paper commands | YAML command declarations removed for Paper plugins; `getCommand` throws | Move `/aibuild` to lifecycle/Brigadier registration in the shared plugin (T-031) |
| Fabric mappings | Yarn ends at 1.21.11; 26.3 uses Mojang official mappings (intermediary 0.0.0) | New Fabric 26.x source variant on Mojang names (shares shape with NeoForgeWorldOps); Loom `officialMojangMappings()` |
| Toolchain | MC 26.3 needs Java 25; Loom 1.19.7, MDG 2.0.149, likely Gradle 9.x | Repo must upgrade the Gradle wrapper + toolchain while still building 1.21 targets (verify Loom 1.19/MDG2 still build 1.21.1) |
| MC internals | Unknown 26.x registry/heightmap/command/tick changes | Verify when porting WorldOps/commands; keep pure logic shared |
| Blueprint | world format/version bump | Existing template JSON (op-based, name ids) is version-neutral; re-paste into 26.x worlds only |

## Go / no-go

| Target | Verdict |
|---|---|
| Paper 1.21.x (LTS) | GO — current build, no change |
| Fabric 1.21.1 (LTS) | GO — current build, no change |
| NeoForge 21.1.x (LTS) | GO — current build, no change |
| Paper 26.3 (single Paper jar with 1.21.x) | **GO — T-031 verified**: same jar enabled on Paper 26.3 build 273 (JDK 25), embedded :8882, initialize 2025-06-18, 15 tools, fill+compose+save => 208-op hut, queue 0, `/aibuild status` via RCON, zero breaking-API errors; same jar also verified on Paper 1.21.1, Spigot 1.21.1, Folia 1.21.4 (T-029/T-030) |
| Fabric 26.3 | CONDITIONAL GO — Mojang-mapping variant, Loom 1.19.7, JDK 25, Gradle upgrade |
| NeoForge 26.3 | CONDITIONAL GO — MDG 2.0.149, NeoForge 26.3.0.119, JDK 25, Gradle upgrade |

## Follow-up tasks (to add after owner confirms)

- T-031 Paper dual-version verification: DONE (Paper 26.3 + 1.21.1 + Spigot + Folia with one jar; command registration migrated in T-030).
- T-032 Toolchain upgrade spike: Gradle 9.x + Loom 1.19.7 + MDG 2.0.149 still building 1.21.1 targets; then add 26.3 build targets (Fabric/NeoForge, Mojang mappings for Fabric 26.x) and release v0.5.0 with the 5-file matrix.
- Note: the published v0.4.0 jars predate the Spigot/Folia/Brigadier fixes; v0.5.0 will ship them together with the 26.x targets.

## 1.21.11 evidence (T-032, supplementary)

- Paper **1.21.11** build **132** (STABLE) and Folia **1.21.11** build **14**
  (STABLE) downloaded from Fill v3; Spigot **1.21.11** built with BuildTools
  (CraftBukkit 4598-Spigot, API 1.21.11-R0.2).
- Same plugin jar (0.4.0 source) enabled on all three under loopback binds; each
  smoke ran initialize -> 15 tools -> fill_box + compose_zone(2) + save_template
  => 208-op hut template (bricks 64 / oak 80 / dark oak 64), queue depth 0,
  `/aibuild status` via RCON, zero NoSuchMethod/NoClassDef/UnsupportedOperation/
  IllegalStateException hits. Artifacts under `.gate/t031b/`.
- Conclusion: Paper-family range widened to **1.21.1 .. 1.21.11** verified
  (Paper, Spigot) and **1.21.4 + 1.21.11** for Folia.

## Toolchain spike result (T-033)

- Gradle wrapper upgraded **8.10.2 -> 9.9.3**, shadow **8.3.3 -> 9.6.1**,
  fabric-loom **1.7.4 -> 1.19.7**, ModDevGradle **1.0.23 -> 2.0.149**.
- Hard requirement discovered: **Loom 1.19.7 runs only on a Java 25 Gradle JVM**
  (artifact metadata: "requires at least JVM runtime version 25"). The daemon now
  runs on Temurin 25 while each module keeps `toolchain 21`; the full
  `gradlew build` (common 24 tests, core 46 tests, paper shadowJar, fabric
  remapJar, neoforge jar) is green on the new toolchain.
- CI installs JDK 21 + 25 (25 last so the launcher JVM is 25) and
  `gradle.properties` exports `JAVA_HOME_21_X64,JAVA_HOME_25_X64` for toolchain
  discovery. Local machines set `org.gradle.java.home` in
  `GRADLE_USER_HOME/gradle.properties` (not committed).
- Next (T-034/T-035): port Fabric to Mojang mappings + NeoForge 26.3 target, then
  26.x runtime smokes and v0.5.0 five-file release.

## Fabric 26.3 result (T-035)

- MC 26.x is unobfuscated: **no mappings** in the Loom build (template-verified;
  version JSONs ship no client/server mappings, server jar contains official
  class names). Module `platform-fabric26` uses the new Loom plugin id
  `net.fabricmc.fabric-loom` 1.19.7 and toolchain 25.
- Fabric API for 26.3 (0.153.1+26.3) is currently broken (its own mixins fail on
  26.3: changed bed rules/signature drift), and 0.169.0+26.4 hard-depends MC 26.4.
  The adapter therefore runs **loader-only**: a small MinecraftServer mixin
  (tickServer TAIL first-tick init, stopServer HEAD teardown) drives lifecycle and
  registers `/aibuild` via `MinecraftServer#getCommands().getDispatcher()`.
- Verified on Fabric 26.3 server (loader 0.20.1, JDK 25, no Fabric API): mod
  loaded, embedded :8888, initialize 2025-06-18, 15 tools, fill+compose(2)+save =>
  f26-hut 208 ops, queue 0, zero breaking errors. Artifacts .gate/t035.

## NeoForge 26.3 result (T-036)

- Module `platform-neoforge26`: ModDevGradle 2.0.149 + NeoForge 26.3.0.119,
  toolchain 25. The existing NeoForge adapter is already Mojmap; 26.3 only needed
  the same renames as Fabric 26.3 (`Identifier`, `PermissionSet`/`COMMANDS_GAMEMASTER`,
  registry `Optional<Holder>`). NeoForge event packages were unchanged.
- Verified on the real NeoForge 26.3.0.119 server (JDK 25, loopback :25610,
  embedded :8889, config/mc-ai-mcp): mod loaded via ModLauncher, initialize
  2025-06-18, 15 tools, fill+compose(2)+save => nf26-hut 208 ops, queue 0. The only
  log noise is Netty kqueue/epoll native classes missing on Windows (pre-existing,
  unrelated to the mod). Artifacts .gate/t036.

## v0.6.0 final matrix — 7 files (decided 2026-12-06)

Owner decisions folded in: merge 26.2 into 26.X, additionally include 26.1,
ship the full 7-file set with the new naming scheme.

| Loader | File | Runs on |
|---|---|---|
| Paper (1 jar) | `mc-ai-mcp-paper-v0.6.0.jar` | 1.21.1 / 1.21.11 / 26.3 (+ Spigot, Folia) |
| Fabric | `mc-ai-mcp-fabric-1.21.1-0.6.0.jar` | 1.21.1 (LTS, old-style name) |
| Fabric | `mc-ai-mcp-fabric-1.21.X-v0.6.0.jar` | 1.21.x series (built on 1.21.11) |
| Fabric | `mc-ai-mcp-fabric-26.X-v0.6.0.jar` | MC 26.1–26.3 (built on 26.3, range `>=26.1 <26.4`) |
| NeoForge | `mc-ai-mcp-neoforge-1.21.1-0.6.0.jar` | 1.21.1 (LTS, old-style name) |
| NeoForge | `mc-ai-mcp-neoforge-1.21.X-v0.6.0.jar` | 1.21.11 (NF 21.11.48) |
| NeoForge | `mc-ai-mcp-neoforge-26.X-v0.6.0.jar` | MC 26.1–26.3 (built on NF 26.3, ranges `[26.1.0,)` / `[26.1,26.4)`) |

Naming rule: `v` before the version marks a series jar (built on the latest patch
of the series); files without `v` are exact-target builds (LTS 1.21.1).

### 26.X merge evidence (2026-12-06, .gate/v06-evidence-*.json)

One jar per loader, built against 26.3, smoked with the embedded JSON-RPC flow
(initialize → session_start → fill_box/set_block → drain to depth 0 → heightmap →
save_template, 15 tools):

| Server | Loader | Result |
|---|---|---|
| 26.1.2 | Fabric (loader 0.20.1) | SMOKE_OK |
| 26.2 | Fabric | SMOKE_OK |
| 26.1.2 | NeoForge 26.1.2.130 | SMOKE_OK |
| 26.2 | NeoForge 26.2.0.95 | SMOKE_OK |
| 26.3 | Fabric / NeoForge | verified earlier (T-035/T-036) |

### Mod series split evidence

1.21.11 Yarn removed `ServerCommandSource.hasPermissionLevel(int)`; the 1.21.2+
API is `src.getPermissions().hasPermission(new Permission.Level(PermissionLevel.GAMEMASTERS))`
(Mojmap/NeoForge 1.21.11: `src.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)`).
Fabric/NeoForge jars build+remap per MC version, so each series has its own
module; the shared adapter sources live in `src/shared/java` with only the
commands class swapped per target.

Fabric 1.21.X jar smoke on real Fabric 1.21.11 server: SMOKE_OK
(.gate/v06-evidence-fabric1.21.11.json).

## Packaging rules update (2026-12-06, owner)

- All release filenames get `v` before the version (no more no-`v` LTS style):
  `mc-ai-mcp-<loader>-<mc>-vX.Y.Z.jar`.
- Release notes tables: group paper -> bedrock -> fabric -> neoforge; within a
  group, oldest supported MC version first, newest last.
- Bedrock v1 is BDS-only (server-net is dedicated-server-only).
