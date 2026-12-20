---
name: powergrid-dev
description: Develop the PowerGrid AC fork - a Minecraft 1.21.1 NeoForge mod built on Create 6 that simulates an electrical grid. Use for ANY work in power-grid-ac/PowerGrid - writing or changing Java, adding a block entity behaviour, touching the solver or the multimeter, adding translations, running the tests, committing, building the jar, or publishing a release. Also use when a player reports a bug in game, because the traps listed here are the ones that have actually bitten and none of them can be caught by the test suite.
---

# powergrid-dev

A prototype fork of [patryk3211/PowerGrid](https://github.com/patryk3211/PowerGrid) that adds
alternating current to a mod whose simulation was entirely direct-current. Every commit is
AI-written; no human has reviewed it.

| | |
|---|---|
| Path | `G:\Claude\power-grid-ac\PowerGrid` (Git Bash: `/g/Claude/power-grid-ac/PowerGrid`) |
| Branch | `ac-implementation`. Forked from `4acf0805` (upstream 0.6.1); upstream 0.6.2 for 1.21.1 (`0938be06`) merged in at `4036bf5c`. Update by merging upstream's `architectury-1.21.1/dev` tip, never by rebasing (published tags hang off this history) |
| Publish to | remote **`private`** = `DaRealML/powergrid-ac` (public repo). **Never push `origin`** — that is upstream |
| Stack | Minecraft 1.21.1, NeoForge, Create `[6.0.9,6.1.0)`, Architectury 13.0.8+. Java 21. Fabric is not built |
| Design doc | `docs/AC.md` — every decision with the measurement behind it. **Read the section you are about to touch, and update it when you change behaviour** |

## Before writing Java: read the class you are extending

Rule 1 of the workspace is "never invent an API". In this project the expensive failures were
not wrong signatures — they were **inherited defaults that are only safe when one instance
exists**. Before subclassing anything from Create, read its **persistence, identity and
networking** methods in Create's own source:

```bash
J=$(find ~/.gradle/caches/modules-2 -name "create-1.21.1-*-sources.jar" | grep -v slim | head -1)
unzip -l "$(cygpath -w $J)" | grep -i "ScrollValueBehaviour\|ValueSettings"
unzip -o -j "$(cygpath -w $J)" "com/simibubi/create/foundation/blockEntity/behaviour/ValueSettingsBehaviour.java" -d /tmp/create
```

## Traps that have already cost a release

Each row was found by a player in game, not by a test. **Add a row when a new one bites.**

| Trap | What actually happens | Do this |
|---|---|---|
| Two `ScrollValueBehaviour`s on one block entity | Both write NBT key `"ScrollValue"`; each reads the other's value back, live, because the same compound is synced to the client | Override `read`/`write` with a distinct key per behaviour |
| `ValueSettingsBehaviour.netId()` | Defaults to `0`; the server applies an incoming setting to the **first** behaviour whose id matches, so every click lands on one slider | Override `netId()` per behaviour |
| `getClipboardKey()` | Defaults to `"Settings"` for all of them | Override per behaviour |
| New translation key | `lang/default/*.json` is **not** what ships. The jar carries the datagen output | Add the key to `forge/src/main/generated/assets/powergrid/lang/en_us.json` **and** `en_ud.json` (upside-down; copy glyphs from an existing entry) |
| Config read in `buildCircuit` | The component keeps the copy, so changing the setting in game does nothing until the block is replaced or the world reloads | Read config **at the point of use**, null-guarded like `AcSampling.configuredMaxSubTicks()` |
| Two value boxes on one face | A side face is 10x12 px and Create hit-tests a box as a sphere of `scale/2` = 4 px radius, so they overlap | One box per face (`getClockWise()` / `getCounterClockWise()`) |
| `git add -A` | Sweeps in whatever else is dirty: `runData` rewrites every generated file with LF endings, and until the 0.6.2 merge `cs_CZ.json`/`cs_cz.json` collided on Windows | Stage files by name, always. A merge whose upstream side deletes a file that differs only in case from one you keep may still trip over it: `git checkout` the file git complains about, merge, then `git checkout` its twin |
| A coil built with `connectCoil()`/`new LRSeriesWire(...)`, or a capacitor/inductor outside the circuit-board component system | The wire itself models stored energy correctly (current or voltage persists between sub-ticks), but nothing saves that state to NBT by default — it silently resets to zero on every chunk reload unless the owning block entity's `read`/`write` explicitly round-trips it | Add a field, load it in `read`, apply it with `wire.setCurrent(...)` in `buildCircuit` then zero the field (so a later rebuild with no fresh `read` cannot clobber live state), and save `wire.current()` in `write`. `WindingBlockEntity` already does the full version (`setCurrent(I, Vprev)` + `getVprev()`, preserving the theta-method history term too); every other coil-having block entity was missing this until it was audited and fixed for all 13 of them at once |
| A packet handler (or any class a server links) reading `mc.level` / `mc.player`, or any other client-typed field or method | The JVM verifier loads `ClientLevel` to check it is assignable to `Level`, and does so while the packet is *linked* -- when `ModPackets` registers it -- so a dedicated server refuses (`Attempted to load class ... ClientLevel for invalid dist DEDICATED_SERVER` at `ModPackets.<clinit>`) and the whole mod fails to construct. Singleplayer never shows it | Go through `ClientSideAccess.world()` / `.player()`, a class a server never loads. `PacketsStayServerSafeTest` pins this for `network.packets`; anywhere else, boot the dev server (see Testing) |
| A field read in `buildCircuit()` that is set after `super.addBehaviours()`, or declared with an initialiser | `ElectricBehaviour`'s constructor calls `buildCircuit()` from inside `super(...)`, before this class's field initialisers run. A field assigned after `super.addBehaviours()` is still null, an initialiser-declared array/object is null, and placing the block throws a `NullPointerException` (spark gap since `466abad5`, modular display since ac.11) | Build the behaviour *before* `super.addBehaviours()` and add it to the list after; leave state `buildCircuit` reads without an initialiser and reach it through a lazy accessor. `/setblock` every block on the dev server to find these |

Live config knobs are read per tick (`multiTicks`, `integrationTheta`, `parallelIslands`/
`parallelIslandsMinCount`/`parallelIslandsThreads` in `WorldNetworks.preTick`), on reload
(precisions, smoothing alphas) or per query (`seriesWireOptimization`). If you add one, say where
it is read.

## Simulation conventions

- **Sub-ticks.** An island with an AC source subdivides the 50 ms world tick; each component asks
  for a rate through `ISubTickRate.requiredSubTicks()` and `AcSampling.subTicksFor()` rounds it to
  a power of two, capped by `acMaxSubTicks`. Networks solve in `SERVER_LEVEL_PRE`, **before** any
  block entity ticks — so a rotor's speed is constant across a whole solve.
- **Never measure RMS over one world tick.** A tick is 0.23 of a cycle at 4.5 Hz and the RMS of a
  part cycle swings more than two to one. Wires smooth it into `lastRmsCurrent()`; tests use a
  sliding whole-cycle window; the meter uses `MultimeterTrace.wholeCycleRms`.
- **Reactive branches integrate with the theta-method**, `theta = 0.55` — see `docs/AC.md` §3.14.
  Backward Euler put a motor coil 37 degrees out of phase.
- **One shaft, one angle.** `RotorBehaviour` owns the shaft angle; every alternator winding reads
  it through `IRotor.getShaftAngle()` and adds its own elapsed time. Private integrators drift.
- Sampling a waveform once per world tick aliases at 20, 40 and 60 Hz exactly. That bug class has
  been fixed in wires, gauges, motors, transformers and the variac — check it in anything new.

## Testing

`src/test/java/org/patryk3211/electricity/`, JUnit 5, no Minecraft. `TestHelper.Network` builds a
real solver island; `PhasorFit` fits magnitude and phase without using the meter's own code.

```bash
./gradlew test --rerun          # whole suite, forced
./gradlew compileJava           # includes the forge subproject
./gradlew :forge:remapJar       # jar at forge/build/libs/powergrid-mc1.21.1-<mod_version>.jar (0.6.2)
```

`./gradlew build` names it `...-<mod_version>-<8-char HEAD sha>.jar` instead: `build.gradle` rewrites
`version` when the `build` task is configured (read from `build.gradle`, not run). The lookup
assumes `.git` is a directory holding a loose ref file, so in a worktree (where `.git` is a file)
or with a packed ref the name stays plain.

- **A passing new test proves nothing until you have seen it fail.** Break the thing it guards —
  make the mock return the old value — run it, confirm it fails, restore. Do this every time.
- **What no test can reach:** block entities, behaviours, sliders, rendering, the config screen,
  networking. Anything there is unverified until a player says otherwise, and commit messages and
  release notes must say so.
- **The dedicated server is a test target the headless suite cannot be.** Use the
  `powergrid-smoke` skill: it boots `:forge:runServer`, `setblock`s every block id, `save-all`s,
  restarts and scans the logs. It found server-only and construction-order crashes that the
  466-test suite (ac.15) had missed, and on the 0.6.2 merge an upstream design-table crash on
  chunk load that 480 green tests could not reach. Console commands have no player, so they
  must never call `getPlayerOrException()`.
- Throwaway probes are fine — write one, run it, read the numbers, **delete it**. Keep the test
  only if it pins something.

## Committing

Linux kernel coding-assistants style, which the whole branch follows:

- Subject `subsystem: what changed`, lower case, no full stop.
- Body wrapped at **75 columns**, explaining *why* and stating what could not be verified.
- `Fixes: <12-char sha> ("<subject>")` when fixing a known commit.
- Trailer is exactly `Assisted-by: LLM`. **Never** `Signed-off-by`, never `Co-Authored-By`.
- Commit at working checkpoints without asking; stage by name.

## Releasing

Standing authorisation: push, build and publish without asking. Never to `origin`.

```bash
./gradlew test --rerun && ./gradlew :forge:remapJar
V=$(sed -n 's/^mod_version=//p' gradle.properties)    # 0.6.2
cp forge/build/libs/powergrid-mc1.21.1-$V.jar /tmp/powergrid-mc1.21.1-$V-ac.N.jar
git push private ac-implementation
"/c/Program Files/GitHub CLI/gh.exe" release create v$V-ac.N \
  "/tmp/powergrid-mc1.21.1-$V-ac.N.jar#powergrid-mc1.21.1-$V-ac.N.jar (NeoForge)" \
  -R DaRealML/powergrid-ac --target "$(git rev-parse HEAD)" \
  --title "..." --notes-file /tmp/notes-ac.N.md --prerelease
```

- Tags are `v<mod_version>-ac.N`: the prefix follows the upstream version the jar carries
  (`v0.6.1-ac.2`..`ac.16`, then `v0.6.2-ac.17`), and N keeps counting across upstream updates so
  "ac.N" names one release. Find the last with `git tag --list 'v*-ac.*' --sort=-v:refname`.
  Always `--prerelease`. `--target` needs the **full** sha.
- `mod_version` in `gradle.properties` stays at upstream's value so addon version ranges match.
- Release notes: what changed, what a player must re-check after updating, and **what is not
  verified in game**. Tell them the native solver is not bundled and the log line
  `Selected backend 'NATIVE' is not supported` is expected.

## Honesty

This mod's value is that its numbers are right. State what was measured, quote the real figure,
and say plainly when something was reasoned rather than run. "I could not verify this" is a
finished answer; confident prose over a guess is not.

## Running many agents at once

Worktrees, one per agent, so their gradle builds do not fight over one build directory. Create them
short and near the repo: `git worktree add -b ws/<name> /g/Claude/power-grid-ac/wt-<name> HEAD`.

| Trap | What happens | Do this |
|---|---|---|
| Removing a finished worktree | Plain `git worktree remove --force` fails with "Filename too long" on the deep build directories | `git -c core.longpaths=true worktree remove --force ../wt-<name>` (removed eight worktrees cleanly on 2026-12-20; `--force` because of the `cs_CZ.json` phantom). A worktree whose directory is already gone: `git worktree prune` |
| A workflow script file | The Workflow tool rejects CRLF ("control characters") and any path outside the working directory | Write it LF, under `PowerGrid/logs/`. Python `write_text` on Windows converts to CRLF: write bytes |
| A backslash-n inside a JS string written from a Python heredoc | Becomes a real newline and the script will not parse | Build the backslash with `chr(92)`, or use the Write tool |
| A usage limit mid-run | Agents fail with "session limit"; work is lost unless committed | Tell every agent to commit each unit the moment its tests pass, and put what was left behind in a RESUME notice when retrying |
| Two agents editing `docs/AC.md` | Merge conflicts | Give each a different anchor section, then integrate with `git cherry-pick <base>..<branch>` (a fast-forward merge for the first) |
| A worktree of a commit before the 0.6.2 merge | `lang/cs_CZ.json` or `cs_cz.json` shows as modified (upstream tracked both until 0.6.2 deleted `cs_CZ.json`) | Never stage it; it blocks `git rebase` and `git merge` until `git checkout` restores it |
| Timing on a busy machine | Other agents are compiling | Trust counters (Newton iterations, refactorisations) and ratios inside one JVM run, not absolute milliseconds |
| A Workflow agent's starting shell directory | It can inherit the coordinator's last-used cwd (e.g. still sitting in a sibling worktree), and an agent may mistake that for an assigned identity and refuse to work, believing another agent already owns the directory it woke up in | Tell it explicitly: the starting directory is an artifact of how it was launched, not a signal; its FIRST command should `cd` into its actual assigned worktree and verify the branch, then proceed — nothing else is using that worktree unless the brief says so |

Review every agent branch with three independent lenses before merging: correctness, mutation
(break the code, confirm the tests fail) and conformance (commit style, scope, this table). The
mutation lens found an unguarded newest-sample bug in the multimeter that 26 green tests missed.

## Agents, ECC and guard rails

Project agents live in `.claude/agents/`. All are read-only except where stated. A session
rooted in `G:\Claude\power-grid-ac` does **not** load agents from this nested folder (seen
2026-12-20: "Agent type not found"); it sees them only through a directory junction
`G:\Claude\power-grid-ac\.claude\agents` pointing here (workspace README, "Working with Claude").

| Agent | Use it when |
|---|---|
| `powergrid-reviewer` | Any Java change: inherited-default traps, client/server separation, construction order, NBT persistence, config read at point of use, kernel conformance |
| `powergrid-physics-reviewer` | Any sim change: sub-tick rates, whole-cycle RMS, aliasing at 20/40/60 Hz, theta-method, one shaft one angle, units, signs. Demands a test that fails on the old code |
| `powergrid-security-reviewer` | Packets, commands, NBT, config parsing, build/publish config: server-side validation, size bounds, permission levels, no client classes linked from server code, no secrets |
| `powergrid-test-author` | Writing JUnit 5 tests with `TestHelper.Network` / `PhasorFit`; shows each one fail on the broken code first. Writes files and runs gradle |
| `powergrid-commit-checker` | Before every commit: staged diff and draft message against **Committing**. Read-only: `git diff --cached`, `git log` for house style and `Fixes:` shas |
| `powergrid-release-checker` | Before every release: everything under **Releasing**. May build; changes nothing else |

The three review lenses above map onto them: **correctness** = `powergrid-reviewer` +
`powergrid-physics-reviewer`, **mutation** = `powergrid-test-author`, **conformance** =
`powergrid-commit-checker`. Dedicated-server checks go through the `powergrid-smoke` skill.

| ECC | Why |
|---|---|
| **Use:** `gateguard` (env-tuned), `hookify`, `ecc:planner`, `/plan` (inline), `ecc:code-explorer`, `ecc:code-reviewer`, `ecc:pr-test-analyzer`, `ecc:silent-failure-hunter`, `ecc:type-design-analyzer`, `ecc:comment-analyzer`, `santa-method` (as a rubric only), `strategic-compact`, `context-budget`, `model-route`, `cost-report` | They read, plan, advise or block; none commits or pushes |
| **Never:** `santa-loop` | Commits fixes and pushes on a pass |
| **Never:** `pr`, `prp-pr` | Push the branch to `origin`, which is upstream |
| **Never:** `prp-commit` | Stages with `git add -A` when given no target |
| **Never:** `git-workflow`, `orch-*`, `tdd-workflow`, `checkpoint` | Conventional Commits (`feat:`/`fix:`) or checkpoint-named commits, not the kernel style |
| **Denied in settings:** ECC agents `java-reviewer`, `java-build-resolver`, `tdd-guide`, `commit-reviewer`, `security-reviewer`, `build-error-resolver`, `refactor-cleaner`, `performance-optimizer`, `doc-updater`, `e2e-runner` | They assume Spring/Maven, npm/web or Conventional Commits, and some start unrequested full builds. The project agents cover review, tests, commits and releases; the rest have no replacement and are not needed |

**Guard rails** live in `G:\Claude\power-grid-ac\.claude\`: `settings.json` (ECC env tuning; denies
the agents above, `git push origin` and `git add -A`) and five hookify rules
(`hookify.{block-stage-all,block-stage-collision,block-push-upstream,block-gh-outside-fork,block-forbidden-trailers}.local.md`).
They load only when the session **starts in `G:\Claude\power-grid-ac`**, not in `PowerGrid/`.

**Token hygiene.**
- `strategic-compact` at phase boundaries (exploration done, fix landed), never mid-task.
- `model-route`: haiku for mechanical edits such as translations, sonnet for implementation, opus
  for solver design and deep review.
- One gradle invocation per worktree at a time; agents that do not need a build do not run one.

## Performance facts already measured

Three windings at 50 Hz into a six-diode bridge cost 1.1 / 6.9 / 29.9 / 53.1 ms per tick at 8 / 32 /
64 / 128 sub-ticks, against 0.08 / 0.02 / 0.04 / 0.07 ms on a resistor: any nonlinear element
(`ISolverHook`: diodes, BJT, tubes, transmission-line ports) forces the Newton path at every
sub-tick. Keep `acMaxSubTicks` low on islands with one until that is fixed. `ArcWire` and
`NeonBulbWire` are deliberately **not** hooks (`IStaticResidual`), so arcs keep the linear path.
