#!/usr/bin/env bash
# smoke-server.sh - boot the NeoForge dev dedicated server, /setblock every
# powergrid block, save, stop, boot again and scan both logs.
#
# Run from Git Bash:  .claude/skills/powergrid-smoke/scripts/smoke-server.sh
# Exit: 0 pass, 1 the mod misbehaved (findings), 2 the run itself failed
# (boot timeout, gradle failure, a server already running). A boot that dies
# with an ERROR record or a new crash report is a mod failure (exit 1).
# Everything it writes lives in logs/smoke/<stamp>/ (ignored through
# .git/info/exclude) and forge/run/ (ignored by run/ in .gitignore).

set -u

ROOT=$(cd "$(dirname "$0")/../../../.." && pwd)
WINROOT=$(cygpath -w "$ROOT")
RUN="$ROOT/forge/run"
BLOCKSTATES="$ROOT/forge/src/main/generated/assets/powergrid/blockstates"
OUT="$ROOT/logs/smoke/$(date +%Y%m%d-%H%M%S)"
export JAVA_HOME="${JAVA_HOME:-/c/Program Files/Microsoft/jdk-21.0.12.101-hotspot}"

TOTAL_LIMIT=${SMOKE_TOTAL_LIMIT:-900}	# whole run, seconds
BOOT_LIMIT=${SMOKE_BOOT_LIMIT:-420}	# one boot up to "Done (", seconds
TICK_WAIT=${SMOKE_TICK_WAIT:-10}	# let placed blocks tick before checking
TASK=${SMOKE_TASK:-:forge:runServer}	# a bogus task tests the fail-fast path
GRADLEW=${SMOKE_GRADLEW:-./gradlew}	# a fake launcher tests boot-failure scans
X0=8; Z0=8; Y=120; STEP=4; COLS=9	# grid: 4 apart so neighbours never touch

mkdir -p "$OUT"
SUMMARY="$OUT/summary.txt"
say() { echo "$*" | tee -a "$SUMMARY"; }
deadline=$((SECONDS + TOTAL_LIMIT))
left() { echo $((deadline - SECONDS)); }

# Only processes this script started are ever killed: the set of matching
# java.exe PIDs is recorded before each launch and only new ones are touched.
# Match on TransformerRuntime (architectury's launcher JVM), not on the run
# name, see the workspace README datagen section.
server_pids() {
	powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.CommandLine -like '*TransformerRuntime*' -and \$_.CommandLine -like '*${WINROOT}*' } | ForEach-Object { \$_.ProcessId }" | tr -d '\r'
}

stop_win() { powershell -NoProfile -Command "Stop-Process -Id $1 -Force -ErrorAction SilentlyContinue" >/dev/null 2>&1; }
# PID of the gradlew client (MSYS PID; it execs java, so it lives as long
# as the client). Empty until the pipeline has written it.
gradle_pid() { cat "$OUT/gradle.pid" 2>/dev/null; }
gradle_alive() {	# before the PID file exists, fall back on the subshell
	local p; p=$(gradle_pid)
	if [ -n "$p" ]; then kill -0 "$p"; else kill -0 "${GPID:-none}"; fi 2>/dev/null
}
new_server_pids() { comm -13 <(echo "$PRE" | sort) <(server_pids | sort) | tr '\n' ' '; }

GPID=""; NEWPIDS=""; PRE=""
cleanup() {
	local p t gp
	[ -n "$GPID" ] || return 0	# nothing launched: never touch PRE's JVMs
	for p in $NEWPIDS; do stop_win "$p"; done
	p=$(cat "$OUT/tail.pid" 2>/dev/null); [ -n "$p" ] && kill "$p" 2>/dev/null
	# The gradle client returns on its own once its server JVM is gone. A
	# boot that timed out before the server JVM existed has no NEWPIDS, so
	# keep looking for one, still only among JVMs absent before the launch.
	t=$((SECONDS + 30))
	while gradle_alive && [ "$SECONDS" -lt "$t" ]; do
		for p in $(new_server_pids); do stop_win "$p"; done
		sleep 1
	done
	gp=$(gradle_pid)
	if [ -n "$gp" ] && kill -0 "$gp" 2>/dev/null; then
		stop_win "$(cat "/proc/$gp/winpid" 2>/dev/null)"
		sleep 5	# the daemon cancels the build; give a late JVM time to show
		for p in $(new_server_pids); do stop_win "$p"; done
	fi
	kill -9 "$GPID" 2>/dev/null
	rm -f "$OUT/gradle.pid" "$OUT/tail.pid"
	NEWPIDS=""; GPID=""
}
trap cleanup EXIT INT TERM

infra_fail() { say "INFRA FAILURE: $*"; say "Output kept in $OUT"; cleanup; exit 2; }

# A server from this checkout would hold world/session.lock and port 25565.
existing=$(server_pids)
[ -n "$existing" ] && infra_fail "a runServer/runClient/runData JVM from this checkout is already running (PID $existing)"

# The dedicated server refuses to start without eula=true. forge/run is a
# gitignored dev directory, so accepting here is the standard dev step.
if ! grep -qs '^eula=true' "$RUN/eula.txt"; then
	mkdir -p "$RUN"
	printf 'eula=true\n' > "$RUN/eula.txt"
	say "note: wrote eula=true to forge/run/eula.txt"
fi

# On a fresh checkout there is no server.properties yet, and the first boot
# logs "Failed to load properties from file" with a stack trace before it
# writes the defaults, which would read as a finding. An empty file loads as
# all defaults, exactly what that fallback does, without the error.
if [ ! -e "$RUN/server.properties" ]; then
	: > "$RUN/server.properties"
	say "note: created an empty forge/run/server.properties (defaults)"
fi

IDS=$(ls "$BLOCKSTATES" | sed -n 's/\.json$//p')
N=$(echo "$IDS" | wc -l)
pos() {	# index -> "x y z"
	echo "$((X0 + ($1 % COLS) * STEP)) $Y $((Z0 + ($1 / COLS) * STEP))"
}
ROWS=$(((N + COLS - 1) / COLS))
XA=$((X0 - 1)); ZA=$((Z0 - 1))
XB=$((X0 + (COLS - 1) * STEP + 1)); ZB=$((Z0 + (ROWS - 1) * STEP + 1))

cmd() { printf '%s\n' "$*" >> "$CMDS"; }
# Strip CR: the JVM writes CRLF, which breaks end-of-line matching.
clean() { tr -d '\r' < "$LOG"; }
wait_for() {	# pattern seconds -> 0 found, 1 timeout, 2 gradle died
	local t=$((SECONDS + $2))
	[ "$t" -gt "$deadline" ] && t=$deadline
	while [ "$SECONDS" -lt "$t" ]; do
		clean | grep -qE "$1" && return 0
		# Not $GPID: that subshell outlives gradle, blocked on tail -f.
		gradle_alive || { clean | grep -qE "$1" && return 0; return 2; }
		sleep 1
	done
	return 1
}

# --- log scan ---------------------------------------------------------------
# Known-benign records (seen on every boot of this dev environment):
#  native   "Native backend failed to load" + UnsatisfiedLinkError, and
#           "Selected backend 'NATIVE' is not supported": the C solver in
#           native/ is not built here and not bundled; JavaMNA takes over.
#  sable    RuntimeDistCleaner "Attempted to load class .../ClientLevel for
#           invalid dist DEDICATED_SERVER" IMMEDIATELY followed by mixin
#           "Error loading class: .../ClientLevel": Sable's LevelsMixin
#           (dev-only runtime mod) also targets ClientLevel. The same ERROR
#           without that mixin line is the ModPackets trap and is reported.
scan() {	# file -> records: ERROR/FATAL, or any level whose trace names powergrid
	awk '
		function emit(r) { printf "----\n%s\n", r }
		function flush(  trace) {
			if (hdr == "") return
			if (hdr ~ /Native backend failed to load|Selected backend .NATIVE. is not supported/) {
				bn++; hdr = ""; return }
			if (hdr ~ /RuntimeDistCleaner.*ClientLevel for invalid dist/ && body == "") {
				pend = hdr; hdr = ""; return }
			trace = body ~ /\n[ \t]+at / || body ~ /\nCaused by/
			if (lvl ~ /ERROR|FATAL/ || (trace && (hdr body) ~ /patryk3211/))
				emit(hdr body)
			else if (trace) nw++
			hdr = ""
		}
		/^\[[^]]*\] \[[^]]*\/(FATAL|ERROR|WARN|INFO|DEBUG|TRACE)\]/ {
			flush()
			if (pend != "") {
				if ($0 ~ /mixin.*Error loading class: net\/minecraft\/client\/multiplayer\/ClientLevel/) bs++
				else emit(pend)
				pend = ""
			}
			hdr = $0; body = ""
			match($0, /\/(FATAL|ERROR|WARN|INFO|DEBUG|TRACE)\]/)
			lvl = substr($0, RSTART + 1, RLENGTH - 2); next }
		hdr != "" { body = body "\n" $0 }
		END { flush(); if (pend != "") emit(pend)
			printf "#benign native=%d sable=%d\n#otherwarn %d\n", bn, bs, nw }' "$1"
}

# A mod that fails to construct (the ModPackets trap) never reaches "Done (",
# so a boot failure is scanned before it is blamed on the environment.
boot_fail() {	# n reason
	cleanup
	clean > "$OUT/boot$1.scan"
	scan "$OUT/boot$1.scan" > "$OUT/boot$1.findings"
	local nf crashes
	nf=$(grep -c '^----$' "$OUT/boot$1.findings")
	crashes=$(find "$RUN/crash-reports" -newer "$OUT/boot$1.start" -type f 2>/dev/null)
	if [ "$nf" -eq 0 ] && [ -z "$crashes" ]; then
		infra_fail "boot $1: $2; tail of $LOG:
$(clean | tail -30)"
	fi
	say "boot $1: $2, and the log has $nf finding(s): the mod failed, not the run"
	[ -n "$crashes" ] && say "crash reports: $crashes"
	say "--- boot $1 findings (first 40 lines):"
	grep -v '^#' "$OUT/boot$1.findings" | head -40 | tee -a "$SUMMARY"
	say "runtime: ${SECONDS}s; logs in $OUT"
	say "RESULT: FAIL"
	exit 1
}

boot() {	# n
	LOG="$OUT/boot$1.out"; CMDS="$OUT/boot$1.cmds"
	: > "$CMDS"; : > "$LOG"; touch "$OUT/boot$1.start"
	rm -f "$OUT/gradle.pid" "$OUT/tail.pid"
	PRE=$(server_pids)
	say "boot $1: starting $GRADLEW $TASK"
	# tail -f keeps stdin open so commands can be appended later. The right
	# side records its own PID, then execs gradlew (which execs java).
	( cd "$ROOT" && { tail -n +1 -f "$CMDS" & echo $! > "$OUT/tail.pid"; wait; } \
		| ( echo $BASHPID > "$OUT/gradle.pid"
		    exec "$GRADLEW" "$TASK" --console=plain > "$LOG" 2>&1 ) ) &
	GPID=$!
	local lim=$BOOT_LIMIT
	[ "$(left)" -lt "$lim" ] && lim=$(left)
	wait_for 'Done \([0-9.]+s\)!' "$lim"
	local rc=$?
	NEWPIDS=$(new_server_pids)
	# Without a PID the script could not stop the server it started.
	[ -z "${NEWPIDS// /}" ] && [ $rc = 0 ] && { cmd "stop"; sleep 30
		infra_fail "boot $1: no new TransformerRuntime java.exe matches $WINROOT; sent stop, check it exited"; }
	case $rc in
	1) boot_fail "$1" "no 'Done (' within ${lim}s";;
	2) boot_fail "$1" "gradle exited before the server was up";;
	esac
	say "boot $1: up after $(clean | grep -oE 'Done \([0-9.]+s\)' | head -1), server PID(s) $NEWPIDS"
}

stop_server() {	# n
	cmd "save-all flush"
	wait_for 'Saved the game' 120 || say "boot $1: WARNING no 'Saved the game' confirmation"
	cmd "stop"
	wait_for 'All dimensions are saved' 120 || say "boot $1: WARNING no 'All dimensions are saved' line"
	# Record where the server's own output ends; what follows is the kill.
	STOPLINE=$(clean | wc -l)
	# Other dev mods leave non-daemon threads, so the JVM may never exit.
	local t=$((SECONDS + 15))
	while gradle_alive && [ "$SECONDS" -lt "$t" ]; do sleep 1; done
	if gradle_alive; then
		say "boot $1: JVM still alive 15s after stop, killing PID(s) $NEWPIDS"
	fi
	cleanup
	cp "$RUN/logs/latest.log" "$OUT/boot$1-latest.log" 2>/dev/null
	head -n "$STOPLINE" "$OUT/boot$1.out" | tr -d '\r' > "$OUT/boot$1.scan"
}

# Each block gets a say marker, so a result line maps back to its id even
# when the command itself throws.
check_present() {	# tag
	local i=0 id
	for id in $IDS; do
		cmd "say smoke:$1:$id"
		cmd "execute if block $(pos $i) powergrid:$id"
		i=$((i + 1))
	done
	cmd "say smoke:$1-done"
	wait_for "smoke:$1-done" 120 || infra_fail "presence check $1 did not finish"
}
results() {	# tag ok-regex -> lines "id result"
	clean | awk -v tag="smoke:$1:" -v ok="$2" '
		index($0, tag) { s = substr($0, index($0, tag) + length(tag)); split(s, a, /[^a-z0-9_]/)
			cur = a[1]; order[++n] = cur; res[cur] = "no-result"; next }
		/smoke:[a-z0-9]+-done/ { cur = "" }
		cur != "" && $0 ~ ok { res[cur] = "ok"; cur = ""; next }
		cur != "" && /Could not set|Test failed|not loaded|Unknown block|unexpected error/ {
			res[cur] = "FAIL"; cur = "" }
		END { for (i = 1; i <= n; i++) print order[i], res[order[i]] }'
}

# --- boot 1: place, tick, check, save -------------------------------------
boot 1
cmd "forceload add $XA $ZA $XB $ZB"
loaded=0
for _ in $(seq 1 15); do
	cmd "say smoke:probe"
	cmd "execute if loaded $XA $Y $ZA if loaded $XB $Y $ZB"
	sleep 2
	if clean | awk '/smoke:probe/{getline; last=$0} END{exit !(last ~ /Test passed/)}'; then
		loaded=1; break
	fi
done
[ $loaded = 1 ] || infra_fail "forceloaded area never became loaded"
cmd "fill $XA $((Y - 1)) $ZA $XB $((Y - 1)) $ZB minecraft:stone"
# Clears blocks left by an earlier run, so setblock never hits "Could not set".
cmd "fill $XA $Y $ZA $XB $((Y + 3)) $ZB minecraft:air"
i=0
for id in $IDS; do
	cmd "say smoke:place:$id"
	cmd "setblock $(pos $i) powergrid:$id"
	i=$((i + 1))
done
cmd "say smoke:place-done"
wait_for 'smoke:place-done' 120 || infra_fail "setblock commands did not finish"
sleep "$TICK_WAIT"
check_present tick1
results place 'Changed the block' > "$OUT/place.txt"
results tick1 'Test passed' > "$OUT/tick1.txt"
stop_server 1

# --- boot 2: reload the saved world, check every block survived -----------
boot 2
sleep "$TICK_WAIT"
check_present reload
results reload 'Test passed' > "$OUT/reload.txt"
stop_server 2

# Blocks that remove themselves when placed alone, by design:
#  carbon_pile          turns to coal without a carbon_pile_coil below
#  device_connector     destroyed without an IAcceptConnector it faces
#  nether_transformer   updateShape returns air without a nether portal
#  factory_light_light  helper light block owned by factory_light
EXPECTED_GONE="carbon_pile device_connector factory_light_light nether_transformer"

fail=0
for b in 1 2; do
	scan "$OUT/boot$b.scan" > "$OUT/boot$b.findings"
	nf=$(grep -c '^----$' "$OUT/boot$b.findings")
	nb=$(sed -n 's/^#benign //p' "$OUT/boot$b.findings")
	nw=$(sed -n 's/^#otherwarn //p' "$OUT/boot$b.findings")
	say "boot $b log: $nf finding(s), $nb known-benign record(s) filtered, $nw WARN-with-trace from other mods (not failing)"
	[ "$nf" -gt 0 ] && fail=1
done
crashes=$(find "$RUN/crash-reports" -newer "$OUT/boot1.start" -type f 2>/dev/null)
[ -n "$crashes" ] && { say "crash reports: $crashes"; fail=1; }

placed_fail=$(grep -v ' ok$' "$OUT/place.txt")
gone1=$(grep -v ' ok$' "$OUT/tick1.txt")
# A block that vanished before the save is not expected back after reload.
gone2=$(grep -v ' ok$' "$OUT/reload.txt" | while read -r id r; do
	grep -q "^$id ok$" "$OUT/tick1.txt" && echo "$id $r"; done)
say "blocks attempted: $N"
say "setblock failures: $(echo -n "$placed_fail" | grep -c .)"
[ -n "$placed_fail" ] && { say "$placed_fail"; fail=1; }
exp1=$(echo "$gone1" | while read -r id r; do
	[ -n "$id" ] && [[ " $EXPECTED_GONE " == *" $id "* ]] && echo "$id"; done | tr '\n' ' ')
unexp1=$(echo "$gone1" | while read -r id r; do
	[ -n "$id" ] && [[ " $EXPECTED_GONE " != *" $id "* ]] && echo "$id $r"; done)
say "gone after ${TICK_WAIT}s of ticking, expected (self-removing alone): ${exp1:-none}"
say "gone after ${TICK_WAIT}s of ticking, unexpected: $(echo -n "$unexp1" | grep -c .)"
[ -n "$unexp1" ] && { say "$unexp1"; fail=1; }
say "present before save but missing after reload: $(echo -n "$gone2" | grep -c .)"
[ -n "$gone2" ] && { say "$gone2"; fail=1; }
if [ "$(grep -c '^----$' "$OUT/boot2.findings")" -eq 0 ] && [ -z "$gone2" ]; then
	say "second boot: loaded cleanly"
else
	say "second boot: NOT clean"
fi
for b in 1 2; do
	grep -q '^----$' "$OUT/boot$b.findings" && { say "--- boot $b findings (first 40 lines):"; grep -v '^#' "$OUT/boot$b.findings" | head -40 | tee -a "$SUMMARY"; }
done
say "runtime: ${SECONDS}s; logs in $OUT"
if [ $fail = 0 ]; then say "RESULT: PASS"; exit 0; fi
say "RESULT: FAIL"
exit 1
