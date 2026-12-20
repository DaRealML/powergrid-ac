---
name: powergrid-smoke
description: Boot the PowerGrid dev dedicated server, /setblock every powergrid block, save, restart and scan both logs - the one automated test that reaches block entities, behaviours, registration and server-only class loading. Use after any change to a block entity, a behaviour, a packet, registration or construction order, and before every release. Also use when a player reports a crash on placing or loading a block.
---

# powergrid-smoke

Automates the manual dedicated-server procedure in `powergrid-dev` (Testing). The headless
JUnit suite cannot load a block entity; this can. It found nothing new on its first clean run
(2026-12-20, 78 ids), so a FAIL here is news.

## Run it

```bash
cd /g/Claude/power-grid-ac/PowerGrid
.claude/skills/powergrid-smoke/scripts/smoke-server.sh
```

| | |
|---|---|
| Runtime | about 2 minutes when Java is already compiled (111 to 130 s measured); a cold compile adds to boot 1 |
| Exit code | `0` PASS; `1` the mod misbehaved; `2` the run failed (boot timeout, gradle failure, a server already running). A boot that dies is scanned first: an ERROR/FATAL record or a new crash report makes it `1`, so the `ModPackets` construct failure is not mistaken for `2`. Still read `bootN.out` on a `2` |
| Limits | 15 min total, 7 min per boot (`SMOKE_TOTAL_LIMIT`, `SMOKE_BOOT_LIMIT`, `SMOKE_TICK_WAIT` env overrides). Gradle dying ends the boot at once, not at the limit |
| Test hooks | `SMOKE_TASK` (a bogus task tests the fail-fast path), `SMOKE_GRADLEW` (a fake launcher tests the boot-failure scan) |
| Output | `logs/smoke/<stamp>/summary.txt`, plus `bootN.out` (full console), `bootN.findings`, `place.txt`, `tick1.txt`, `reload.txt` |
| Gradle | It runs `./gradlew :forge:runServer` twice. **One gradle per checkout**: do not run it beside another build here |

It writes only gitignored paths: `logs/` (`.git/info/exclude`) and `forge/run/` (`run/` in
`.gitignore`). If `forge/run/eula.txt` lacks `eula=true` it writes it (standard dev step).

## What it does

1. Boot 1, wait for `Done (`. `forceload` an area at x/z 7..41, y 120; poll `execute if loaded`.
2. Stone floor at y 119, clear y 120..123 with air (removes the previous run's blocks), then one
   `setblock` per id in `forge/src/main/generated/assets/powergrid/blockstates/*.json`, 4 blocks
   apart so neighbours never touch. Each setblock and check is preceded by `say smoke:<phase>:<id>` so a
   result line maps back to its id.
3. Wait 10 s of ticks, `execute if block` each one, `save-all flush`, `stop`.
4. Boot 2 on the same world, wait 10 s, `execute if block` each one again, stop.
5. Scan the console of both boots up to `stop`: every ERROR/FATAL record and any record whose
   stack trace names `patryk3211` is a finding. Check `forge/run/crash-reports` for new files.

The JVM never exits after `stop` (other dev mods leave non-daemon threads). The script kills it
after 15 s, but **only** java.exe processes that appeared after its own launch, whose command
line has `TransformerRuntime` and this checkout's path. It refuses to start if one already runs.
On a timeout it keeps looking for a late server JVM for 30 s, then kills its own gradlew client.
The Gradle daemon it starts stays up and expires on its own; that is not a server.

## Reading the summary

| Line | Meaning |
|---|---|
| `setblock failures` | id rejected or `setblock` threw. Fails |
| `gone ... expected` | the four blocks below, which remove themselves when placed alone |
| `gone ... unexpected` | any other block missing after 10 s of ticks. Fails |
| `missing after reload` | present at save, gone after boot 2: persistence or load bug. Fails |
| `N finding(s)` | non-benign ERROR records or powergrid traces; first 40 lines printed. Fails |

Blocks that vanish by design: `carbon_pile` (needs a `carbon_pile_coil` below, turns to coal),
`device_connector` (destroyed without an `IAcceptConnector` it faces), `nether_transformer`
(`updateShape` returns air without a nether portal), `factory_light_light` (helper block of
`factory_light`). If you add another, extend `EXPECTED_GONE` in the script with the reason.

## Known-benign log lines (filtered and counted, not failing)

| Line | Why it is benign |
|---|---|
| `Native backend failed to load` + `UnsatisfiedLinkError: no powergridNative7` | `native/` is not built here and not bundled; JavaMNA takes over |
| `Selected backend 'NATIVE' is not supported` | same fallback; seen on the client, filtered if it appears |
| `RuntimeDistCleaner ... ClientLevel for invalid dist DEDICATED_SERVER` **immediately followed by** mixin `Error loading class: .../ClientLevel` | Sable's `LevelsMixin` (dev-only runtime mod) also targets `ClientLevel`; 12 per boot |

The same `ClientLevel` ERROR **without** that mixin line is the `ModPackets` trap from
`powergrid-dev` and is reported. WARN records with traces from other mods are counted only.

## What it cannot cover

- No client: no rendering, no ponder, no config screen, no client-only class paths.
- No player: no right-click, no wrench, no sliders/value boxes, no item placement logic
  (`getStateForPlacement`), no `getPlayerOrException()` path.
- No circuits: blocks stand alone, so no current flows and no solver island is exercised.
- Default block states only; multiblocks (generators, transformers) are not assembled.

A PASS means every block places, ticks, saves and reloads on a dedicated server without an
error. It says nothing about the numbers; that is the JUnit suite's job.
