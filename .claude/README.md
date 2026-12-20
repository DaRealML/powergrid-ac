# Claude tooling for this fork

Every commit on `ac-implementation` is written by Claude (Claude Code). This folder holds the
project-specific instructions it works from. They are committed so the rules travel with the code;
none of it is needed to build or play the mod.

## Skills (`skills/`)

| Skill | Use when |
|---|---|
| `powergrid-dev` | **Any** work in this repo. The rulebook: traps that have cost a release, simulation conventions, testing, kernel-style committing, releasing, running many agents. Read it first |
| `powergrid-smoke` | After touching block entities, behaviours, packets or commands. Boots the dev dedicated server, `setblock`s every block id, `save-all`, restarts, scans the log (`scripts/smoke-server.sh`) |

## Agents (`agents/`)

Read-only unless stated.

| Agent | Use when |
|---|---|
| `powergrid-reviewer` | Any Java change: inherited-default traps, client/server separation, construction order, NBT persistence, config read at point of use, kernel conformance |
| `powergrid-physics-reviewer` | Any simulation change: sub-tick rates, whole-cycle RMS, aliasing at 20/40/60 Hz, theta-method, one shaft one angle, units, signs. Demands a test that fails on the old code |
| `powergrid-security-reviewer` | Packets, commands, NBT, config parsing, build/publish config: server-side validation, size bounds, permission levels, no client classes linked from server code, no secrets |
| `powergrid-test-author` | Writing JUnit 5 tests with `TestHelper.Network` / `PhasorFit`; proves each fails on the broken code first. **Writes files and runs gradle** |
| `powergrid-commit-checker` | Before every commit: staged diff and draft message against the kernel coding-assistants style. Runs only `git diff --cached` |
| `powergrid-release-checker` | Before every release: suite green, jar built, tag numbering, prerelease flag, target repo, honest notes. May build; changes nothing else |

## Running the review lenses

Every agent branch gets three independent lenses before it is merged (see `powergrid-dev`,
"Running many agents at once"):

| Lens | Agents | Passes when |
|---|---|---|
| Correctness | `powergrid-reviewer`, plus `powergrid-physics-reviewer` for sim changes | No unresolved finding |
| Mutation | `powergrid-test-author` | Each guarding test was seen failing with the fix reverted |
| Conformance | `powergrid-commit-checker` | Subject, 75-column body, `Fixes:` tag, lone `Assisted-by: LLM` trailer, files staged by name |

Ask Claude to run a lens on a branch (for example "run powergrid-reviewer on
`ac-implementation..ws/<name>`"); `/agents` lists what is installed. Run independent lenses in
parallel, but only one gradle invocation per worktree at a time. Add `powergrid-security-reviewer`
whenever a change touches a packet, a command or NBT read from the network.

## What is not here

The local guard rails are **not shipped**. They live in the parent folder of this checkout
(`.claude/settings.json` and five `hookify.*.local.md` rules) and only load when a session starts
there. They block staging everything, staging the `cs_CZ`/`cs_cz` lang collision, pushing upstream
`origin`, `gh` release/PR commands aimed at any repo but this fork, and forbidden commit trailers,
and they deny ECC agents that the project agents replace. Per-user memory is also local.

Push and publish rules are stated once, in `powergrid-dev`, section Releasing: the fork's own
remote only, never `origin`.
