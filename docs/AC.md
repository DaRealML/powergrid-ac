# Alternating current in Power Grid

Design and review notes for the AC implementation, written for the mod's maintainers.

**Base commit:** `4acf0805` (`architectury-1.21.1/dev`, upstream 0.6.1). Upstream 0.6.2 for 1.21.1
(`0938be06`) was merged in at `4036bf5c`; the measurements below predate that merge unless a
section says otherwise.
**Scope:** additive. No existing class changes meaning, no existing world breaks, and with the
shipped defaults every DC network is solved exactly as it was before.

---

## Contents

1. [What this adds](#1-what-this-adds)
2. [Why this is small](#2-why-this-is-small)
3. [Equations](#3-equations)
   - [3.1 Phase](#31-phase)
   - [3.2 Generated EMF](#32-generated-emf)
   - [3.3 Electrical torque](#33-electrical-torque)
   - [3.4 Armature (synchronous) reactance](#34-armature-synchronous-reactance)
   - [3.5 RMS metering](#35-rms-metering)
   - [3.6 Choosing the sub-tick rate](#36-choosing-the-sub-tick-rate)
   - [3.7 Per-network stepping schedule](#37-per-network-stepping-schedule)
   - [3.8 Standalone alternating sources](#38-standalone-alternating-sources)
   - [3.9 Reactive components under AC](#39-reactive-components-under-ac)
   - [3.10 Self-excited machines](#310-self-excited-machines)
   - [3.11 Motor coils](#311-motor-coils)
   - [3.12 Coils, and why a winding is not a resistor](#312-coils-and-why-a-winding-is-not-a-resistor)
   - [3.13 Thresholds, and the zero crossing](#313-thresholds-and-the-zero-crossing)
   - [3.14 The integration scheme](#314-the-integration-scheme-and-what-backward-euler-was-costing)
   - [3.15 Three-phase](#315-three-phase)
   - [3.16 Why a generator's reading moves](#316-why-a-generators-reading-moves-and-how-much-of-it-is-real)
   - [3.17 Reading AC through the multimeter and the creative source](#317-reading-ac-through-the-multimeter-and-the-creative-source)
   - [3.18 Electric arcs](#318-electric-arcs)
4. [The linear fast path](#4-the-linear-fast-path)
5. [Player-facing controls](#5-player-facing-controls)
   - [5.1 Pole-pair slider on the alternator](#51-pole-pair-slider-on-the-alternator)
   - [5.2 Multimeter trace screen](#52-multimeter-trace-screen)
   - [5.3 Phasors, impedance and Smith-chart data](#53-phasors-impedance-and-smith-chart-data)
   - [5.4 Winding-angle slider on the alternator](#54-winding-angle-slider-on-the-alternator)
6. [Files changed](#6-files-changed)
7. [Verification](#7-verification)
8. [The native backend](#8-the-native-backend)
9. [Deliberate omissions](#9-deliberate-omissions)
10. [Corrections to the feasibility assessment](#10-corrections-to-the-feasibility-assessment)
11. [Open questions for the maintainer](#11-open-questions-for-the-maintainer)

**Reading this cold?** §1 and §6 are the two-minute version — what was added and where. §3 is the
physics; read it in order the first time. §3.15, §3.16 and §5.2 are post-release incident reports —
a player found something wrong, it was measured, and it was fixed — and read fine on their own if
that is what brought you here. §9–§11 are what was deliberately not done, and what is still open.

---

## 1. What this adds

| Piece | Where | Status |
|---|---|---|
| Linear fast path in the solver | `JavaMNA` | Java backend only — see §8 |
| Per-network sub-tick rates | `ISubTickRate`, `ElectricalNetwork`, `WorldNetworks` | Backend-agnostic |
| Alternator | `AlternatorCoupling` | Backend-agnostic |
| RMS / apparent power / power factor | `AbstractElectricWire` | Backend-agnostic |
| Alternator block | `AlternatorBlock`, `CommutatorBlockEntity` | Used in game by testers (§3.16); placed on the dev dedicated server; not run in a client by the author |
| AC voltage source | `ACVoltageSourceCoupling` | Backend-agnostic — §3.8 |
| AC current source | `ACCurrentSourceNode` | Backend-agnostic — §3.8 |
| Reactive components under AC | `CapacitorWire`, `InductorWire`, `CRSeriesWire`, `LRSeriesWire` | Already correct; two defects fixed — §3.9 |
| Pole-pair slider | `AlternatorPolePairsBehaviour` | Used in game by testers; the slider fix not re-checked in a live client — §5.1, §5.4 |
| Multimeter trace screen | `MultimeterTrace`, `MultimeterScreen` | Used in game by testers, whose reports drove fixes; no fix re-checked in a live client — §5.2, §3.17 |
| Motor inductive reactance | `ElectricMotorBlockEntity`, `ConstantSpeedMotorBlockEntity` | Backend-agnostic — §3.11 |
| Phasors / complex impedance | `MultimeterPhasor` | Measurement only, not a solver — §3.10 |
| Rectification | *nothing added* — `PNJunctionWire` already does it | — |
| Three-phase windings | `AlternatorCoupling`, `RotorBehaviour`, `CommutatorBlockEntity` | Backend-agnostic; slider not runtime-tested — §3.15, §5.4 |
| Three-phase transformer banks | *nothing added* — three transformers already are one | Verified by test — §3.15 |
| AC sources on the game clock | `ACVoltageSourceCoupling`, `ACCurrentSourceNode`, `WorldNetworks` | Backend-agnostic — §3.8, §3.15 |
| Sub-tick scheduler and tick-budget governor | `SubTickScheduler`, `RateLadder`, `SolveGovernor` | Governor on by default, fine rates opt-in; headless-tested — §3.7, §4 |
| Parallel island stepping | `ParallelIslandStepping` | Opt-in (`parallelIslands`, off by default) — §4 |
| Fill-reducing sparse LU | `OrderedSparseLu` | Java backend — §4 |
| Low-rank Newton updates | `LowRankUpdate` in `JavaMNA` | Java backend — §4 |
| Electric arcs | `ArcWire`, `ArcFlash`, spark gap, HV switch | Not verified in game — §3.18 |
| Coil state saved across chunk reloads | 13 coil-carrying block entities and circuit components (`e8f5e0a5`) | NBT round-trip not verified in game |
| Dedicated-server safety | `MultimeterSamplesS2CPacket` via `ClientSideAccess` (`3a79e3dd`) | Dev dedicated server boots; pinned by `PacketsStayServerSafeTest` |

The magnetic (T-model) transformer from the feasibility assessment is **not** included. See §9.

---

## 2. Why this is small

The simulator was already a time-domain MNA solver with backward-Euler companion models, a
sub-tick loop, and per-sub-tick hooks. AC does not need new mathematics — it needs a source
whose value depends on an angle, and an angle to depend on.

Two facts from the existing code carry the whole design:

1. **`ElectricalNetwork.singleTick()` already runs per sub-tick**, and calls
   `IOuterHook.preSolve()` *before* `computeRHS()`. A source that rewrites its own voltage in
   `preSolve()` therefore lands in the right-hand side of that same sub-tick. `TransmissionLinePort`
   already does exactly this (`preSolve() { setVoltage(V); }`).
2. **`preSolve()` is not gated on convergence.** Every reactive component gates its state update
   on `isConverged()` inside `postUpperSolve()`, which is why warm-up can freeze them. Phase must
   not be frozen, and `preSolve` is the one per-sub-tick hook that never is.

So the "warm-up freezes dynamics" blocker needed **no change to the warm-up mechanism at all** —
only the correct choice of hook.

---

## 3. Equations

### 3.1 Phase

The solver timestep is `dt = 0.05 / N` for `N` sub-ticks (`ElectricalNetwork.getDeltaTime()`).
Shaft angle is integrated once per sub-tick, in `preSolve()`:

```
theta_{k+1} = (theta_k + omega * dt)  mod  2*pi
```

`omega` is mechanical angular velocity in rad/s, from `IRotor.getAngularVelocityRadians()`.
Wrapping is a true modulo (the result is always in `[0, 2*pi)`), so reversing shafts behave.
Wrapping the *mechanical* angle is safe even though the EMF uses `p*theta`, because `p` is an
integer and `sin(p*(theta + 2*pi)) = sin(p*theta)`.

### 3.2 Generated EMF

```
e(t) = lambda * omega * sin(p * theta)
```

- `lambda` — field strength, the same quantity and units `GeneratorCoupling` calls `field`,
  summed across the assembly's induction rotors by the existing `PrecalculatedN`.
- `p` — pole pairs. Electrical frequency is `f = rpm * p / 60`.

With `p = 1` the peak EMF equals what the DC generator produces at the same shaft speed, so a
dynamo and an alternator on one shaft are directly comparable.

> **Modelling choice worth challenging in review.** A physical machine's EMF amplitude scales
> with the rate of flux change, i.e. with the *electrical* angular velocity `p*omega`, giving a
> peak of `lambda * p * omega`. The form implemented here holds the peak independent of pole
> count so that `p` selects frequency alone, which is the form the feasibility assessment
> specified and is kinder to gameplay. Multiplying by `p` in `AlternatorCoupling.preSolve()` is
> a one-token change if you prefer the strict form.

### 3.3 Electrical torque

Instantaneous power is `e*i`, and torque is power over speed, so `omega` cancels:

```
tau = e * i / omega = lambda * sin(p * theta) * i
```

Torque is greatest at the EMF peak and zero at the zero crossing, which is the physical
behaviour. It is fed back through `IRotor.applyTickForce()` divided by the sub-tick count,
because that method accumulates and the rotor consumes the sum once per world tick — the same
convention `GeneratorCoupling` already uses.

### 3.4 Armature (synchronous) reactance

Without series inductance, two alternators in parallel are two ideal sources fighting each
other and any phase difference produces a current limited only by winding resistance. The
armature inductance uses the same companion model as `InductorWire`, stamped longhand.

The source row is `V+ - V- - R*i = e`. Adding inductance:

```
V+ - V- - R*i - L*(di/dt) = e
```

with `di/dt ≈ (i - i_prev)/dt`:

```
V+ - V- - (R + L/dt) * i  =  e - (L/dt) * i_prev
```

That is the backward-Euler case. The code uses the theta-method (§3.14), of which backward Euler
is `theta = 1`, so the stamp is two terms:

| Term | Goes to |
|---|---|
| `R + L/(theta*dt)` | the source row's diagonal (via `setResistance`) |
| `e - (L/(theta*dt)) * i_prev - ((1-theta)/theta) * v_prev` | the right-hand side (via `addStaticResidual`) |

The history term is **subtracted**. This table once showed it added, which is the bug §3.14
("The alternator's armature reactance was broken") describes and `ArmatureReactanceTest` pins.

This is the honest version of what `GeneratorCoupling`'s synthetic `backEmf` resistance was
reaching for — its own comment says it "should result in an inductor like behaviour". The DC
generator is untouched; `AlternatorCoupling` simply never engages that path
(`setField()` is overridden not to compute `backEmf`, so it stays identically zero).

`L = 0` disables the companion entirely and costs nothing. That is the value with no config
loaded (the test suite); in game `CSolver.acArmatureInductance` defaults to 0.02 H.

### 3.5 RMS metering

`AbstractElectricWire.postMicroTick()` already accumulated mean power. It now also accumulates
two sums, at a cost of two multiply-accumulates per component per sub-tick:

```
V_rms = sqrt( (1/N) * sum(v_k^2) )
I_rms = sqrt( (1/N) * sum(i_k^2) )
P     = (1/N) * sum(v_k * i_k)      <- this is the pre-existing aggregatePower
S     = V_rms * I_rms
PF    = P / S
```

On DC, `S == P` and `PF == 1`, so existing gauges are unaffected. When the network is not
sub-stepping (`N <= 1`) there is only one sample and RMS is meaningless, so the accessors fall
back to the instantaneous magnitude — the same condition `power()` already used.

> Note for reviewers: `postMicroTick()` samples through the virtual `current()`, not through
> `potentialDifference() * conductance()`. Subclasses override `current()` to add companion
> terms (`InductorWire` adds `Ieq`), and recomputing it inline silently drops those.

### 3.6 Choosing the sub-tick rate

```
f_e      = |omega| * p / (2*pi)                       electrical frequency, Hz
N_needed = samplesPerCycle * f_e * 0.05               samples across one world tick
N        = min( next_power_of_two(N_needed), acMaxSubTicks )
```

Rounded **up to a power of two** for two reasons: every rate then divides the world tick evenly
so the stepping schedule below is exactly uniform, and the rate only changes at octave
boundaries rather than on every small speed change — which matters because changing `N` changes
`dt`, which re-derives every capacitor and inductor conductance and dirties the matrix
(`ElectricalNetwork.prepareMatrices` already handles this for `ITimeAwareWire`).

A stopped machine returns 1 and costs nothing.

**Reachable frequencies.** `rotorRPMMax` defaults to 272 (`CGenerator`), so with one pole pair
the top of the range is `272/60 = 4.53 Hz`, which at 32 samples/cycle needs 8 sub-ticks:

| RPM | p | f_e | Sub-ticks at 32 samples/cycle |
|---|---|---|---|
| 60 | 1 | 1.0 Hz | 2 |
| 272 | 1 | 4.53 Hz | 8 |
| 272 | 4 | 18.1 Hz | 32 (under `acMaxSubTicks`, default 64 since ac.2; the original default of 16 clamped it) |

Low frequency is a feature, not a compromise: it is the natural frequency of Create's machinery,
it is cheap, and it is legible — lamps visibly flicker and a synchroscope pointer is readable.

### 3.7 Per-network stepping schedule

`WorldNetworks.preTick()` used to step every island `multiTicks` times in lockstep. It now steps
each island at its own rate inside one outer loop running at `N_max`. Island `k` steps on
sub-iteration `i` exactly when

```
floor((i+1) * N_k / N_max)  >  floor(i * N_k / N_max)
```

which crosses a boundary exactly `N_k` times over `N_max` iterations. An island at the full rate
steps every iteration; an island at rate 1 steps once, at the end of the world tick.

**Lockstep constraint.** `TransmissionLinePort.postUpperSolve()` exchanges voltage and current
between two islands only once *both* ends report solved. If the ends ran at different rates the
faster end would solve repeatedly between exchanges and carry stale state. `TransmissionLinePort`
therefore declares `requiresLockstep()`, and any island holding one is pulled up to `N_max`.

> As first written this was deliberately conservative: *every* island carrying a port went to
> `N_max`. That follow-up is done (ac.8). `SubTickScheduler` (which `WorldNetworks.preTick` now
> calls) groups islands by union-find over `ElectricalNetwork.collectLockstepPartners()`, and each
> group runs at its fastest member's rate. What remains: an element that needs lockstep but cannot
> name its partner still falls back to the whole-world pull, `conservativeLockstep` restores the
> old rule for differential tests, and lockstep islands always step sequentially, never on the
> thread pool. See [perf/scheduling.md](perf/scheduling.md) §2.3 and
> [perf/threading.md](perf/threading.md) §2.2.

### 3.8 Standalone alternating sources

Two sources that are not machines, for driving a circuit at a chosen frequency:

```
ACVoltageSourceCoupling:  v(t) = dc + amplitude * sin(2*pi*f*t + offset)
ACCurrentSourceNode:      i(t) = dc + amplitude * sin(2*pi*f*t + offset)
```

In a world, both take their angle from the game time: `WorldNetworks.preTick` hands every island
the level's game time before it is stepped, and each source adds the time it has stepped through
the current tick. That is what gives the phase offset a meaning between two blocks. An integrated
angle starts wherever its source was built, and a circuit rebuild starts it again from zero, so two
sources set 120° apart used to sit at whatever angle build order left them. The price is that
retuning the frequency now steps the waveform, since the new frequency's absolute phase is
somewhere else; in game the only way to retune is a command that sets the amplitude in the same
breath. The fraction of a cycle is taken in two parts so a billion ticks of game time costs no
precision (`theWorldClockIsContinuousAcrossTicksAtAnyGameTime`).

Without a world -- the tests -- there is no game time, and both integrate their angle per sub-tick
as they always did, which keeps the waveform continuous across a retune and keeps the source
running through warm-up, the same reasoning as the alternator's shaft angle. Amplitude is the
peak; RMS accessors convert.

The phase offset exists so several sources can be given a fixed relationship: three at 0, 2π/3
and 4π/3 form a balanced three-phase set, which is pinned by a test asserting their instantaneous
sum is zero.

The current source extends `CurrentSourceNode`, not `CurrentSourceWire`, because `ISubTickRate`
was only collected from nodes. That gap is now closed — `addWire`/`removeWire` register it too —
but keeping every alternating source on the node path means one place decides an island's rate.
`isSource()` is inherited as true and deliberately not overridden: the count is taken once at
add time, and an island reaching zero sources is short-circuited to the trivial solution before
any hook runs, so a source whose `isSource()` depended on its amplitude would both desynchronise
that count and silently stop advancing its own phase.

The two creative source blocks now use these, which makes the existing
`/source set <pos> <value> [frequency] [dc] [phase]` command work on the **current** source as well —
it previously threw `UnsupportedOperationException`. A steady output is simply zero amplitude
with a DC offset. This fixed three defects in the old hand-rolled sine: it advanced its clock by
`0.05 / multiTicks` read from the global config floor rather than the rate its island was
actually being stepped at, so it ran at the wrong speed whenever anything else on the grid asked
for finer sub-ticks; it never requested finer stepping for itself, so any frequency above a few
hertz aliased; and its time accumulator grew without bound.

### 3.9 Reactive components under AC

**They were already correct.** The capacitor and inductor carry standard backward-Euler companion
models — `G = C/dt` with `Ieq = -G*V_prev`, and the dual — which are frequency-agnostic. Driven
by a sine they produce the right reactance and the right phase. This was measured rather than
assumed; see §7.

Two real defects were found and fixed, and one trap was found and deliberately left alone.

**Fixed — leakage was rate-dependent.** Each component sheds a fraction of its stored state per
step so a floating charge decays rather than persisting forever. The factor was applied per
*sub-tick*, so the decay rate per second of world time scaled with the sub-tick count:

| Sub-ticks | Voltage time constant | Loss per real second |
|---|---|---|
| 1 | 5000 s | 0.020 % |
| 8 | 625 s | 0.160 % |
| 16 | 313 s | 0.320 % |

A capacitor bank therefore started draining sixteen times faster the moment an alternator
elsewhere on the grid spun up and raised the island's rate. It is now raised to the timestep
ratio, `pow(0.99999, dt/0.05)`, making the loss a rate per unit time. At one sub-tick the
exponent is exactly 1.0 and `Math.pow` returns the base unchanged, so **DC behaviour is
bit-for-bit identical** — confirmed by the existing DC tests not moving.

**Fixed — the trapezoidal branches were wrong.** All four components stored the step-*averaged*
state variable in `postUpperSolve` where the companion model requires the *endpoint* value. For
the capacitor, `C*(v_n - v_prev)/dt` is by the trapezoid rule exactly `(i_n + i_prev)/2` — half
the required factor on the difference term, and missing `-i_prev` entirely. The expressions now
store `current()` and `potentialDifference()`, which already are the endpoint values.

**Plain trapezoid is disqualified**, and the reason is a ringing case, not the smaller phase
error a first estimate gives. A capacitor wired **across a supply** — what
`CapacitorComponent` plus its 0.01 Ω parasitic gives you — rings at six amps for sixty world ticks
under trapezoid (measured in full at §3.14). Backward Euler's own phase error is also worse than a
first `θ/2` estimate of 5.6° suggests: at the sampling the mod *actually reaches* it is 37°,
because the sub-tick ceiling denies the configured sample rate above four pole pairs. Backward
Euler is dissipative, so that phase error costs real power too — 73% of what the grid delivers to
a motor at sixteen pole pairs is absorbed by the integration rather than reaching it — and sampling
the problem away costs thirty-two times the rate, because the scheme is first order.

What replaced both is the **theta-method**, which contains backward Euler and trapezoid as its two
endpoints and ships at `theta = 0.55`; the full derivation and every number above are in §3.14.
That includes the alternator's armature inductance, which is stamped directly into its own source
row rather than through `InductorWire` and so needed its own theta-method recursion for the
history voltage — a coupling row cannot see its own terminal voltages, which is what that
recursion is for.

### 3.10 Self-excited machines

A shunt or compound wound generator takes its field current from its own output. On direct
current that is a plain feedback loop:

```
lambda_{k+1} = g * lambda_k
```

Sampling the field instantaneously on an alternator makes it a *product* recursion instead:

```
lambda_{k+1} = g * lambda_k * sin(p * theta_k)
```

which fails in two independent ways. The geometric mean of `|sin|` over a cycle is exactly one
half, so the loop gain is permanently halved — a build that self-excites on DC at a gain of 1.79
sits at 0.90, below unity. And the sign reverses through every negative half cycle, which a field
winding with a 10 ms time constant cannot follow. The field decays to its residual: a numerical
replay of the discrete loop at shipped defaults gives **0.03 V rms against the DC machine's 69 V**.

Physically the field circuit rectifies, and its L/R is far longer than one electrical cycle, so
the field is a slow, one-signed quantity. It is modelled as one:

```
excitation += (dt / (tau + dt)) * (|lambda_instantaneous| - excitation)     tau = 0.25 s
field       = excitation * (pi / 2)
```

All three steps are load-bearing. Rectifying alone leaves the gain under unity; low-passing alone
averages the sign reversal to zero; and without the `pi/2` form factor the rectified mean is
`2/pi` of the peak it should be.

**Separately excited alternators were never affected.** That is also the diagnostic: a build that
works with its field from a battery but not from its own output was hitting exactly this.

### 3.11 Motor coils

Both motors modelled their coil as a plain resistor, which on an alternating supply is not a
small simplification: a resistor presents the same impedance at every frequency, draws current
exactly in phase, and reports a power factor of 1 whatever it is plugged into. A real machine
winding is dominated by its inductance.

The coil is now an `LRSeriesWire`, so it presents

```
|Z| = sqrt(R^2 + (omega * L)^2),        cos(phi) = R / |Z|
```

with `L = tau * R` and `tau` the configured `electricity.motorTimeConstant`, default **0.01 s** —
the same electrical time constant the generator winding already uses, so the two machines are
consistent with each other. Setting it to 0 restores a purely resistive coil exactly.

The inductance is derived **once from the nominal resistance** and then held fixed while the
`motorDynamicResistance` option scales R with shaft load. Real windings do not gain turns when
the motor is loaded, and `LRSeriesWire.setResistance` preserves L, which is exactly that.

> **The speed expression had to change with it.** It took the branch voltage from
> `potentialDifference()`, which with an inductance in series also carries the reactive drop and
> so overstates the work being done. It now takes the resistive part, `current() * R`. At
> `L = 0` that is *identical* to the old expression — including while dynamic resistance is
> scaling the coil, where the tempting substitution `I²R` would **not** have been, because the
> original formula deliberately divides by the *nominal* resistance rather than the scaled one.

Steady direct current is unchanged to within **two parts per million**. That residue is
`ITimeAwareWire`'s existing per-step leakage, which every reactive component in the mod already
carries: the LR fixed point is

```
I = V/R * (1 - rs) / (1 - leak * rs),      rs = L / (L + R * dt)
```

and with `leak = 1` the algebra gives exactly `V/R`. Note that two ppm is the error in the
*current*; the speed term goes as I², so its error is **4 ppm**. Both are some three orders of
magnitude below the nearest integer RPM.

#### Running on alternating current

A motor used to take its direction from `Math.signum` of the instantaneous coil current, sampled
once per world tick. On a steady supply that is the polarity. On an alternating one it is whichever
point of the waveform the tick landed on, so the shaft was driven forwards, then backwards, and the
five-tick average came out near a standstill with visible jitter.

Magnitude and direction are now separate questions:

```
speed  ∝  (I_rms · R)² / R_nom          — from every solver sub-tick, not one sample
dir    ←  sign(I_dc)   when |I_dc| > 0.3 · I_rms
I_dc   ←  I_dc + α(mean(I) − I_dc),     α = dt/(τ + dt),  τ = 0.5 s
```

A steady supply is unchanged **exactly**: `rmsCurrent()` is `|I|` and the filtered mean converges
to `I`, so the squared magnitude is the same number and the direction is the same sign. Reversing a
DC supply still reverses the motor, in about eleven ticks.

A symmetric alternating supply has no direct component, so it cannot express a direction and the
motor keeps the one it had — the supply sets how hard it turns, the wiring sets which way, which is
how a real single-phase machine behaves. A rectified or offset supply does have a bias, and that
wins.

> **The filter is load-bearing, and the obvious version is wrong.** `meanCurrent()` averages over
> one world tick, and a tick is a whole number of electrical cycles only when the frequency is a
> multiple of 20 Hz. At 9 Hz a tick spans 0.45 of a cycle, so the per-tick mean is substantially
> non-zero and its sign alternates as the window slides — reintroducing the lurch more subtly.
> The first version of this rule did exactly that and reversed on 36 of 40 ticks;
> `noSymmetricSupplyAtAnyFrequencyEverSetsADirection` sweeps 4.5 Hz to 72.5 Hz and pins it.

**What this still does not do.** There is no back-EMF and no slip, so the motor does not have a
torque-speed curve — it is a machine whose speed follows delivered power. Direction on pure AC is
latched rather than derived, so two identical motors on the same supply always turn the same way
and cannot be reversed without a DC component.

#### Two limitations worth knowing before trusting a number

**The reactance is only as good as the sampling.** The table below was measured before ac.2,
at the then-default ceiling of 16 (`acSamplesPerCycle` 32, `acMaxSubTicks` 16) and with backward
Euler; the defaults are now 64 (`CSolver.acMaxSubTicks`) and theta 0.55 (§3.14). At 16 an island
is solved at most 16 times per world tick. With `rotorRPMMax = 272` and up to 16 pole pairs the
electrical frequency reaches 72.5 Hz — about **4.4 solver samples per cycle**. Backward Euler then
overstates both the impedance and the real power. Measured against the motor resistance of 25.6 Ω:

| Pole pairs | f (Hz) | samples/cycle | PF theory | PF measured | Real power error |
|---:|---:|---:|---:|---:|---:|
| 1 | 4.5 | 35.3 | 0.962 | 0.964 | −2% |
| 2 | 9.1 | 35.3 | 0.869 | 0.880 | −2% |
| 4 | 18.1 | 17.6 | 0.660 | 0.733 | +3% |
| 8 | 36.3 | 8.8 | 0.402 | 0.648 | **+46%** |
| 16 | 72.5 | 4.4 | 0.214 | 0.763 | **+239%** |

Below about 4 pole pairs the model is sound. Above it the reported power factor drifts back
towards a resistor's and the figure handed to `ThermalBehaviour` was not trustworthy at that
setting. Under today's defaults the `motorTimeConstant` config comment (`CElectricity`) gives
76.1° of lag against a true 77.6° and 1.07× the real power at 16 pole pairs; that figure is
quoted from the comment, not re-measured here.
`reactanceDegradesAtTheShippedSubTickCeiling` pins the 16-sub-tick case, which is still the
headless fallback (`AcSampling.DEFAULT_MAX_SUB_TICKS`) when no config is loaded.

**The load/power-factor relationship is inverted relative to a real machine.** L is fixed while
`motorDynamicResistance` scales R from 25.6 Ω at full load to 512 Ω at idle, so power factor
*improves* as the motor unloads (0.21 loaded, 0.98 idle at 72.5 Hz). Real induction machines are
the opposite. The cause is that R here stands for the whole machine load rather than winding
copper, so holding L fixed against it — correct for a winding — inverts the relationship. Fixing
it needs the slip model above. Before this change the power factor was 1 everywhere, which was
wrong but not inverted.

### 3.12 Coils, and why a winding is not a resistor

Eleven things in the mod were coils modelled as plain resistors: the electromagnet, the contactor
coil, the alarm bell solenoid, the carbon pile coil, the servo coil, the fan and pump motors, the
modular display coil in both its block and component forms, and the relay and double-relay coils.
Only the two motors and the generator winding were LR branches — so the comment in
`ElectricMotorBlockEntity` explaining why a winding cannot be a resistor sat three directories from
an electromagnet that was one.

A resistor presents the same impedance at every frequency, draws current exactly in phase, and has
no inrush. Against the real thing, at the shipped `coilTimeConstant` of 0.01 s:

| f | \|Z\|/R | Power factor | Current vs. resistive model | Real power vs. resistive model |
|---:|---:|---:|---:|---:|
| 4.53 Hz | 1.04 | 0.962 | 0.96 | 0.93 |
| 72.5 Hz | 4.67 | **0.214** | **0.21** | **0.046** |

At the top of the alternator's range the resistive model draws **4.7× too much current** and
dissipates **22× too much power**, while reporting a power factor of 1.00 against a true 0.21.

`CircuitBuilder.connectCoil` gives them all the same treatment, deriving the inductance from the
resistance through `electricity.coilTimeConstant` so the electrical time constant is one number for
the whole mod rather than a constant per block. Setting it to `0` yields `L = 0`, which is a plain
resistor again and restores the previous behaviour exactly.

**The dedicated inductor component was also a wire.** Its default was 100 µH, which across
4.5–72.5 Hz is 0.003–0.046 Ω — below the component's own 0.01 Ω parasitic resistance for most of
the band, so under four pole pairs it was more resistor than inductor. In series with a 20 Ω bulb
it changed the load current by 0.19% at the very top of the range. The default is now **0.1 H**
(2.8–46 Ω), the same order as the loads it is meant to interact with and as the motor coil's own
0.256 H. The range is untouched: 0.1 µH really is a wire and 1 H really is a choke, and both are
honest answers to what a player asked for.

The capacitor needed no change. At its 100 µF default it already reduces load current by 49–94%
across the same band.

### 3.13 Thresholds, and the zero crossing

Every threshold in the mod compared the **instantaneous** current. That is correct on a steady
supply and wrong on an alternating one, because the current passes through zero twice per cycle
*whatever its amplitude*:

| Device | Rule | Consequence on AC |
|---|---|---|
| Relay | `\|i\| < dropOut`, per sub-tick | Released 71% of the time at pull-in current, 30% at twice it — buzzing at 2f |
| Contactor | same rule, once per world tick | A 4.5–72.5 Hz waveform sampled at 20 Hz: pull-in aliased into an arbitrary beat |
| Fuse | `\|i\| > rating` | A fuse is thermal, so its rating is RMS; it blew AC circuits at 0.707 of nameplate |
| Electric fan | `speed = i × 64`, negatives allowed | Lurched forwards and backwards, exactly as the motors did |

All four now compare `AbstractElectricWire.lastRmsCurrent()`, and getting that right took two
attempts. **A single tick's RMS is not enough.** A world tick spans a whole number of electrical
cycles only at 20, 40 and 60 Hz; at 4.53 Hz it covers 0.23 of one, so the per-tick RMS swings

| f | cycles per tick | per-tick RMS range | ratio |
|---:|---:|---|---:|
| 4.53 Hz | 0.23 | 0.390 – 0.921 A | **2.36 : 1** |
| 20 Hz | 1.00 | 0.707 – 0.707 A | 1.00 : 1 |
| 72.5 Hz | 3.63 | 0.696 – 0.718 A | 1.03 : 1 |

— which would still cross a drop-out threshold set at 0.9 of nominal. `lastRmsCurrent()` therefore
filters the per-tick RMS with a five-tick time constant, longer than a cycle at the slowest
frequency the mod produces. On a steady supply the filter is bypassed entirely and the value is
exactly `|i|`, so direct-current behaviour is unchanged.

> **A note on vocabulary.** Upstream uses **multi-tick** for the feature and its count
> (`solver.multiTicks`, `prepare(int multiTicks)`, `currentMultiTick`) and **micro-tick** for one
> individual step of it (`postMicroTick()`, fired after each). This work introduced a third
> synonym, **sub-tick**, which now outnumbers both. They all mean the same thing: one of the N
> solves a network performs inside a 50 ms world tick.


### 3.14 The integration scheme, and what backward Euler was costing

Everything above assumed the companion models were accurate. They were not, and the error was
concentrated in the one place the test suite could not see.

#### The magnitude was fine, which is why nobody noticed

`MotorReactanceTest` checks `rmsVoltage() / rmsCurrent()`. That is a magnitude, and a ratio of two
RMS accumulators carries no phase at all. Measured on the shipped motor coil — R = 25.6 Ω,
L = 0.256 H — driven at each frequency an alternator can produce, at the sub-tick rate
`AcSampling.subTicksFor` actually returns:

| f | samples/cycle | \|Z\| error | phase (true) | P delivered / true |
|---:|---:|---:|---:|---:|
| 4.533 Hz | 35.3 | +2.3% | 15.45 (15.90) | 0.98× |
| 9.067 Hz | 35.3 | +3.7% | 28.34 (29.67) | 0.98× |
| 18.133 Hz | 17.6 | +8.1% | 42.89 (48.73) | 1.03× |
| 36.267 Hz | 8.8 | +10.3% | 49.63 (66.31) | 1.46× |
| **72.533 Hz** | **4.4** | **+4.9%** | **40.30 (77.62)** | **3.39×** |

The magnitude never strays more than about 10%. The phase collapses.

#### The phase is what pays the bills

Backward Euler is dissipative, and its damping shows up in the branch as a fictitious series
resistance: at the bottom row the real part reads **95.6 Ω against a true 25.6 Ω**. So the source
delivers 175.3 W into a coil that turns 47.0 W into heat, and **73% of the power the grid pays for
— alternator torque, fuel, wire heating — is absorbed by the integration and reaches nothing.**

It is also first order, so sampling the problem away is expensive. Real power over analytic at
72.533 Hz, against sub-tick rate:

| sub-ticks | 16 | 32 | 64 | 128 | 256 | 512 |
|---|---:|---:|---:|---:|---:|---:|
| backward Euler | 3.39× | 2.32× | 1.69× | 1.36× | 1.18× | 1.09× |
| trapezoidal | 0.69× | 0.92× | 0.98× | 0.99× | 1.00× | 1.00× |

Thirty-two times the shipped rate to reach 10% under Euler; trapezoid is inside 8% at 32. **Equal
accuracy costs backward Euler roughly sixteen times the sub-tick rate.**

#### Trapezoid is disqualified, and not for the reason the old comment gave

`ITimeAwareWire` used to warn that trapezoid "settles to a persistent point-to-point oscillation on
stiff branches". That was both overstated and understated.

Overstated for ordinary time constants: a 100 µF capacitor charging through 100 Ω at one solve per
world tick alternates 71.4, 112.2, 94.8, 102.2, 99.0 … and is settled inside ten world ticks, the
deviations falling by the predicted `(1 - dt/2τ)/(1 + dt/2τ) = 0.43` each step.

Understated for the case the mod actually builds. `CapacitorComponent` builds
`CRSeriesWire(C, 0.01f, …)`, so a capacitor wired **across a supply** — a smoothing capacitor — has
only that 0.01 Ω parasitic in series, giving a time constant near a microsecond against a 3.125 ms
step. The damping factor is −0.99992 and the measured branch current is

```
6.3955  -6.3865  6.3775  -6.3685  6.3596  -6.3506  6.3417  -6.3328 ...
```

six amps, still half amplitude after a thousand steps, sixty world ticks of visible garbage —
started by energisation alone, with no switch involved. `StiffDampingTest` pins this: it passes 3
of 3 under the shipped scheme and fails 2 of 3 under trapezoid, so it discriminates rather than
merely passing.

#### The theta-method is the family both belong to

```
i[n+1] = i[n] + (dt/L) * ( theta*v[n+1] + (1-theta)*v[n] )
```

`theta = 1` is backward Euler, `theta = 0.5` is trapezoid, and mapping it onto the companion models
as they stood needs exactly two substitutions, each reproducing the existing case at both endpoints:

```
conductance:  (TRAPEZOID_APPROX ? 2 : 1)   ->   1/theta
history:      TRAPEZOID_APPROX ? X : 0     ->   ((1-theta)/theta) * X
```

Backward Euler now falls out as a special case rather than as a separate code path, and setting
`solver.integrationTheta` to 1.0 restores the old behaviour exactly.

The ring decays asymptotically by `(1-theta)/theta` per step while the phase error scales as
`(theta - 1/2)`. That is the entire trade-off, and it is monotone in both directions:

| theta | phase | error | P/true | ring 10–100 | 100–1000 | 3000–4000 |
|---:|---:|---:|---:|---:|---:|---:|
| 1.000 | 40.30 | −37.32 | 3.39× | 0.000 | 0.000 | 0.000 |
| 0.750 | 57.12 | −20.50 | 2.13× | 5.4e−07 | 0.000 | 0.000 |
| 0.600 | 70.25 | −7.37 | 1.29× | 0.00215 | 4.4e−16 | 4.4e−16 |
| **0.550** | **74.96** | **−2.66** | **0.99×** | **0.0395** | **4.9e−11** | **2.2e−15** |
| 0.520 | 77.82 | +0.20 | 0.81× | 0.365 | 2.3e−05 | 3.1e−15 |
| 0.500 | 79.74 | +2.12 | 0.69× | 5.927 | 3.151 | 0.0503 |

**0.55 is the shipped default.** It damps 18% per step — a thousandfold down in about two world
ticks — and keeps a tenth of backward Euler's phase error. Across the whole alternator band on the
shipped code, real power lands at 0.99–1.00× everywhere.

Strictly this is first order for any `theta != 0.5`. The point is the error *coefficient*, a tenth
of backward Euler's, not the order.

#### Why `acMaxSubTicks` went from 16 to 32 (and later to 64)

The one thing 0.55 does not fix at 16 sub-ticks is the impedance **magnitude** at the very top of
the range: +21.7%, where backward Euler managed +4.9%. That is bilinear frequency warping and it is
the price of moving theta toward one half. One more octave of sampling takes it to +5.0%.

Cost was measured rather than assumed — milliseconds per **world tick**, against a 50 ms budget:

| nodes | 1× | 4× | 16× | 32× | 64× | 128× |
|---:|---:|---:|---:|---:|---:|---:|
| 260 | 0.006 | 0.053 | 0.198 | 0.401 | 0.808 | 1.644 |
| 1028 | 0.036 | 0.273 | 1.144 | 2.236 | 4.578 | 9.155 |

so the change costs about **1.1 ms on a thousand-node grid**, and only on islands that actually
carry an alternator. Note that cost is very close to **linear** in the sub-tick count: a hypothesis
that the once-per-world-tick factorisation would amortise it was measured and found false, and the
32×/16× ratio sits at 1.95–2.03 on every island large enough to measure.

#### Four tests had pinned backward Euler's error as though it were physics

All four now derive their expectation from the theta in force rather than from a measurement:

- `ReactivePhaseTest` expected 87.2° of capacitor lead, ±43.6° on the dividers and 0.6905 for the
  divider magnitude. The residual shift on a single element is exactly `(theta - 1/2)·omega·dt`, so
  those are now 90 and 45 less that, reading 89.66, 44.83, −44.88 and 0.7051.
- `ReactiveAcTest` expected a power factor of 0.0491 in a *lossless* element, which is
  `sin(omega·dt/2)`. It is now `sin((theta - 1/2)·omega·dt) = 0.0049` — exactly a tenth, because
  the coefficient is exactly a tenth.
- `MotorReactanceTest`'s impedance band was "3–15% high"; it now reads 1.8% and the band is 0.5–5%.

`IntegrationSchemeTest` existed to pin the defect and now pins the fix, keeping the old figures in
its javadoc so they stay findable.

#### The alternator's armature reactance was broken, and this is how it surfaced

`AlternatorCoupling` stamps its armature inductance longhand into the voltage-source row instead of
delegating to `InductorWire`, so the scheme change went straight past it — the separate recursion
§3.9 says it needs. Carrying it across turned up a worse problem.

`VoltageSourceCoupling` stamps `V+ - V- - R*I = e`, with the residual holding the right-hand side
and `getCurrent()` returning the row's own state unnegated. Integrating `L*dI/dt` into that gives

```
V+ - V- - (R + L/dt) * I = e - (L/dt) * I_prev
```

so the history term belongs on the right with a **minus**. It was written with a plus, so the two
terms added instead of cancelling and the machine presented an internal impedance of about
`2L/dt` — purely resistive-looking, and proportional to the sub-tick rate. RMS current into a 2 Ω
load:

| pole pairs | 16 sub-ticks | 32 | 128 | 512 | analytic |
|---:|---:|---:|---:|---:|---:|
| 1 | 1.36 A | 0.73 A | 0.19 A | 0.05 A | **9.64 A** |
| 4 | 1.38 A | 0.73 A | — | — | **6.63 A** |

Thirty times the current at one sub-tick rate as at another, from a knob that is meant to be
invisible, and two hundred times short at the fine end. Corrected, the same rig gives 9.63, 9.64,
9.64, 9.64 against an analytic 9.64.

**Nothing caught it because nothing ran it.** `armatureInductance` defaults to zero and is only set
from `CommutatorBlockEntity`, so every test in the suite — `AlternatorTest` included — ran the
machine with no reactance at all. `ArmatureReactanceTest` now covers it, and its first assertion is
the one that would have caught this without any reference solution: *the current a machine delivers
cannot depend on how finely the solver is stepping.*

#### Not done

The magnitude could be made exact rather than +5% by **pre-warping** the stamped value, since the
network already knows the driving frequency — it is what picks the sub-tick rate. **TR-BDF2** would
give genuine second order and L-stability together, but needs two solves per step and the stepping
loop permits one. Neither was measured; neither is needed for real power to come out right.


---

### 3.15 Three-phase

There is no three-phase block, and nothing here adds one. A three-phase generator is three
alternator blocks on one shaft; a three-phase transformer is three ordinary transformers. Both are
arrangements a player builds, and the physics that makes the arrangement worth building --
constant shaft torque, a neutral that carries nothing, the thirty-degree shift of a delta-star bank
-- falls out of the solver rather than being written in.

#### A winding is an alternator block

Every alternator block on a shaft is now its own winding, with its own coupling and its own two
terminals. It used to be otherwise: `CommutatorBlockEntity` made every commutator after the first on
an assembly a `ProxyElectricBehaviour` of that first one, so a second alternator was a second set of
terminals on the *same* source. That rule is kept for the DC commutator, whose commutators at
either end of an armature really do tap one winding, and dropped for the alternator. A commutator
and an alternator on the same shaft are two separate machines, as an exciter dynamo on the end of a
real alternator's shaft is.

Each winding has a position round the stator, set by the winding-angle slider (§5.4), and

```
e(t) = lambda * omega * sin(p * theta - windingAngle)
```

Minus, because a winding further round in the direction of rotation meets each pole later and so
lags. The consequence a player cares about is that the obvious settings give the obvious sequence:

| Winding angles | What it is |
|---|---|
| 0, 120, 240 | Three-phase, L1-L2-L3: each phase lags the one before by 120° |
| 0, 240, 120 | Three-phase, reversed sequence |
| 0, 180 | Split-phase: two halves of a centre-tapped winding |
| 0, 90 | Two-phase |
| 0, 60, 120, 180, 240, 300 | Six-phase |

Reversing the shaft reverses the sequence, as it does on a real machine.

**Star:** tie one terminal of each winding together; that junction is the neutral, and the
line-to-line voltage is √3 times each winding's. **Delta:** connect each winding's end to the next
one's start, round the loop. A delta with every winding the right way round circulates nothing,
because three balanced EMFs sum to zero at every instant. With one winding reversed the loop EMF is
twice a winding's, driven through three armature impedances with no load in the way:

```
I_circulating = 2E / 3Z  =  2 * 25.1 V / (3 * 0.503 ohm)  =  33.3 A peak   (240 rpm, one pole pair, shipped L)
```

That is a short circuit, and it is what a player gets for chaining a delta backwards.

#### One shaft angle, read by every winding

A winding's spacing only means something if every winding on the shaft agrees on `theta`, and
private integrators do not. Each would start from wherever it was built, so the 120° a player
dialled in would be offset by build order, and two windings in islands stepped at different
sub-tick rates would sum different numbers of float timesteps and drift apart for as long as the
world ran.

So the angle now lives on the rotor assembly. `RotorBehaviour` keeps a `shaftAngle` in radians and
advances it once per world tick, in its block-entity tick, by the speed the solve just used.
Networks solve in `SERVER_LEVEL_PRE`, ahead of every block entity, so that speed is exactly the one
every winding read for the whole solve. Each winding then adds the time it has itself stepped
through the current tick (`AcSampling.TickTimer`), which means windings in different islands read
the true angle at their own sample instants and agree at every instant, not only at tick
boundaries. Peripheral segments mirror the controller's angle every tick, so whichever segment
becomes the controller after a split carries the value on. It is saved as `ShaftAngle` on the
rotor. `IRotor.getShaftAngle()` defaults to NaN, and a rotor that returns it leaves each coupling
integrating privately as before -- which is what every pre-existing alternator test still runs.

The per-block `Phase` NBT key is no longer written or read. A world saved by an earlier build of
this branch reloads each alternator at shaft angle zero, which is one step in phase, once.

`windingsInIslandsSteppedAtDifferentRatesStayInStep` and `aWindingAddedToARunningMachineStartsInStep`
both fail when the test shaft is made to return NaN -- that is, with private integrators -- and pass
with the shared angle. That was checked by running them both ways, not by inspection.

#### What balanced three-phase buys

**Constant torque.** One winding on a resistive load puts `e*i`, a sine squared, on the shaft: the
torque swings between about zero and twice its mean at twice the supply frequency. Three balanced
windings sum `sin²(x) + sin²(x − 120°) + sin²(x − 240°) = 3/2` for every `x`, and the armature's
lag does not change that because it is the same on every phase. Measured per sub-tick, the single
winding's peak-to-peak torque is over 1.9 times its mean and the three-phase machine's is under
10⁻⁴ of its mean, at three times the mean torque.

**A neutral that carries nothing** on a balanced load, so three conductors deliver three times the
power of one phase, where three separate single-phase circuits would need six.

#### Transmission: banks of three transformers

A transformer block's two coils are isolated from each other and from ground, so three of them
wire into any of the standard banks. Put each primary coil across a line and the neutral for a star
primary, or across two lines for a delta; the same choice on the secondary side.

| Bank | Secondary voltage | Shift | Verified by |
|---|---|---|---|
| Star-star | line = ratio × supply line | 0° | `starStarAndDeltaDeltaShiftNothing` |
| Delta-delta | line = ratio × supply line | 0° | same |
| Delta-star (Dyn11) | phase = √3 × ratio × supply phase | phase +30° | `deltaStarStepsThePhaseVoltageUpByRootThree…` |
| Star-delta (Yd1) | line = ratio × supply phase | line −30° | `starDeltaMovesTheLineVoltageThirtyDegreesBack` |

None of this needed a solver change. A probe run before any of this work stamped three small
transformers exactly as `TransformerBlockEntity.buildCircuit` does, 10:10 turns into 10 Ω per phase,
and measured the delta-star phase voltage at **414.3 V, +30.0°** against an ideal 415.7 V: the
0.3 % is the winding and source resistance the load current flows through. It was the same with the
secondary neutral floating or grounded. The tests stamp the transformer the same way, including
`buildCircuit`'s swap of the two coils when the primary has more turns, and cover 10:40 and 40:10.

**Why distribution banks carry a neutral.** With loads of 10, 100 and 100 Ω on a delta-star
secondary, a connected neutral holds all three phases within 1 % of their voltage -- and a delta
primary is what makes that work from a three-wire feed, because the delta circulates the unbalanced
part instead of needing a neutral upstream. Leave the load's neutral off and its star point floats
to where Millman's theorem puts it, `V_m = Σ(V_k/R_k) / Σ(1/R_k) = 0.75 E` towards the heavy phase:
that phase collapses to a quarter of its voltage and the two light ones rise to 1.52 times theirs.
The test asserts those numbers within 3 %.

Caveats, each measured:

- **The transformer is still resistive** (§9). Ratios and shifts are right because they come from
  the ideal coupling, but the magnetising branch burns real power and nothing depends on frequency.
- **`splittingTransformers` lags on AC.** The option (off by default) splits a 1:1 transformer's two
  sides into separate islands joined by `SplitTransformerControllerWire`, which hands each side the
  other's voltage from the previous step through a two-sample average. The magnitude survives --
  0.997 -- but at 4 Hz into 10 Ω the secondary lags by **12.2° at 8 sub-ticks and 3.3° at 32**, about
  1.4 sub-ticks. In a delta-star bank that turns +30° into roughly +18°. The config comment now says
  so. Leave it off on an AC grid.
- **Transmission lines delay by a sub-tick** (§9), but only when `splittingTransmissionLines` is on,
  and it is off by default. Every split line costs one sub-tick however long it is, so the three
  conductors are never delayed by different times; three of equal length are shifted by the same angle,
  which keeps the phases 120° apart, and unequal ones are shifted by different angles (measured below).
- Transformer and variac heating and hum now use the RMS current over the tick. They squared one
  per-tick sample, so a loaded transformer at 20, 40 or 60 Hz could sit on a zero crossing and never
  warm up.

#### A bench three-phase supply

The creative sources take a phase in degrees on the end of the existing command:

```
/source set <pos> <value> <frequency> <dc_offset> <phase>
```

Three at one frequency with phases 0, −120 and −240 are a balanced L1-L2-L3 supply. The command's
phase is a phase *angle*, positive leading, where the alternator's slider is a winding *position*,
positive lagging -- both are the usual convention for what they describe, and both give L1-L2-L3
for the obvious numbers.

For that to mean anything between two blocks, their angles need a common reference, and they had
none: each integrated from wherever it was built, and a rebuild started it again from zero. In a
world both AC sources now take their angle from the game time (§3.8), so sources at one frequency
differ by exactly their offsets, through rebuilds and reloads.

#### Wye and delta on a real grid

`ThreePhaseAlternatorTest` and `ThreePhaseTransmissionTest` pin the ideal cases on a network the game
never builds: `ElectricalNetwork(false)`, so no stabilising shunt, and a source holding one node at zero
volts. The game builds its islands with `G_MIN` on, and a player's star point has no ground at all unless
a grounding rod is placed. `WyeDeltaSystemTest` rebuilds each case that way, on `Network(true)`, and
compares every measurement with a complex-number solution written out in the test rather than a recorded
figure. Every number below is printed or asserted by that test (run it with `--info` to see the printed
ones), except where the text says it was read from the code, taken from a mutation run, or comes from a
probe that was not kept. **Nothing here needed a solver change.**

**A floating star or delta is stable. The shunt decides where zero volts is, and a floating delta needs
it.** A wye machine with no neutral wire and no ground, into a 2 Ω wye load: line voltage is √3 times
phase voltage to 1 part in 10⁴ and leads it by 30°, the three line currents are balanced to 10⁻⁵ and sum
to zero to 10⁻⁹ at every instant, and the island converges. `ElectricalNetwork` puts its 1000 S shunt on
the negative terminal of the first voltage source in the island's node list, and only when no wire runs
to ground (`ElectricalNetwork.java:49`, `:603-631`). "First" means first added to the island, an order I
did not trace in game, so which node is zero is not something to rely on. In the test, blue terminals
tied: the neutral is at 0 V and each line swings 24.2 V peak. Red terminals tied: line 1, the first
winding's negative, is at 0 V, the neutral sits 24.2 V peak away and lines 2 and 3 are 41.9 V
(√3 × 24.2). Currents and line voltages are identical either way. A delta anchors its first winding's
negative corner.

The shunt is more than a choice of reference. With its stamps removed (a mutation run, reproduced but
not kept as a test) the balanced floating wye still solves, but a floating delta with one winding
reversed reads 0 A where it should read 23.6 A, and the 1 Ω unequal-conductor case below gives NaN.

**Delta.** The line current is √3 times the winding current in a delta and equal to it in a wye, all
four ways round (wye or delta machine into wye or delta load), and the three line currents stay 120°
apart to 10⁻³ degrees. A delta with every winding the right way round circulates nothing (below
10⁻⁹ A). With the middle one reversed it circulates 23.562 A RMS against 23.566 A on paper, the 2E/3Z of
§3.15 above (−0.013 %). That figure needs 32 sub-ticks and a window opened 12 s in (2 s of settling and
40 cycles, 10 s, more): the loop's L/R is 2 s, and a window opened after two seconds at 8 sub-ticks still
holds a decaying DC offset (mean −4.0 A) and reads 1.66 % high, which is the integration and the offset,
not the model.

**Unbalance, neutral and earth.** A 10/100/100 Ω wye load on a floating star, 25.13 V peak EMF:

| Neutral return | Heavy phase | Star point |
|---|---:|---:|
| None (floating) | 0.250 E | 0.75 E |
| One rod on the machine's star | 0.250 E | 0.75 E |
| Two 5000 Ω rods, one at each star | 0.2505 E | — |
| Two 50 Ω rods | 0.307 E | 0.692 E |
| Two 1 Ω rods | 0.852 E | — |
| A 10 mΩ neutral wire | 0.9955 E | ≈ 0 |

The floating case is Millman's theorem: the star goes to 0.75 E towards the heavy phase and the two
light phases rise to 1.51 E and 1.53 E, matching the paper solution. **One rod changes nothing and
carries nothing**: 1.7×10⁻¹³ A peak with the rod on the machine's star point and 1.0×10⁻¹² A on the
load's. A single reference is not a return path. It takes the place of the shunt's anchor, and that is
why the rod has to be tested on the load's star point: with nothing grounded the solver already anchors
the machine's star point, so a rod there cannot be told from no rod. With the rod on the load's star
point it is the machine's star point that sits the whole 0.75 E off earth, and every phase voltage is
unchanged. **Two rods are a poor neutral at any resistance the game can give them.** The rod is 1 to
5000 Ω (`CElectricity.java:48-49`), so a pair returns through 2 to 10000 Ω, and even at the very best the
heavy phase is still fifteen percent down where a wire holds it within half a percent. A balanced load
sends nothing down a neutral wire (below 10⁻⁶ of the line current), and the neutral wire changes no
other number.

A rod that is off, because fewer than `groundingMinimumBlocks` solid blocks surround it, still counts as
a wire to ground (`ElectricalNetwork.java:423` counts any wire with a null node, whatever its switch
state), so it stops `G_MIN` anchoring the island. The island is then referenced through the switch's
5×10⁻⁹ S off-state conductance instead. Measured with the dead rod on the machine's star point: every
voltage is unchanged and the star point drifts by 76 µV on a 25 V machine. With the dead rod on the
load's star point it is that star point that is the reference, and the machine's sits the whole 0.75 E
off it, which is what shows that the off rod really does count as ground. With that off-state
conductance set to zero the star wandered by 7.8 V (a mutation run, reproduced but not kept), so it is
that 200 MΩ leak doing the anchoring, and it is enough. A rod is also built off and stays off until its
first lazy tick, twenty ticks in (`GroundingRodBlockEntity.java:174`, `:94`), which is the same case.
The rod's damage is `R × lastRmsCurrent / 48 V` (`:130-133`), RMS on both counts, so an alternating
neutral current is judged correctly; there is no fuse in the rod. The potential the rod on the
machine's star point reaches is 1.29 V RMS (1 Ω), 6.15 V (50 Ω) and 6.65 V (5000 Ω), all far under 48 V,
because the machine is 25 V and its star point cannot rise above its EMF.

**Sub-tick rate, frequency, start-up and change.** Phase current against the paper value, 4 Hz, floating
wye: −0.20 % at 8 sub-ticks, −0.09 % at 16, −0.05 % at 32, −0.02 % at 64, converging on the analytic
figure as the rate rises. At the rate each winding asks for (32 samples a cycle, cap 64): 4.5 Hz at
8 sub-ticks −0.25 %, 10 Hz at 32 −0.24 %, 20 Hz at 64 −0.29 %, 36 Hz at 64 −0.54 %. Exact arithmetic
gives 16 and 32 sub-ticks for 10 Hz and 20 Hz, which sit exactly on a power-of-two edge; the shaft speed
reaches the winding as a float that lands a hair over, so the winding asks for the next step up. That
errs towards the finer rate. 20 Hz and 10 Hz are the frequencies that divide the world tick evenly, 4.5
and 36 are not, and all four are balanced. A machine brought from rest to 240 rpm over sixty ticks,
stepped at whatever rate its windings ask (it passes through 1, 2, 4 and 8 sub-ticks), never puts more
than 24.16 V across a winding (the EMF is 25.13 V), never moves the star off the neutral by more than
10⁻¹³ V, and arrives at the same 12.05 A and 0.0° as one that was always at speed. Hanging a 1 Ω load
across two lines of a running wye gives 36.9 A, 29.9 A and 12.05 A in the three lines: line 3 does not
change, because its current is E₃ over its own branch impedance whatever hangs between the other two.
Removing the load restores the currents to 10⁻⁶. Losing one winding leaves the other two in series,
10.44 A against 10.46 A on paper, with nothing in the third line; putting the winding back restores the
machine to 10⁻⁶ and in step.

**A whole chain.** Wye alternator, no neutral, no ground; a 10:40 delta-star bank; three 5 Ω conductors
(6.7 km of copper wire at 0.0015 Ω per item and half an item a metre, so harsh); a 40:10 star-delta
bank; a 10 Ω delta load. Each transformer is stamped as `TransformerBlockEntity.buildCircuit` does. All
voltages here are peak. The load's line voltage is 0.964 of the generator's and its phase is shifted by
0.0000°, and each bank's share of that is measured separately, because a pair wired the wrong way round
also sums to zero (−30° then +30°): the delta-star bank puts its phase voltage 30.0000° ahead of the
generator's, and the star-delta bank gives the load a line voltage exactly in step with the arriving
phase voltage, which is 30° behind the arriving line voltage. The middle of the chain is right too:
171.0 V across each star coil against four times the generator's 42.9 V line voltage, 165.8 V arriving
after the line. The two floating star points coincide to 10⁻¹² V and the line currents are balanced and
sum to zero. At the generator's terminals the chain takes 269.5 W and delivers 256.2 W, **95.1 %
efficient**. The same three conductors carrying the same load with no banks take 112.9 W and deliver
45.2 W, **40.0 %**, with the load seeing 17.3 V line to line instead of 41.3. The magnetising branch of
every transformer is a resistor (§9), so the figure is this model's, not a real transformer's.

**Conductors that are not the same length.** Wire resistance is `resistancePerItem × items`, so runs of
100, 120 and 150 blocks are 1 : 1.2 : 1.5 in ohms. Into a 2 Ω wye load, the negative-sequence over
positive-sequence line-to-line voltage (the unbalance factor) and the NEMA figure (largest deviation from
the mean, over the mean), against Millman on paper:

| Shortest run | Unbalance, solver | Unbalance, paper | NEMA |
|---:|---:|---:|---:|
| 0.05 Ω | 0.340 % | 0.341 % | 0.31 % |
| 0.25 Ω | 1.529 % | 1.531 % | 1.40 % |
| 1.00 Ω | 4.42 % | 4.43 % | 3.94 % |

Three identical runs unbalance nothing (0.0000 %). There is no three-phase motor yet (see *Not done*
below), so what an unbalanced supply *does* to a load is a single-phase question today.

**If line splitting is on.** `solver.splittingTransmissionLines` defaults to **false**
(`CSolver.java:30`), and `WorldNetworks.canWeakCouple` (`:121-124`) requires it, so nothing below
happens unless a server owner switches it on. When it is on, every split line costs exactly one sub-tick
however long it is, so three conductors are never delayed by different *times*. What differs is the
*angle* that sub-tick becomes once it has been through the rest of the circuit, and it is not a property
of the line alone. All at 4 Hz and 8 sub-ticks, a floating wye machine into a wye load, each current
against the same circuit unsplit:

- Three equal 1 Ω conductors into 2 Ω legs: each current is shifted +7.3° and is 4.9 % high, all three
  alike, so the sequence stays 120° apart and the set stays balanced.
- Unequal 1.0, 1.2 and 1.5 Ω into 2 Ω legs: shifts of +6.4°, +4.7° and +3.9° (2.4° spread), magnitudes
  +2.5 %, +5.7 %, +1.1 %, and the load's voltage unbalance goes from 4.4 % to 4.9 %.
- For that load, the shorter the line the worse: three 0.25 Ω conductors, just above the default 0.2 Ω
  threshold, are +33.6° out and 60.8 % high.
- But it is the line against the load, not the line: three 5 Ω conductors into 50 Ω legs are +43.8° out
  and 50.3 % high, so a longer line is not the safe side of the threshold.
- An unbalanced load is far worse. Three 1 Ω conductors into 10, 100 and 100 Ω legs: the heavy phase
  carries 2.83 A where it carries 0.61 A unsplit, and the two light phases 2.62 A and 2.98 A where they
  carry 0.37 A and 0.38 A.

The shift is a lead here, where §9's single-phase table shows a lag. In the same harness the same 5 Ω
line into a 50 Ω load on one phase lags by 4.18° and reads 1.94 % high (armature inductance as shipped;
with it off, −4.13°, so it is not the reactance), where three phases are +43.8° and 50.3 %. Grounding
the far star point through 1 mΩ changed nothing to four places (a probe, not kept). **I do not know why
the sign flips or why three phases are so much worse; it was not traced to a line of code.**

A split needs *every* connection between two regions to be a weak line: any other wire merges the islands
(`WorldNetworks.java:159`) and `TransmissionLine.makePortPair` returns early when both ends are already
one island (`TransmissionLine.java:509`), so a short conductor beside two long ones should leave all
three unsplit. That last inference is from reading, not from a run. The config comment now carries the AC
warning and these figures.

**What a power gauge reads on three phases.** `WattmeterWire` multiplies one current branch by one
voltage branch (`WattmeterWire.java:71-74`); the gauge and the energy meter build a series branch from
terminal 0 to 1 and a voltage shunt from 0 to 2 (`PowerGaugeBlockEntity.java:90-97`,
`EnergyMeterBlockEntity.java:101-108`). On a three-phase line it therefore reads one phase's current
times whichever voltage the player wired terminal 2 to. With terminal 2 on the star point that is 0.335
of a balanced 437 W load, one phase's share. With it on another line it is 0.502 of a resistive
balanced load, not the total. Two gauges in two lines with both sense terminals on the third line sum to
the total whatever the load: 11.78 W + 4.79 W = 16.57 W against 16.56 W taken, on a 10/100/100 Ω load.
Not changed: a gauge that knew about three phases would need a second current branch, and two gauges
already do it. **The energy meter has the same limit and a player wiring one meter into one line will
read a third, or a half, of what the load takes.**

**Wiring audit: what a player can and cannot build by hand.** Read from the code; block entities,
value behaviours and wire placement are not reachable by the headless suite, so none of this ran.

- *Transformer terminals.* Either coil can take any ordered pair of the four terminals, and click order
  sets the polarity (`TransformerBlock.java:91-133`; the first click is `terminal1`, which `buildCircuit`
  makes `P1`, `TransformerBlockEntity.java:342-343`). The one rule is that a coil's **first** terminal
  must be unused (`isTerminalUsed`, `TransformerBlock.java:175`, `TransformerBlockEntity.java:224`). The
  **second** is never checked, so the second coil can share a terminal with the first, for example
  primary T0–T1 and secondary T2–T1. The solver handles it: in a throwaway probe (not kept) six such
  shapes all converged to finite answers, one was an autotransformer boost (a 10 V source gave 19.1 V
  across the load) and the reversed-in-parallel one was the short circuit it should be. It looks
  unintended, and it is harmless, so it is left alone and reported. Nothing about the terminals makes a
  delta or a star bank awkward: coil k across lines k and k+1 for a delta, one end of each coil to a
  common connector for a star. The block flips its coils when the primary has more turns
  (`TransformerBlockEntity.java:321-332`), which moves the leakage branch and changes neither ratio nor
  phase. A core holds `turns + primaryTurns` up to 60 (small) or 240 (medium)
  (`TransformerSmallBlock.java:70`, `TransformerMediumBlock.java:76`), so the coils share one budget.
  `connectedTerminalIndex` (`:372-388`) reports only the primary's partner for a shared terminal, which
  is what the terminal-pair display would show.
- *Alternator terminals.* Each alternator block is one `AlternatorCoupling` between its two terminals
  (`CommutatorBlockEntity.java:87-96`), red and blue by decoration only (`CommutatorBlock.java:57-61`);
  nothing constrains what is wired to what. Placing a wire refuses only a terminal to itself
  (`IElectric.java:172`), an exact duplicate pair (`:179`) and a wire past its maximum length (`:192`).
  A device terminal takes light wires by default, that is copper wire, golden wire and insulated copper
  wire (`IElectric.accepts`, `:72-75`, `light_wires.json`), but the default is overridden: the medium
  transformer (`TransformerMediumBlock.java:331`), `HvBreakerBlock:120`, `HvSwitchBlock:218`,
  `ContactorBlock:86` and `HeavyConnectorBlock:62` accept any wire, so a medium transformer bank can be
  wired in heavy wire and the alternators in light. I found no limit on wires per terminal and no rule
  against a closed loop, so three alternators chain end to start into a delta, and three terminals tie
  to a star point through one `ConnectorBlock`, which is a single terminal. What can go wrong and will
  not be caught: a delta with one winding reversed circulates 23.6 A RMS (above), and the **pole-pair
  slider is per block**, so three windings set to different pole pairs run at different frequencies and
  nothing warns (the goggles show each block's frequency, `CommutatorBlockEntity.java:122`). Winding
  angles are in 15° steps (`AlternatorWindingAngleBehaviour.STEP_DEGREES`), which lands on 120° and 240°
  exactly.
- *Grounding rod* as a neutral: works as a reference and as one half of a return path (above). It is a
  poor neutral, has no fuse, and its damage figure is RMS-correct.
- *`splittingTransformers`* is off by default (`CSolver.java:31`, the key is spelled
  `splittingsTransformers`), applies only to 1:1 transformers (`TransformerBlockEntity.java:347`), and
  its config comment already says to leave it off on AC. The only ways to have it on are the server
  config, or the Nether transformer, which builds a `SplitTransformerControllerWire` unconditionally
  (`NetherTransformerBlockEntity.java:67`) because it links two dimensions. Whether AC should switch it
  off automatically was considered and not done: `buildCircuit` runs when the coil is wound, before any
  source is connected, so it cannot know the island will be AC, and rebuilding when the first AC source
  arrives needs a hook that does not exist. That is not small and it is not clearly right (a DC grid
  gains from the option), so it is left as a follow-up rather than guessed at.

**What none of this establishes.** The headless suite cannot reach block entities, value behaviours,
the winding screen, wire placement, rendering, the config screen or networking, and its islands are
plain `ElectricalNetwork`s rather than the `GraphedElectricalNetwork` the game builds. Every wiring
statement above is from reading the code. **Nothing here has been checked in game.**

#### Not done

- **No three-phase motor.** A motor is still one coil. A rotating-field motor -- several motors on a
  shaft with winding angles, self-starting, reversed by swapping two lines -- is the natural next
  step and is its own subsystem; until it exists, three-phase pays off in torque and conductors, not
  in what it can drive.
- **Separately driven alternators are not synchronised.** Two machines on two shafts each run their
  own speed controller, so their phases drift. Whether the once-per-tick torque feedback produces
  enough synchronising torque to pull paralleled machines into step is untested.
- **Nothing names the vector group.** Dyn1 versus Dyn11 is which way round the secondary star is
  wired; nothing checks it.

### 3.16 Why a generator's reading moves, and how much of it is real

From a player testing the first release: the generator reads about 225 V RMS but dips to about
217 V, and the waveform looks like a slowly rising squarish sine. Both were measured rather than
guessed at, and the answers are different for the two halves.

#### The squarish waveform: the sample ceiling was a smaller cause than first written

A machine asks for `acSamplesPerCycle` samples per cycle and is refused above `acMaxSubTicks`. At
the old ceiling of 32 the request is met up to 18 Hz and cut above it:

| Pole pairs at 272 rpm | Frequency | Samples per cycle at ceiling 32 | at 64 | at 128 |
|---|---|---|---|---|
| 1 | 4.5 Hz | 35.3 | 35.3 | 35.3 |
| 4 | 18.1 Hz | 35.3 | 35.3 | 35.3 |
| 8 | 36.3 Hz | 17.6 | 35.3 | 35.3 |
| 11 | 49.9 Hz | 12.8 | 25.7 | 51.3 |
| 16 | 72.5 Hz | 8.8 | 17.6 | 35.3 |

The first version of these notes blamed the staircase on those sample counts. That was only partly
right, and section 5.2 ("Why the trace looked square") has the real cause: the multimeter drew each
sample as a flat step whenever the window held fewer samples than the plot had pixel columns, so
even 51 samples a cycle at a ceiling of 128 stair-stepped on screen. What the ceiling really sets
is how finely the SOLVER steps, and that still matters, because the theta-method's accuracy on
reactive loads improves with the sample count (section 3.14).

The ceiling now defaults to **64**. That costs nothing on a machine below 18 Hz, because a machine
only asks for what its frequency needs, and it doubles the solve rate on the ones that were being
refused. It is not free above that, and on an island with a nonlinear part it is far from free: the
solver iterates at every sub-tick when a diode, tube or arc is present, and a six-diode bridge fed by
three windings at 50 Hz measured **29.9 ms per tick at a ceiling of 64 and 53.1 ms at 128**, against
0.04 and 0.07 ms for the same machine on a linear load. A tick is 50 ms for the whole server. Those
figures are from one probe run on a loaded machine, so read them as an order of magnitude.

#### The RMS window now spans whole cycles

The meter's RMS was taken over the displayed window, which is eight cycles of the measured
frequency rounded to whole samples -- so it always held a part cycle, and the reading moved as the
waveform walked through it. Worth up to 0.4 % at 50 Hz, and more when the frequency estimate is
out.

Truncating to a whole number of samples does not fix it: at 12.8 samples a cycle no sample count is
a whole number of cycles, and 89 samples out of 102 reads *worse* than the 102 did (0.46 % against
0.40 %, measured). The window therefore ends part way through a sample, the oldest sample carrying
the leftover fraction as its weight. That takes the same case to **0.13 %**.

#### The rest of it is the prime mover, not the electrics

Neither of those is worth 3.5 %, so the rest was measured on a shaft that ticks exactly as
`RotorBehaviour` does -- same friction clamp, same `v += force / 20 / inertia`, same Kp/Kd governor
with the shipped constants. A machine making about 224 V into 12 Ω, RMS read over a sliding
eight-cycle window as the meter reads it:

| Case | Mean | Ripple |
|---|---|---|
| Strong drive, one winding | 224.5 V | 0.06 % |
| Strong drive, three windings | 224.9 V | 0.06 % |
| Four times the rotor inertia | 224.5 V | 0.04 % |
| Self-excited, shunt field coil | 281.6 V | 0.07 % |
| Drive at its limit (`maxForce` 125) | **189.3 V** | **2.46 %** |

So the electrics hold still to a few hundredths of a percent, and what does not hold still is the
shaft. A prime mover that cannot supply the torque the load is taking lets the speed fall until the
two balance, and the EMF falls with it -- a machine that should read 224 V reads 189 V and wanders
much more. The cure is input power, a heavier rotor, or a lighter load; it is not electrical.

Worth knowing about the per-tick RMS: `AbstractElectricWire.rmsCurrent()` covers one world tick,
which at 4.53 Hz is 0.23 of a cycle, and the RMS of a quarter cycle swings by more than two to one
depending where it falls. That is why the wire smooths it into `lastRmsCurrent()` for anything that
compares against a threshold, and why the measurements above use a sliding whole-cycle window
instead. A test that measures per-tick RMS is measuring its own window.

`GeneratorVoltageRippleTest` pins all five rows; `WholeCycleRmsTest` pins the window.

#### The governor's own droop, and why it was raised to Kp=0.99

A player report: their build could only land within 0.4 Hz of 60 Hz, even under an ordinary,
non-overloaded load -- distinct from the "drive at its limit" row above, where the prime mover
genuinely cannot supply the torque. `RotorBehaviour`'s speed loop is proportional-plus-derivative,
and a PD loop always leaves a steady-state error under sustained load; there is no misuse here,
just an incomplete controller. Measured directly (the same 12 Ω load as the table above, drive
otherwise unlimited): the shaft settled **1.4361 rpm** below `TARGET_RPM` at the shipped Kp=0.85,
which is 0.31 Hz at 13 pole pairs -- the same order of magnitude as the report.

A full PID (adding an integral term) was prototyped and rejected. The steady-state droop can be
driven to exactly zero that way, but only by having the integral term supply, by the time it
converges, a correcting force equal to the *entire* load -- and `RotorBehaviour`'s force source is
one-directional (`Math.min(Math.abs(force), maxForce) * Math.signum(target)`, never negative), so
it cannot brake. The moment that load is removed, the same force keeps being applied for a while
with nothing left to balance it, and the shaft overshoots the target by roughly the size of the load
it was compensating -- recoverable only by the small constant friction term, over several seconds.
For a player deliberately running close to `rotorRPMMax` to reach a chosen frequency, that overshoot
can reach the overspeed check (`RotorBehaviour.OVERSPEED_TICKS`) and destroy the block outright. This
is not a tuning mistake to fix with a better clamp -- it is inherent to closing an integral loop with
an actuator that cannot reverse.

Raising Kp instead has none of that risk: the closed loop `v' = (1 - Kp) * v + Kp * target` is a
convex combination for any `Kp` in `(0, 1]`, so it is a **monotonic contraction toward the target and
cannot overshoot it**, regardless of how large the load or how long it has been applied -- at the
boundary Kp=1 it is deadbeat (`v' = target` outright). Above Kp=1 the `(1 - Kp)` weight goes
negative and the loop starts oscillating (decaying until Kp=2, undamped at exactly 2, diverging
beyond it), which buys nothing over the deadbeat case at Kp=1, so there is no reason to ever want it.
Measured droop at the same 12 Ω load: **0.0209 rpm at Kp=0.99**, a 69x cut, which is 0.0045 Hz at 13
pole pairs -- below what a player can distinguish from exact. It does not reach zero at Kp<1, only
asymptotes toward it, but it carries no new failure mode. `rotorKp`'s config gained an upper bound of
1 (it previously had none) so a misconfigured server cannot push it into the oscillating region. As a
side effect, the tighter loop also suppresses most of the single-phase torque-ripple wander from
§3.16's first report above -- that table's numbers are all measured at the new Kp=0.99, down
substantially from the Kp=0.85 figures the first version of this section quoted.

`GeneratorVoltageRippleTest.theGovernorHoldsCloseToTargetSpeedUnderOrdinaryLoad` pins the droop
figure; it fails against the old Kp=0.85 by construction (checked before the fix landed).

**Existing worlds keep whatever `rotorKp` value is already written into their config file** --
NeoForge configs persist every value, including defaults, on first generation. Raising the code
default only changes newly generated configs; a server that wants the fix on an existing world needs
`rotorKp` edited by hand to `0.99` (or anywhere up to the new bound of 1).

---

### 3.17 Reading AC through the multimeter and the creative source

A tester's report, distinct from §3.16's: a creative-source-driven golden wire (3 mΩ, easily enough
overcurrent to burn) failed to overheat at frequencies that divide 20 Hz evenly, smoked instead of
burning at odd multiples of 5 Hz, and burned normally everywhere else -- and the multimeter tooltip
and the creative source's own goggle readout showed near-zero values at the exact same frequencies,
tracking a transformer's turns ratio as if reading "a parallel DC world."

**Root cause, confirmed:** `MultimeterChannel.measure()` and `CreativeSourceBlockEntity`'s goggle
tooltip both read a raw instantaneous voltage or current -- a single sample taken once per world
tick. `BaseWireEntity.heatingCurrent()`'s own doc comment already describes exactly this failure
mode for wire heating ("a wire carrying 10 A peak at 10, 20, 40 or 60 Hz sampled exactly zero
heating"), because the phase advance per world tick, `2*pi*f*0.05`, lands on the same point of the
sine every tick whenever `f` divides 20 Hz evenly, and lands alternately on a zero crossing and a
peak at odd multiples of 5 Hz -- exactly the reported 0/5/other pattern.

**What was NOT the bug, verified by measurement:** the solver itself.
`AbstractElectricWire.rmsCurrent()`, driven through the real `SubTickScheduler` at the correct
per-frequency sub-tick count, reads correctly at every frequency from 5 to 60 Hz including the
exact aliasing points --
confirmed with a throwaway test reproducing the tester's exact circuit (10 V peak, 3 mΩ, swept
0-60 Hz) before any fix was written. `WireEntity.heatingCurrent()` already used `rmsCurrent()`, not
the instantaneous value, so wire burnout itself was never actually broken -- the tester's read of
"is it burning" was very likely formed by watching the (genuinely broken) tooltip and creative
source readout, which *did* alias, rather than the wire.

**The fix, in three parts:**

1. **Multimeter tooltip and needle** now read `MultimeterTrace`'s existing whole-cycle RMS
   (`rms(channel, frequency)`, already used correctly by the trace/scope screen) instead of the
   instantaneous sample, whenever `MultimeterTrace` can confirm its ring buffer actually belongs to
   the stack being rendered (a new `MultimeterTrace.matches(ItemStack)`, needed because the trace is
   one global buffer that only ever tracks the main-hand meter). Falls back to the old instantaneous
   reading for the off-hand meter or a probe with no history yet, so nothing regresses there.
2. **The creative source's goggle tooltip** now reads a real RMS current (voltage source) or RMS
   voltage (current source) instead of the instantaneous value. `ACVoltageSourceCoupling` and
   `ACCurrentSourceNode` gained the same accumulate-over-sub-ticks-then-divide scheme
   `AbstractElectricWire` already uses (`IMultiHooks.prepare`/`postMicroTick`, `getRmsCurrent`/
   `getRmsVoltage`) for whichever quantity the source does *not* fix exactly by construction -- the
   one it does fix (its own programmed output) already had an exact RMS accessor and needed nothing
   new.
3. **A separate, unrelated bug in the same report:** `/source set <pos> <value> 0` (an *explicit*
   zero frequency) output 0 regardless of `<value>`, because the command placed `<value>` into the
   sine's amplitude rather than its DC offset, and `amplitude * sin(2*pi*0*t + 0)` is `amplitude *
   sin(0)`, i.e. zero. Omitting the frequency argument entirely took a different, correct code path
   -- which is why "set a DC value" and "explicitly set frequency 0" behaved differently despite
   being physically the same request. Now frequency 0 always folds to a plain DC output (amplitude
   plus any dc_offset given, summed, since neither means anything separate from the other without an
   oscillation), whichever command form asked for it.

**Also changed, requested rather than a bug:** `<value>` in `/source ... set` is now read as RMS
when the frequency is non-zero, matching how a real meter and this document normally speak about an
AC supply (`ACVoltageSourceCoupling`'s "Amplitude is peak, not RMS" -- the command previously took
the peak directly, silently, with no conversion). §3.15's example above and §3.8's example both
predate this: `/source set <pos> <value> <frequency> <dc_offset> <phase>` still parses exactly as
shown, but `<value>` there is now RMS, not peak. Two additive command forms exist alongside the
original: `/source dc set <pos> <value>` for a pure DC source with no AC-only arguments to think
about, and `/source ac set <pos> <value> [frequency] [dc_offset] [phase]`, grammatically identical to
the original `set` past the first two arguments. The original flat form is unchanged and not
deprecated -- existing macros keep working.

**Also added:** a second click-and-hold slider on the creative source block,
`CreativeSourceFrequencyBehaviour`, so frequency can be set in-world without a command. Amplitude
keeps the north/south faces, frequency takes east/west, both using the same box position template
`CenteredSideValueBoxTransform` already rotates onto whichever side is active. Both sliders'
callbacks now go through one shared `applySliders()` rather than each calling `setValue`
independently, so moving one can never silently zero the other's setting -- the same
frequency-0-means-DC rule as the command fix, applied to the slider.

#### Follow-up: the tooltip fix only worked with the graph open

A player report on the fix above: the tooltip read correctly once the multimeter's graph screen had
been opened, and reverted to the aliased instantaneous value the moment it was closed. Real bug, and
a different one from the aliasing itself.

`MultimeterWatchers` gates the server's sub-tick sample stream on the graph screen being open,
deliberately -- that stream can run at hundreds of samples a tick and is the only part of the meter
that costs real bandwidth, and only the graph can even draw a waveform at that resolution. The
tooltip fix above assumed `MultimeterTrace`'s ring buffer always held genuine sub-tick history to
take a whole-cycle RMS from, but with the screen closed that stream never arrives, and the ring
buffer's 20 Hz fallback path (`MultimeterTrace.sample`) fills it with exactly the same aliased
instantaneous reading the fix was meant to replace -- averaging RMS over samples that are themselves
all aliased to the same wrong phase recovers nothing, however many of them there are.

The fix keeps the expensive stream gated on the graph exactly as before, and adds a second, cheap
one that is not: `WorldNetworks.attachProbeSamplers` now hooks a `ProbeSampler` to every held,
connected multimeter's channels every tick, watched or not -- the hook itself costs an array write
per sub-tick, nothing on the wire. `flushProbeSamplers` then sends a watching player the full
waveform exactly as before, and sends everyone else a single float per channel: the tick's own RMS,
computed server-side from the same samples (`ProbeSampler.rms()`, the same sum-of-squares
`AbstractElectricWire.rmsCurrent()` already uses) rather than shipped raw, over a new
`MultimeterRmsS2CPacket`. A handful of bytes a tick, not the waveform. `getRmsMeasurement` now tries
three sources in order: the graph's own whole-cycle RMS when watching, this per-tick RMS when not,
and the raw instantaneous reading only when neither has arrived yet (the off-hand meter, or a probe
connected moments ago).

`ProbeSamplerTest.rmsOfAFullCycleTickMatchesTheKnownRms` pins `ProbeSampler.rms()` itself against a
known 10 V peak sine; seen failing first against a mutation that returned the first sample instead
of the true RMS.

#### Follow-up to the follow-up: the new RMS path was never actually reached

The fix above shipped the right server-side infrastructure and still did not fix the report: a
player measuring a creative voltage source still saw a near-zero reading (0.023 mV) with the graph
closed. The infrastructure was sound; the client-side code that was supposed to use it had a real
bug, found by re-reading `getRmsMeasurement` line by line against what each piece it calls actually
means rather than what it was assumed to mean.

`MultimeterTrace.size(channel) > 0` was read as "this channel has real sub-tick history," and it does
not mean that. The 20 Hz fallback path (`MultimeterTrace.sample`, the one that runs when the graph is
closed) writes into the *exact same ring buffer* using the raw aliased instantaneous reading --
that is the whole mechanism the graph itself falls back to when it has nothing better, and it has
always filled `filled[channel]` the same way real sub-tick samples do. So `size(channel) > 0` became
true within about one tick of picking the meter up, regardless of the graph, and `getRmsMeasurement`
took the "take a whole-cycle RMS from the ring buffer" branch every time -- computing an RMS over a
buffer entirely full of aliased samples, which recovers nothing, exactly as this section's own
opening paragraph already said averaging aliased samples cannot do. The new, correct,
server-computed `MultimeterRmsS2CPacket` value sitting right below it in the same method was never
even reached.

The actual signal for "does this ring buffer hold real sub-tick history" already existed:
`MultimeterTrace.receivingSubTicks()`, the same flag `sample()` itself uses to decide whether to run
its own 20 Hz fallback at all. `getRmsMeasurement` now checks that first, and only trusts the ring
buffer's whole-cycle RMS while it is true; otherwise it falls through to the per-tick server RMS
exactly as originally intended.

Not verified by the automated suite -- this is client rendering state keyed off a live `Level` and
`ItemStack`, outside what the headless suite can construct, the same limitation as everything else
in this section. The full 466-test suite is unaffected either way, since none of it exercises this
method. This is now the second time in this feature's history that a fix here shipped unverified in
a live client and was wrong; the honest thing to record is that this whole area -- `MultimeterItem`,
`MultimeterTrace`, `MultimeterItemRenderer` -- has no live-client verification at all yet, only
careful reading, and a player report is what has caught both mistakes so far.

#### Follow-up: the creative source's own slider was still peak

Also requested: the in-world amplitude slider should set RMS voltage, matching the command fix
above, rather than the sine's peak. `CreativeSourceBlockEntity.applySliders` now converts the
slider's value by `sqrt(2)` before calling `setValue` whenever the frequency slider is non-zero,
exactly mirroring `/powergrid source ac set`'s own conversion; a frequency of zero still means plain
DC, where the typed value is used directly with no conversion, since peak and RMS are the same
number there.

**Not verified:** the actual in-game look of the tooltip, the goggle readout, and both sliders --
all outside what this project's headless test suite can reach (per the trap table above). What is
verified: `ProbeSampler.rms()` against a known sine (new test, above), the full solver/scheduler
behavior the whole of §3.17 depends on (verified earlier in this section), and the full test suite,
466 tests, 0 failures. The actual client/server round trip of the new `MultimeterRmsS2CPacket` --
whether the needle and tooltip really do read correctly the moment the graph is closed -- needs a
live client and has not been run.

### 3.18 Electric arcs

The spark gap was a fixed 1 Ω `SwitchedWire` and the HV switch a random 0.5–5 Ω resistance, so
both dropped a voltage proportional to current. Four commits replace that:

| Commit | What |
|---|---|
| `1d4d5b36` | `ArcWire`: electrode fall plus column gradient times gap length, plus a small channel resistance. Measured: 20× the current gives 8.6 % more arc voltage |
| `466abad5` | `SparkGapBlockEntity` builds an `ArcWire`; the setting becomes a gap length through `arcDielectricStrength`; arc power reaches `ThermalBehaviour` |
| `7ce36f7a` | `ArcFlash`: cutting a live wire or unplugging a live cord releases arc energy, falling as 1/r² |
| `20a83fea` | `HvSwitchBlockEntity`: an `ArcWire` in parallel with the contacts replaces the random resistance and random clearing |

- **Stamped as a Norton source, not an `ISolverHook`.** Fixed conductance plus a static residual,
  so an island with an arc keeps the linear fast path (§4).
- **AC extinguishes, DC does not.** The arc goes out at a current zero, detected by the current's
  sign changing between two sub-ticks (never by magnitude, which misses zeros at 72.5 Hz), and
  restrikes only if the voltage beats a reignition level recovering over `arcDeionisationTime`.
- Config: `arcElectrodeFall`, `arcColumnGradient`, `arcChannelResistance`,
  `arcDielectricStrength`, `arcDeionisationTime`, `arcFlashJoulesPerDamage`,
  `arcFlashPartingTime` (`CElectricity`).
- **Verified:** `ArcWireTest` (7 tests) covers `ArcWire`; `ArcFlash` evaluates the same voltage
  law, so it is covered only indirectly. Placing a spark gap threw an NPE from `466abad5` until
  `3a79e3dd`, found on the dev dedicated server.
- **Not verified in game:** the spark gap, the HV switch state machine and the arc flash's damage
  and reach. Block entity and entity code cannot run in the test JVM.

#### Thyratrons on alternating current

Upstream 0.6.2 added `ThyratronWire`, a grid-controlled gas tube. Like the arc it is a Norton
source and not an `ISolverHook`, and it decides from the previous solve in `preSolve()`. But it
went out only after **two consecutive** sub-ticks below the holding current. That grace is counted
in sub-ticks. On a DC island one sub-tick is a world tick and nothing notices. On an AC island
`preSolve()` runs at every sub-tick, and a lit tube conducts both ways, because its offset
`Vh * G` is unsigned. So every sub-tick of grace was reverse conduction past the current zero.
With 20 mH in series the tube also struck more than once a cycle (table below). That is
measured. The cause is most likely the ring described under "Inductive loads" below, started by
interrupting a larger reverse current; that was traced on the fixed code, not on upstream's.

The fork uses the arc's rule instead: the tube goes out at the **first** sub-tick that sees the
current below the holding current, with no grace. The `isConverged()` guard stays. Upstream's
`V <= 0` test is dropped. While lit, `V = Vh + I / G`, so V cannot reach zero until
`I <= -Vh * G`, and with Vh >= 8 V and G = 50 S that is -400 A or less. The current has passed
the holding current long before that. `ColdCathodeRegulatorTubeWire` and `NeonBulbWire` keep
their own two-sub-tick grace; they are untouched here.

`ThyratronAcTest`: 100 V peak at 50 Hz through a load into the tube, grid tied to the cathode
(strike at 60 V), with the board's defaults Vh = 12 V, Ih = 8.3 mA and G = 50 S. The window is
500 cycles after a 40-tick warm-up. The loads are 10 Ω, and 10 Ω with 20 mH in series.

| Sub-ticks | Upstream, 10 Ω: reverse samples/cycle, min I | Upstream, 20 mH: strikes/s | Fixed, both loads: strikes/s, reverse samples/cycle |
|---|---|---|---|
| 32 | 2, -8.25 A | 80 | 50, 1 |
| 64 | 2, -4.56 A | 110 | 50, 1 |

The six tests fail on upstream's `preSolve()` and pass on the fix. Upstream's eight DC tests in
`ThyratronTest` pass unchanged.

**What is left, and how it scales.** Two residuals remain, and both come from deciding on the
previous solve.

- **Firing lag.** The tube strikes on average about 1.5 steps after the supply crosses the
  strike voltage: up to one step because the supply is sampled, plus one because the decision
  uses the previous sub-tick.
- **Reverse conduction.** There is exactly one reverse sample per cycle, the sub-tick that first
  sees the zero. It is bounded by how far the supply moves in one step, `A * 2 pi f * dt / R`.

The reverse charge falls roughly as dt², because both its current and its duration are
proportional to the step. The lag is linear in dt and dominates the error in the mean. Measured
on the 10 Ω load, by a throwaway probe using the same rig (the test itself runs 32 and 64):

| Sub-ticks | Step | Mean strike (ideal 36.9°) | Min I | Reverse charge/cycle | Mean I (ideal 2.394 A) |
|---|---|---|---|---|---|
| 16 | 56.3° | 123.8° | -8.25 A | 15.2 mC | 0.404 A (-83 %) |
| 32 | 28.1° | 78.8° | -4.10 A | 3.39 mC | 1.726 A (-28 %) |
| 64 | 14.1° | 59.1° | -2.18 A | 0.94 mC | 2.105 A (-12 %) |
| 128 | 7.0° | 47.8° | -1.20 A | 0.28 mC | 2.271 A (-5 %) |

Both loads, 10 Ω and 10 Ω with 20 mH, strike exactly 50 times a second at all four rates. For
scale, the forward charge per cycle is 47.9 mC. At 16 sub-ticks the step is half the 106° window
in which the anode is above the strike voltage, so phase control there is coarse. A thyratron on
a mains-frequency island wants `acMaxSubTicks` at 64 or more. Removing the residuals completely
would need a re-solve inside the sub-tick or a Newton hook, and the hook would cost the island
the linear fast path (§4). Neither is worth it for a residual that halves with every doubling of
the rate. That holds for these two loads only. A more inductive load breaks the scaling, as follows.

**Inductive loads of about 0.1 H and up still chatter, on upstream and on the fix.** The
board's `InductorComponent` runs from 0.1 µH to 1 H with a 0.1 H default, so this is an ordinary
build. Same rig, `LRSeriesWire(L, 10 Ω)` as the load, measured by a throwaway probe that was then
deleted; strikes per second against a true 50, at 16 / 32 / 64 / 128 sub-ticks:

| L | Upstream | Fixed | Fixed, `integrationTheta` = 1 |
|---|---|---|---|
| 20 mH | 50 / 80 / 110 / 230 | 50 / 50 / 50 / 50 | 50 / 50 / 50 / 50 |
| 0.1 H | 50 / 100 / 150 / 300 | 75 / 110 / 150 / 219 | 50 / 50 / 50 / 50 |
| 0.5 H | 60 / 100 / 150 / 250 | 70 / 100 / 145 / 170 | 50 / 50 / 50 / 50 |
| 1 H | 60 / 100 / 150 / 250 | 60 / 103 / 155 / 180 | 50 / 50 / 50 / 50 |
| 2 H | 60 / 100 / 150 / 250 | 60 / 110 / 130 / 450 | 50 / 50 / 50 / 50 |
| 5 H | 50 / 110 / 150 / 300 | 60 / 100 / 210 / 450 | 50 / 50 / 50 / 450 |

It gets worse as the rate goes up, the opposite of the residuals above. The fix carries fewer
reverse samples than upstream throughout (0.1 H at 64 sub-ticks: 145 a second against 350), but
it does not cure the chatter. A per-sub-tick trace at 0.5 H and 64 sub-ticks shows the
mechanism. The tube goes out on the one reverse sample, -0.16 A. Forcing the inductor current to
zero in one step puts +275 V across the inductor and the anode at -366 V. On the next step the
theta-method's history term, `(1 - theta) / theta` = 0.82 times the last voltage with the sign
flipped, swings the inductor to -225 V. That lifts the anode to +147 V in the middle of the
reverse half-cycle, over the 60 V strike, and the tube restrikes and conducts in reverse. The
20 mH load rings too (+92 V, -76 V, +62 V, ...), but its ring is smaller than the reverse supply,
so the anode never reaches 60 V. The right-hand column is the evidence that the ring is the
cause: with backward Euler, which does not ring, the chatter goes away except in the corner
below. That column changed `ITimeAwareWire.DEFAULT_THETA` for the probe only. Setting
`integrationTheta` to 1 in game is not a fix, because it brings back the 37° phase error of
§3.14.

**A latching corner.** The first solve after a strike applies only theta of the step's voltage
to the inductor, so the current there is about `theta * (V - Vh) * dt / L`. If that is below
the holding current, the fixed tube goes out at once and never latches. With a 60 V strike,
that happens at 2 H and 128 sub-ticks (about 5.2 mA against Ih = 8.3 mA) and at 5 H and 64.
Mean anode current there is 0.0003 A at 2 H/128 and 0.0002 A at 5 H/64. Upstream's grace let
it conduct something, 0.0705 A and 0.0153 A, and backward Euler gives 0.0886 A and 0.0327 A.
Upstream chatters in this corner too, so it is a narrow regression inside a region that was
already broken. It lies beyond the board inductor's 1 H and the default `acMaxSubTicks` of 64.
A grid-lowered strike voltage near Vh shrinks `V - Vh` and would move the corner to much smaller
inductances. That follows from the formula and was not measured.

Two latching graces were tried and not adopted:

- **Skip the holding test on the first solve after a strike.** It latches 2 H at 128
  (0.0914 A, 50 a second), but 5 H at 128 still strikes 300 times a second. It also adds a
  second reverse sample to every restrike the ring causes: 0.1 H at 64 goes from -1.17 A to
  -1.71 A minimum and from 145 to 160 reverse samples a second, and 20 mH at 16 sub-ticks falls
  from 0.164 A to 0.057 A mean.
- **The same grace, only while the current is forward.** The 10 Ω and 20 mH figures do not
  change, and 2 H at 128 latches. But 5 H at 128 still strikes 150 times a second, and inside
  the chatter region it moves both ways (0.1 H at 64: 150 to 120; 1 H at 64: 155 to 170).

Neither one touches the ring, which is the actual cause. The usual cure in circuit simulators
is a backward-Euler step, or a reset of the history term, on a branch whose current has just
been switched. That changes every reactive branch the solver has. It has not been tried or
measured here.

- **Not verified in game.** `ThyratronComponent` still samples `isLit()` once per world tick for
  the block's LIT state and fire sound, so on AC those alias (the contactor row of §3.13). That
  is a separate change.

#### Upstream's tubes in the sub-tick solver: known gaps

The 0.6.2 merge brought the pentode and thyratron, and renamed the electron tube to the triode.
Besides the thyratron fix above, review of the merge found three things that were left for a
later release. None of them was measured in game; the first two were found by reading the code.

- **`power()` on multi-electrode parts.** On a sub-stepped island the fork averages `V * I`
  over the sub-ticks for `power()`, not `internalPower()`. Parts that override `internalPower()`
  (the tubes, with the cathode on node 1; the BJT and VFET) therefore report the wrong power,
  with the wrong sign for the tubes, on AC islands. DC islands are unaffected.
- **Newton iterations on the triode and pentode.** Both limit the change of their linearisation
  to 0.4 V per iteration from the previous iteration's voltages, so a sub-tick that starts far
  from the last solution walks there 0.4 V at a time. Not measured; `PerTickCostBench` is the
  place to measure it before changing the limiter.
- **Inductive loads on the thyratron** (above): chatter with about 0.1 H or more is reduced, not
  solved.

---

## 4. The linear fast path

This is independent of AC and helps existing DC grids. It should be reviewable on its own.

A network with no `ISolverHook` is **linear by construction**: nothing relinearises the system
between iterations, and `computeResidual()` reduces to a copy of the RHS (static residuals are
stamped by `ElectricalNetwork.computeRHS()` *outside* the Newton loop). So `A x = b` is solved
exactly by one triangular solve.

The Newton loop reaches the same answer but cannot know it is done without measuring. With
`SCALING = true, ROW_EXCHANGE = false`, one sub-tick of a linear network costs:

```
iteration 0:  computeResidual, mult, subtract, norm  ->  solve
line search:  computeResidual, mult, subtract, norm  ->  accept immediately
iteration 1:  computeResidual, mult, subtract, norm  ->  break
-------------------------------------------------------------------
3 residual builds, 3 matrix-vector products, 1 solve
```

`singleTickLinear()` does one residual build, zero matrix-vector products, and one solve.
Equilibration and factorisation reuse are unchanged, so the only work removed is the work that
existed solely to detect convergence.

Warm-up is still honoured: the fast path replicates the converged branch of
`verifyConvergence()`, including the `warmUpTicks` decrement, and a singular system still
collapses to the zero state rather than propagating NaN.

**This is an operation count, not a measurement.** Nothing here was profiled. The real saving
depends on network size and on how much time is spent inside the solve versus around it.

The nonlinear (Newton) path is written up, with measurements, in [perf/newton.md](perf/newton.md).

### Performance work

Later work, each with its own measurements, in `docs/perf/`:

| File | Covers |
|---|---|
| [scheduling.md](perf/scheduling.md) | `RateLadder`, the `SolveGovernor` tick budget, `SubTickScheduler` and the lockstep union-find |
| [kernel.md](perf/kernel.md) | The linear solve path and per-sub-tick overhead, including `OrderedSparseLu` |
| [newton.md](perf/newton.md) | Nonlinear solves: Newton systems as a low-rank update (`LowRankUpdate`) |
| [threading.md](perf/threading.md) | Opt-in parallel island stepping (`ParallelIslandStepping`, `parallelIslands`) |
| [audit.md](perf/audit.md) | Per-tick costs outside the solver |

---

## 5. Player-facing controls

### 5.1 Pole-pair slider on the alternator

Pole pairs set the electrical frequency, and that is a decision with a real cost attached, so it
is exposed where the player makes it rather than buried in a config file. Right-click and hold on
the flat side of an alternator clockwise of its facing, seen from above, opens Create's standard
value slider, 1 to 16 pairs, and the readout shows the resulting frequency at the shaft's speed
ceiling. The opposite side carries the winding angle (§5.4).

| Pole pairs | f at 272 rpm | Sub-ticks at 32 samples/cycle |
|---|---|---|
| 1 | 4.5 Hz | 8 |
| 4 | 18.1 Hz | 32 |
| 11 | 49.9 Hz | 128 |

Reaching mains frequency therefore costs **16× the solver work** of the default, on any island
holding that machine, and `acMaxSubTicks` (default 64, see §3.16) has to be raised to 128 to match
or the waveform is under-sampled. That trade is the whole reason the number is a visible control.

Implementation notes for review:

- `AlternatorPolePairsBehaviour extends ScrollValueBehaviour`. Despite the name, that class is
  Create's **click-and-hold slider** — the scroll-wheel path is gone in 6.x, and the class
  implements `ValueSettingsBehaviour`, which is what `ValueSettingsInputHandler` drives.
- The behaviour is added **only when the block is an `AlternatorBlock`**. Three blocks share the
  commutator block-entity type, and behaviours are a plain map that every consumer iterates and
  skips on miss, so conditional registration is safe. `RotorBlockEntity.addBehaviours` already
  reads `getBlockState()` for the same reason. Every read of the field is null-guarded.
- It is created **before** `ElectricBehaviour`, because that constructor runs `buildCircuit()`
  immediately and needs the selected value.
- Create's slider always sweeps from zero, so `getValueSettings`/`setValueSettings` shift by one
  to keep the leftmost notch meaning "1 pair". `getPolePairs()` floors at 1, so a world saved
  before this existed reads a missing key as 0 and degrades to a single pair rather than to an
  invalid machine.
- `ScrollValueBehaviour.read` assigns its field without firing the callback, so
  `CommutatorBlockEntity.read` pushes the loaded value into the coupling by hand.

Changing pole pairs deliberately does **not** reset the shaft angle. The electrical angle is
`p * theta`, so the output waveform steps discontinuously either way, but leaving the mechanical
angle alone keeps the machine where the shaft actually is and avoids yanking the phase reference
out from under the rest of the grid.

### 5.2 Multimeter trace screen

Right-click in the air holding a connected multimeter to open a plot of everything it is
watching against time. Shift-right-click still clears it as before.

**The meter holds up to four channels at once.** Clicking two terminals creates a voltage
channel; clicking a wire creates a current channel. Each new probe appends, and a fifth drops the
oldest — refusing instead would be hard to tell apart from a missed click. Every channel is
validated independently each tick, so walking away from one probe drops that one and leaves the
rest measuring.

Channels live in the item's NBT rather than only on the client, which they have to: for a trace
to stay *live* the server must be measuring it. `MultimeterChannel` owns one probe — its
serialisation, its distance and validity checks, and its reading — replacing the loose `Pos` /
`Neg` / `UUID` keys that could only ever describe one probe. Those keys survive as the holding
place for a voltage pair between its first and second click.

**Each channel is drawn on its own vertical scale**, like the per-channel gain on a real
oscilloscope. That is not a luxury here: a voltage channel and a current channel share no
meaningful axis, and a 200 V trace would flatten a 2 A one onto the zero line. Each trace is
normalised to its own peak and its full-scale value is printed in its own colour, so shapes stay
comparable and magnitudes are stated rather than implied. Probe leads render in the world in
their channel's colour, so a lead can be matched to a curve.

The graph is otherwise **entirely client-side**. Node voltages are already synchronised to
tracking clients every tick — that is why the needle on the item model works — so a channel's
`measure()` returns a real value on the client and no new packet or menu was needed.

#### Two sample sources

With the graph **closed**, the client reads each channel once per client tick — **20 Hz**, the
rate at which the value reaches the client at all. For DC and for an alternator at the default
single pole pair (~4.5 Hz) that is comfortably above Nyquist. **Above about 10 Hz — roughly 3
pole pairs — that path aliases** and shows a believable waveform at the wrong frequency.

With the graph **open**, the server streams what the solver actually computed inside each tick.
`ProbeSampler` registers as a transient observer on whichever island each probe sits on, records
a value at every solver step, and `MultimeterSamplesS2CPacket` carries the arrays to the one
player watching. An island stepped 16× per tick therefore yields a 320 Hz trace. The stream is
gated on an open screen (`MultimeterWatchers`) because nothing else can display a waveform, so it
costs nothing whenever nobody is looking — which is almost always. `equipment.multimeterSubTickSamples`
caps it per channel per tick; `0` disables it and falls back to 20 Hz.

Observers are registered fresh **every world tick, before `prepare()`**, and cleared afterwards.
Islands merge and split whenever a player edits the grid, so an observer that had to be migrated
through all of those paths would be a standing source of stale references; a fresh lookup has
none of that surface.

#### Channel alignment, and why an empty channel is not free

Every channel in one packet is stretched onto the largest sample count in that packet, so one
horizontal position means one instant for all of them. Phase alignment between channels is the
whole reason to have more than one.

That makes a channel returning *no* samples a genuine failure rather than a loss of resolution:
there is nothing to stretch. Observer dispatch was originally gated on the same
`multiTicks > 1` condition as the per-component multi-tick hooks — correct for a component,
which only needs a per-micro-tick callback when there is more than one micro-tick, and wrong for
a probe, whose caller has already allocated it a slot in a packet. Probing a steady island and an
alternating one at the same time put an empty array beside a full one, and the client, having
stood the 20 Hz path down for *every* channel the moment *any* channel began streaming, had
nothing left to update the steady one with. It drew as a flat zero line for as long as the pair
was watched. Observers now dispatch on every island at every step, including sourceless ones,
where the honest sample is the zero that is genuinely there. `ProbeSamplerTest` covers this.

Where a probe genuinely cannot be resolved server-side for a tick, the client fills that channel
from its own once-per-tick reading rather than holding the previous value.

> **Current probes never resolved at all, and that is why they drew as staircases.** Server-side
> every wire entity's wire is a `TransmissionLinePart` — `WireEntity.makeWire` takes it from
> `GlobalElectricNetworks.makeConnection`. That class overrides `setNetwork` to throw, on the
> grounds that a part is never *directly* in a network, and `AbstractElectricWire.network` is
> written nowhere else, so `getNetwork()` on a part is permanently null. `attachSampler` asked the
> part for its network and therefore bailed for **every** current channel, in every configuration.
> The server sent an empty array, the client fell back to its own 20 Hz reading, and stretched onto
> a voltage channel sampled 128 times a tick that drew as one step per world tick. The line itself
> *is* a wire in the island (`TransmissionLine extends ElectricWire`, added via `addWire`), so the
> island is now resolved through `part.getLine()`.

#### Controls

| Control | Effect |
|---|---|
| **Timebase** | Selects how much time the plot spans, or `Auto`. Automatic fits eight cycles of the measured frequency, which holds about 38 pixels per cycle from 4.5 Hz to 72.5 Hz at every sub-tick rate. |
| **Space**, or the header control | Freezes both sample sources. A waveform scrolling past at 2560 Hz cannot be read, and freezing is what makes a transient examinable at all. Resuming drops the stale history rather than splicing it onto live samples with world time missing across the join. |
| **Stacked / Overlay** | One lane per channel, or all channels about a shared zero line. |
| **Shared scale / Own scale** | One vertical scale per *unit*, or per channel. |

#### The window is a duration, and it is selectable

A fixed two-second window is unreadable as soon as the signal is fast. At 2560 Hz it holds 4096
samples, so a 47 Hz waveform occupies about **four pixels per cycle across seventy-five cycles** —
which is not a trace but a moiré pattern against the pixel grid, because the information needed to
draw it is not present at that scale. Per-pixel min/max reduction draws the envelope correctly and
cannot help: each column spans a quarter of a cycle and the column heights beat against the grid.

Every oscilloscope has a timebase control for exactly this. Automatic aims at eight cycles of the
measured frequency; the fixed steps, 2 s down to 20 ms, are for signals the frequency estimator
cannot follow.

Two details that are not obvious. The automatic window is **floored at 32 samples**, because
shrinking only helps when there are samples to spare — on the 20 Hz fallback a 47 Hz signal is
aliased beyond recovery anyway, and eight of its apparent cycles is three samples across three
hundred pixels, worse than the window it replaced. And the **phasor maths keeps its own window**
rather than following the timebase: frequency and phase want as many cycles as possible while the
plot wants few enough to see, and tying both to one window meant shortening the timebase to read a
waveform also degraded the numbers printed under it.

#### The ring, and how the trace is drawn

The ring holds 4096 samples per channel. It used to hold 200, which at a solver rate of 2560 Hz is
78 ms — so a channel the server could sample only once per world tick had room for one or two
distinct values across the whole plot and drew as a single step, which reads as a broken probe
rather than a coarse one.

The window is a *duration* rather than a sample count for the same class of reason: a fixed sample
count silently rescales the time axis by two orders of magnitude the moment the solver begins
sub-stepping, while a fixed window keeps the horizontal axis meaning the same thing.

Drawing reduces the samples falling in each pixel column to their minimum and maximum and draws
that span. That is how scope software renders a waveform too fast to plot point by point — it
shows the envelope rather than an arbitrary one of the samples — and it keeps the cost
proportional to the plot rather than to the buffer. Statistics are taken over the visible window
too, so the numbers under the plot describe the picture above them, and a startup transient stops
dominating the scale once it has scrolled off.

Where a channel is sampled slower than the shared time axis, its own rate is printed on its row,
so a staircase identifies itself as a coarse probe.

#### One lane per channel

Per-channel scaling alone does not let you see several channels at once. Two probes on the same
alternating circuit produce the *same normalised shape*, so drawing them about a shared zero line
paints them on top of each other pixel for pixel — indistinguishable from a single channel. The
plot is therefore divided into one horizontal lane per channel, which is what the vertical
position control on a real scope is for. A header toggle switches to an overlaid view, which
remains the better one for comparing phase by eye.

#### Scaling, and why per-channel autoscaling is not the default

Normalising each channel to its own peak makes *every* trace fill its lane, so two voltages an
order of magnitude apart draw as the same height and the display actively misleads about
amplitude. Channels measuring the same quantity therefore share one scale by default, and
per-channel autoscaling is a toggle — it remains the only way to see a small signal beside a
large one, but it is a deliberate choice rather than the resting state. This is the same trap a
scope's fixed volts-per-division setting exists to avoid. Either way the **full-scale value is
printed on every row**, so the height of a trace is never the only evidence of its size.

Scales are shared per *unit*, not globally: volts and amps have no common axis, and one scale
across both flattens a 2 A trace onto the zero line beside a 200 V one.

The auto-scale is also floored by unit (0.05 V, 0.01 A). Pure auto-scaling normalises a channel
sitting at essentially zero — an open probe, a branch carrying no current — to its own solver
residual, filling the plot with a jagged mess that reads as a real signal. Below the floor the
trace collapses towards the zero line, which is the truth.

#### Text placement

Readout rows lay their columns out by measuring — the right group from the right edge inwards,
the left group from the left edge outwards, the left stopping where the right begins — and the
phasor summary is assembled from segments and truncated to the panel. Fixed pixel offsets were
what let a four-digit reading run into the label beside it, and a blindly concatenated summary
line was what let it draw across the row below.

#### Why the trace looked square

A tester sent a screenshot of a sine drawn as a staircase: 640 Hz (32 sub-ticks a tick, which is
`multimeterSubTickSamples`' default), a 50 ms window and 49.75 Hz, so 12.9 samples a cycle. The
cause is in the renderer, not in the data, and it has been there since the min/max drawing was
written (`435451aa`).

**The mechanism.** "The ring, and how the trace is drawn" above says a pixel column is drawn as the
minimum and maximum of the samples inside it. That is right when a column holds many samples. The
plot is 304 columns wide (the 320 px panel less two 8 px paddings), so a window of fewer than 304
samples gives a column *less than one sample*, its range of samples is empty, and the loop's
`if(to <= from) to = from + 1` made it take one sample anyway. Every column repeated the nearest
sample: a zero-order hold, a flat run then a vertical jump. 32 samples over 304 columns is 9.5
columns a sample, and a test pins that each sample came out 9 or 10 columns wide. The automatic
window is eight cycles, 8 x 12.86 = 103 samples at that frequency, about 3 columns a sample, so it
stair-stepped too, only more finely. A window reaches a sample a column only at 304 samples, which
at 640 Hz is eight cycles of anything below about 17 Hz, or a long manual timebase.

**How wrong it was.** Worst distance between what a column drew and the true sine anywhere inside
that column, as a percentage of the amplitude, for a clean sine over a 32-sample window. The
middle column credits the old drawing with a half-sample shift, which nothing on the plot could
reveal and which is the most flattering way to compare; the right-hand one takes each sample as
taken at the start of the cell it was held across. Worst of 15 phases of the sample grid against
the wave. The last column is the interior of the plot, the columns with three or more samples on
each side; the two ends are worse, and are measured after the table.

| samples a cycle | old, shift credited | old, not credited | now |
|---|---|---|---|
| 4 | 84.0 % | 146.6 % | 11.6 % |
| 8 | 43.0 % | 80.3 % | 1.2 % |
| **12.9** | **26.8 %** | **50.7 %** | **0.72 %** |
| 16 | 21.7 % | 41.0 % | 0.50 % |
| 32 | 10.8 % | 20.6 % | 0.13 % |
| 51 | 6.8 % | 13.0 % | 0.06 % |

`TraceReconstructionTest.theOldMappingWasFarFromASineAtEveryRateAMeterSees` pins the two old columns
as floors and `aSineIsReconstructedWithinTheMeasuredBound` pins the last as ceilings. In pixels
this is arithmetic from the layout constants, not something seen in game: a one-channel plot is 142
px tall, so full scale is 70 px and 26.8 % is about 19 px; four stacked channels get a lane 28 px
tall, 13 px to full scale, so about 3.5 px.

**The two ends of the plot.** The figures above leave out the columns near the ends of the window,
and the ends are where this drawing is weakest. Measured on the real class over 360 phases and
four windows (32, 103 and 256 samples, and 45 of 103), there are two zones:

- *Within three samples of an end,* the curve has neighbours on one side only and its end slope is
  the end chord, so a peak that falls across the last two samples is under-reached by
  1 - cos(pi / N) of the amplitude. Worst error: 29.3 % at 4 samples a cycle, 13.4 at 6, 7.55 at 8,
  2.95 at 12.9, 1.91 at 16, 0.48 at 32, 0.19 at 51.
- *Beyond the centre of the first and of the last sample* there is nothing to reconstruct from, so
  the half cell there **holds** that sample: the drawing this change removed, in a smaller place.
  Its worst error is 2 sin(pi / 2N) of the amplitude, and the measurement equals it: 24.3 % at 12.9
  samples a cycle (0.2429), 39.0 % at 8, 9.8 % at 32. It is half a cell wide at each end,
  0.5 x 304 / N columns: 4.75 columns at each end of a 32-sample window, 1.5 at 103, 0.6 at 256. In
  pixels that is about 17 px (24.3 % of 70) over 4.75 columns at the tester's settings, and about 3
  px in a 13 px lane. The right-hand stub is the live edge of the scope.

Extrapolating past the end centres would shrink the stub, and was tried as a mutation: it draws
ears on a square wave, 36 % of the amplitude past the plateau at 8 samples a cycle over 32 samples
(`aSquareWaveIsNeverDrawnPastItsPlateaus` fails on it), and the newest sample is the last thing
known about the signal, so the ends stay a hold. Ending the trace at the first and
last sample centres instead would leave it 4.75 columns short of the plot's edges at 32 samples,
which changes a layout the old drawing filled edge to edge; that was not done. The two zones are
pinned by `theCurveWithinThreeSamplesOfAnEndIsBoundedToo` and by
`theHalfCellBeyondTheOutermostSamplesIsAHoldOfKnownSize`, which also fails if the stub gets
*better* than a hold, so that improving it forces this section to be rewritten.

**Where the data path stands.** Two questions: does the client ever receive a held sample, and
which situations are the renderer's fault. Measured with a throwaway probe that built an AC island
at 49.75 Hz and ran it through `ProbeSampler.snapshot`, and pinned in part by
`theStreamNeverRepeatsASampleOfASine`:

- **Not data-caused: the stream at the tester's settings.** 20 world ticks at 32, 64 and 128
  sub-ticks against the default limit of 32 gave 640 samples each with no two neighbouring samples
  equal; 16 sub-ticks gave 320, a limit of 10 (which does not divide 32) gave 200, and an island
  stepped once a tick gave 20. Decimation picks samples and never repeats one. The packet writes the
  floats as they are (read, not run). So the tester's picture is the render regime alone: the numbers
  above reproduce it without any data fault. I have not seen the screenshot, so I cannot say which
  channel or probe it showed.
- **Not live: the starved channels.** `2d4239e2` (a voltage lead's island) and `40b5518e` (every
  current probe) are both in this history, and `attachSampler` now asks both islands and
  `residentNetwork()`. The wire's RMS smoothing filters only `lastRms`; the sampler reads
  `wire.current()` raw. Read from source; not tested in game.
- **Data-caused, left alone: a slow channel beside a fast one.** `acceptSubTickSamples` stretches
  every channel to the packet's largest count by repeating samples. Probed with two channels, 32
  samples and 1 sample a tick, over four ticks: the slow channel's ring had 124 equal neighbouring
  pairs out of 127 and a longest run of 32. That is a real staircase, and the row's own rate readout
  is what tells the player so.
- **Data-caused, left alone: a channel the server could not resolve.** The client's own reading is
  repeated to the common count: the same 124 of 127 and run of 32. Per `2d4239e2` the client's
  synced node voltages arrive less often than every tick, so the 20 Hz fallback is coarser still; I
  did not verify that.
- **Not a fault, but a ceiling: the config limit.** `multimeterSubTickSamples` caps a channel at 32
  samples a tick however finely the island steps, which is what makes 50 Hz 12.9 samples a cycle.
  Raising it buys resolution at a bandwidth cost the config comment puts at about 10 kB/s for 32 on
  four channels. An island stepped once a tick yields 20 samples a second, which cannot show
  anything above 10 Hz whatever is drawn.

The two data-caused holds are not fixed here. The ring feeds the phasor code, so filling it
differently would change what frequency, phase and impedance read for the slow channel, and the
plot alone was the point of this change. They are left for a follow-up.

**The fix.** `TraceReconstruction`, a pure class, decides what each column shows and the screen
turns that into rectangles. Where a column holds less than a sample it draws the part of a cubic
curve through the samples that falls inside it. Where a column holds more it draws the same
envelope as before, plus the curve's value at each of its edges. Each column includes the value at
both of its edges and a shared edge is one number, so neighbouring columns always touch and a steep
edge is a continuous run. The exception is the two ends of the plot, which are worse (above).

The curve was chosen by measurement. Candidates were compared on a sine (worst error as a
percentage of amplitude), on a square wave with an ideal edge, a step and a rectified sine, where
an interpolator must not draw a level the signal never reached. The table below was measured again
for the review of this change, with a second and independent program (Python and numpy; not kept):
64 samples, the curve evaluated every 1/16 of a sample over the interior (samples 4 to 59), worst
of 720 phases of the sample grid against the wave, error as a percentage of the amplitude. The
first throwaway agreed with it on linear, Catmull-Rom and the chosen curve, and differed in places
on classic Akima, Lanczos-3 and the spline. It printed PCHIP and Steffen as 2.75 % at 12.9 samples
a cycle. This program does not reproduce that (2.94 % on a 90-phase grid, 2.95 % on 720), the
bullets below show it cannot be right, and why the first program got 2.75 is not known.
The kept tests pin ceilings a little above the chosen curve's figures, not the printed values, and
pin the comparisons that decided it: at least three times better than linear on a sine, and within
1e-4 of the plateau on a square wave where Catmull-Rom is over 10 % past it. Table 1 above is a
different measurement, over the columns the screen draws (a 32-sample window, worst of 15 phases),
so its 0.13 % at 32 samples a cycle and this table's 0.14 % are one curve measured two ways.

| curve | 4 | 8 | 12.9 | 16 | 32 samples a cycle | square wave, plateau of 3+ | plateau of 2 | rectified sine below 0 |
|---|---|---|---|---|---|---|---|---|
| zero-order hold (best alignment) | 76.5 | 39.0 | 24.3 | 19.6 | 9.8 | 0 | 0 | 0 |
| linear | 29.3 | 7.6 | 2.95 | 1.92 | 0.48 | 0 | 0 | 0 |
| PCHIP, Steffen | 29.3 | 7.6 | 2.95 | 1.88 | 0.47 | 0 | 0 | 0 |
| Catmull-Rom | 11.6 | 0.92 | 0.20 | 0.10 | 0.01 | **14.8** | **25.0** | 0 |
| Akima | 21.1 | 2.98 | 0.73 | 0.38 | 0.05 | 0 | **25.0** | **0.75** |
| **modified Akima (chosen)** | 11.6 | 1.17 | 0.72 | 0.50 | 0.14 | 0 | **25.0** | 0 |
| Lanczos-3 | 1.6 | 0.29 | 0.66 | 0.65 | 0.57 | **22.9** | **43.7** | 0 |
| natural cubic spline | 2.8 | 0.12 | 0.02 | 0.01 | 0.00 | **21.6** | **37.5** | 0 |

The last three columns are how far a curve strays past the level the signal really has, as a
percentage of the amplitude: a square wave at 12.9 samples a cycle, a plateau of exactly two
samples (a square wave at 4), and a rectified sine at 12.9 dipping below zero. The hold row is
analytic, 2 sin(pi / 2N), the ideal hold sampled at points; the old code's figures above are
larger because a column straddling two samples was drawn as the earlier one.

- **Linear and the monotone cubics** (PCHIP, Steffen) never overshoot but flatten every peak, and
  are no better than linear at 12.9 samples a cycle: 2.95 % for all three, about 2 px of a 70 px
  lane. A peak that falls between two equal samples gives a monotone cubic a zero slope at both, so
  it is flat there exactly as linear is, and 1 - cos(pi / N) is a floor for all of them.
- **Catmull-Rom** is the most accurate of the local curves and rings 14.8 % of the amplitude past
  every square wave, and 7.4 % of the height of a step: a switch closing would draw with an
  overshoot the circuit does not have.
- **Lanczos-3 and a natural spline** are wide or global (the spline solves a system over the whole
  window) and ring 22 % past a square wave. The spline is the most accurate of all on a sine, 0.02 %
  at 12.9. Lanczos is slightly better than the chosen curve up to 12.9 samples a cycle and worse from
  16 up: 0.65 % against 0.50 at 16, and 0.57 against 0.14 at 32.
- **Akima** dips 0.75 % below zero on a rectified sine. **Modified Akima** takes the slope at a sample
  as a weighted mean of the two chords beside it, each weighted by how much the chords beyond it
  disagree plus half the magnitude of their sum, so the weights vanish only where every chord is
  flat, and is the trade taken: 0.72 % at 12.9 samples a cycle, four times better than linear,
  and no overshoot at all on a plateau of three or more samples, a step or a rectified sine.

Its known failure is a plateau of exactly two samples, drawn 25 % too tall in the interior and
27.6 % against the ends of the window, where the end chord is repeated (the real class over 103
samples at 4 and 5 samples a cycle: 0.2500 in the interior, 0.2756 over the whole window; at 6 and
above, 0). To any local rule that
is indistinguishable from a sine peak that fell between two samples (a square wave at 4 samples a
cycle and a sine at 4 samples a cycle sampled at 45 degrees are the same four numbers), so it is a
limit of the information rather than of the curve. A genuine edge sampled sparsely is drawn as a
ramp one sample wide, because that is all the samples say about where between them it fell.

**The seam between the two regimes.** No gap and no cliff: on 256 samples at 12.9 samples a cycle,
with the plot width swept so that a column holds 0.5 to 2 samples, every column touches its
neighbours and the tallest column is 0.96 to 1.01 times the steepest the wave gets across one
column (the old code was 1.98 times at 0.5 samples a column). There is a small step in *peak
height*. A column that wholly contains a segment does not
search inside it, because that would cost a slope and a root per sample on a ring of 4096, so a
peak that fell between two samples is under-reached by up to 1 - cos(pi / N) of the amplitude
(2.95 % at 12.9 samples a cycle, 0.19 % at 51). Measured across the seam: 0.72 % just on the sparse
side, 2.78 % just on the dense side at 12.9; 0.13 % and 0.22 % at 32; 0.055 % and 0.17 % at 51.
The old code drew the same sample envelope on the dense side, with the same under-reach; the step
is only visible now because the sparse side got better.

**What this cost.** Timed headlessly with array-backed samples and a warm JIT, per channel per
frame: 5.0 microseconds for 32 samples, 9.2 for 103 and 28.3 for 4096, against 1.0, 0.65 and 3.3
for the old loop. Four channels on a full ring is about 0.11 ms a frame. That is not a
measurement of the client, whose reads go through `MultimeterTrace.visible` and which I have not
run.

**What is not verified in game.** `MultimeterScreen` needs Minecraft and cannot be run by the test
suite, so everything after the numbers `TraceReconstruction.columns` returns is unverified: that the
spans are filled where the numbers say, and how the result looks at the real GUI scale and at a
fractional one. The rounding to whole pixel rows is `TraceReconstruction.row`, which is tested (its
values, its monotonicity, and that columns touching in value share a row, for three ranges, two of
which clip the wave, and three lane heights, one of them odd), but that the screen hands it the
right column and fills between the rows is not: a wrong column index, the two edges swapped or a
loop one column short all compile and no test can see them. The arithmetic is covered, by 38 tests
in `TraceReconstructionTest`, each seen failing against a deliberate break; the commit messages say
which break failed which. The block entity,
the sampler's attachment to an island, the packet and the item are unchanged and equally out of
the suite's reach. RMS, phasors, frequency and the protocol were not touched.

**Text elsewhere in this file that this supersedes.** Only this subsection was edited, so these were
left as they were written and describe the multimeter as it was before the change: section 3.16
("Nine samples a cycle drawn as a trace is a staircase", "Mains frequency still wants 128 for a
smooth trace"); the paragraph "The ring, and how the trace is drawn" above, which says a column is
always the minimum and maximum of its samples; the row for this feature in the table in section 1
("five defects since fixed", which does not count this one; since reworded); the file list in section 6, which
does not name `TraceReconstruction` or its test; and the "78 new tests" of section 7. The
multimeter's own cap on samples is `multimeterSubTickSamples`, not `acMaxSubTicks`, so raising the
latter alone never changed what the multimeter drew. Two code comments that said the same as 3.16
(`MIN_PLOT_SAMPLES` and the `acMaxSubTicks` config text) are corrected.

### 5.3 Phasors, impedance and Smith-chart data

Because the meter now captures the waveform, a single-bin transform over it yields phase and
complex impedance for a handful of multiply-accumulates. The screen shows per-channel phase
relative to the strongest channel, and where a voltage and a current channel are both present,
`Z = R + jX` with the reflection coefficient and SWR beside it.

**This is measurement, not a second solver, and the distinction is the design.** Phasor and
Laplace methods describe a *linear, time-invariant, single-frequency steady state*. This
simulator guarantees none of those: diodes, transistors and tubes are nonlinear; switches, relays
and a player flipping a lever are transients; two alternators may run at genuinely different
speeds; and DC and AC share one grid. Solving in the frequency domain would mean a second solver
valid only on the least interesting subset of circuits, plus the logic to detect when it applies,
plus the time-domain solver kept for everything else. Extracting phasors from the waveform the
solver already produced assumes nothing about the circuit — if the signal is not sinusoidal the
fundamental is simply one component of it.

Goertzel rather than an FFT: only one bin is wanted, it is O(N) in two state variables, and the
bin need not fall on a harmonic of the window length — which matters, because the grid frequency
is whatever the machinery happens to be turning at. Frequency is estimated from zero crossings of
the strongest channel and reused for every channel, so relative phase shares one reference.

The sign of the reactance is the payoff: it distinguishes an inductive load from a capacitive one,
which two RMS magnitudes never can. `(Z - Z0)/(Z + Z0)` **is** the Smith chart coordinate, so a
graphical chart is now only a rendering job on top of numbers that already exist.

### 5.4 Winding-angle slider on the alternator

Where round the stator this block's winding sits, in electrical degrees, 0 to 345 in 15° steps.
Physics in §3.15. Fifteen degrees lands on every spacing a real machine uses -- 180, 120, 90 and 60
-- and the notches every 60° make the three-phase positions two notches apart. It is on the flat
side counter-clockwise of the block's facing, opposite the pole pairs.

The two sliders are on opposite faces rather than side by side because they would not fit on one.
A side face is ten pixels wide and twelve tall, and Create hit-tests a value box as a sphere of
four pixels radius (`ValueBoxTransform.testHit`, `scale / 2` at the default scale of 0.5), so two
boxes on one face would overlap and a click in the overlap would go to whichever behaviour was
registered first. Both use `CenteredSideValueBoxTransform` at its default position, as the pole-pair
slider always did; whether that sits well on the model has not been seen.

`AlternatorWindingAngleBehaviour` has its own `BehaviourType`, is registered only on an
`AlternatorBlock`, before `ElectricBehaviour`, and is pushed into the coupling by hand in `read` --
all for the reasons given for the pole pairs above. `getDegrees()` folds whatever integer a save
holds into range, because `ScrollValueBehaviour.read` does not clamp.

#### Two sliders on one block share three things, and all three had to be separated

This is the alternator's alone: no other block entity in the mod carries two value behaviours, and
no Create block entity does either, so nothing guards the defaults. Reported from in game as "the
sliders do not work", and it was three defaults at once:

| What | Default | What it did |
|---|---|---|
| `ScrollValueBehaviour.write` | `nbt.putInt("ScrollValue", …)` | Both wrote one key in the block's single compound and both read the survivor back -- live, since that compound is also what `sendData` syncs |
| `ValueSettingsBehaviour.netId()` | `0` | `ValueSettingsPacket.applySettings` routes a setting to the FIRST behaviour whose id matches, so every adjustment of either slider landed on the pole pairs |
| `getClipboardKey()` | `"Settings"` | Create's clipboard would copy one and paste it into the other |

Each behaviour now writes and reads its own NBT key, returns its own `netId` (0 and 1, which only
have to be distinct within the block entity), and names its own clipboard key. None of it can be
covered by a test -- a behaviour needs a `SmartBlockEntity`, which needs Minecraft -- so it was
found by reading Create's source against a screenshot of the board setting 150 degrees while the
block still read 0.

---

## 6. Files changed

### Modified

| File | Change |
|---|---|
| `sim/solver/JavaMNA.java` | Added `singleTickLinear()`; `singleTick()` dispatches to it when `innerHooks` is empty. |
| `sim/ElectricalNetwork.java` | Added `subTickRates` set (populated/removed alongside the existing hook sets), `computeSubTicks(int)`, `requiresLockstep()`, `getSubTicks()/setSubTicks()`. |
| `electricity/WorldNetworks.java` | `preTick()` now computes a per-island rate, applies the lockstep rule, and uses the fractional stepping schedule. |
| `sim/AbstractElectricWire.java` | Two new accumulators; `rmsVoltage()`, `rmsCurrent()`, `apparentPower()`, `powerFactor()`. `postMicroTick()` now samples via `current()`. |
| `sim/special/TransmissionLinePort.java` | Implements `ISubTickRate`, returns `requiresLockstep() == true`. |
| `sim/node/ITimeAwareWire.java` | Rate-independent `leakageFactor()`; `getTheta()`/`thetaRatio()` replace `TRAPEZOID_APPROX`, §3.14. |
| `sim/special/{Capacitor,Inductor,CRSeries,LRSeries}Wire.java` | Corrected trapezoidal expressions; rate-independent leakage, §3.9. |
| `electricity/creative/CreativeSourceBlockEntity.java` | Both creative sources are now real alternating components; AC works on the current source too, §3.8. |
| `config/CSolver.java` | `acSamplesPerCycle` (32), `acMaxSubTicks` (64; was 16, then 32 in `f85989b8`, 64 in `4481093b`), `acArmatureInductance` (0.02 H); scheduler, governor and threading knobs (`acFineRates`, `solveBudgetGovernor`, `solveBudgetMs`, `parallelIslands*`). |
| `inductionrotor/CommutatorBlockEntity.java` | Picks the coupling class by block; pushes the sampling policy; does not flip terminal polarity for an alternator. Alternators are never proxies of another commutator, and carry a winding-angle slider; the shaft angle moved to the rotor, §3.15. |
| `rotor/RotorBehaviour.java` | Keeps and saves the shaft angle every winding reads, §3.15. |
| `sim/special/IRotor.java` | `getShaftAngle()`/`getShaftTick()`, defaulting to "no angle". |
| `transformer/TransformerBlockEntity.java`, `variac/VariacBlockEntity.java` | Heating and hum from RMS current, §3.15. |
| `commands/SourceCommand.java` | Optional `phase` argument, §3.15. |
| `collections/ModdedBlocks.java`, `ModdedBlockEntities.java` | Registers the alternator, reusing the commutator's models and block-entity type. |
| `electricity/WorldNetworks.java` (later) | `preTick()` hands rate choice and stepping to `SubTickScheduler`, and reads the `parallelIslands*` knobs per tick. |
| `sim/solver/JavaMNA.java`, `DynamicallyTypedMatrix.java` (later) | Newton via `LowRankUpdate`; sparse LU via `OrderedSparseLu` — §4. |
| `electricity/{sparkgap/SparkGapBlockEntity,electricswitch/HvSwitchBlockEntity,wire/BaseWireEntity,wire/powercord/CordEntity}.java` | Arcs, §3.18. |
| 13 coil-carrying block entities and circuit components | Save and restore coil current (`e8f5e0a5`). |
| `network/packets/MultimeterSamplesS2CPacket.java` | Reads the client level through `ClientSideAccess`, so a dedicated server can link it (`3a79e3dd`). |

### Added

| File | Purpose |
|---|---|
| `sim/solver/ISubTickRate.java` | Lets an element declare its sub-tick needs and its lockstep requirement. |
| `sim/special/AlternatorCoupling.java` | The machine model. |
| `sim/special/AcSampling.java` | Shared angle wrapping and sub-tick rate rule, §3.8. |
| `sim/special/ACVoltageSourceCoupling.java` | Bench alternating voltage source. |
| `sim/special/ACCurrentSourceNode.java` | Bench alternating current source. |
| `inductionrotor/AlternatorBlock.java` | Empty subclass of `CommutatorBlock`; exists so the block entity can tell the two apart. |
| `inductionrotor/AlternatorPolePairsBehaviour.java` | Click-and-hold slider for pole pairs, §5.1. |
| `inductionrotor/AlternatorWindingAngleBehaviour.java` | Click-and-hold slider for the winding angle, §5.4. |
| `test/.../ThreePhaseAlternatorTest.java`, `ThreePhaseTransmissionTest.java`, `PhasorFit.java` | 13 tests and an independent phasor fit, §7. |
| `equipment/multimeter/TraceReconstruction.java`, `test/.../TraceReconstructionTest.java` | Draws a curve through the trace's samples instead of holding them; 38 tests, §5.2. |
| `test/.../WyeDeltaSystemTest.java` | Wye and delta on a G_MIN network with nothing grounded; 24 tests, §3.15. |
| `equipment/multimeter/MultimeterTrace.java` | Client-side ring buffer of readings, §5.2. |
| `equipment/multimeter/MultimeterScreen.java` | The plot itself; plain `Screen`, no menu. |
| `sim/schedule/{SubTickScheduler,RateLadder,SolveGovernor}.java` | Scheduler, rate ladder and tick-budget governor; [perf/scheduling.md](perf/scheduling.md). |
| `sim/ParallelIslandStepping.java` | Opt-in thread-pool stepping; [perf/threading.md](perf/threading.md). |
| `sim/solver/OrderedSparseLu.java`, `sim/solver/LowRankUpdate.java` | [perf/kernel.md](perf/kernel.md), [perf/newton.md](perf/newton.md). |
| `sim/special/ArcWire.java`, `electricity/arc/ArcFlash.java`, `test/.../ArcWireTest.java` | Arcs, §3.18. |
| `test/.../PacketsStayServerSafeTest.java` | Fails on any client-typed member reference in a packet class. |
| `test/.../AlternatorTest.java`, `LinearFastPathTest.java`, `ReactiveAcTest.java`, `AcSourceTest.java`, `PhasorTest.java`, `ProbeSamplerTest.java`, `MotorReactanceTest.java`, `ReactivePhaseTest.java` | 54 tests, §7. |

### Why `AlternatorCoupling extends GeneratorCoupling`

To reuse the excitation plumbing `CommutatorBlockEntity` already drives
(`setFieldStrengthProvider`, `setEmfValue`) without changing that class's field types. Every
method carrying DC behaviour is overridden — `setField`, `setResistance`, `addStaticResidual`,
`preSolve`, `postUpperSolve` — and `addStaticResidual` deliberately does **not** call the parent's,
so the DC back-EMF correction never stamps.

If you would rather the two machines not be related by inheritance, the alternative is a shared
abstract base extracted from `GeneratorCoupling`. That is a larger diff touching working DC code,
which is why it was not taken here.

---

## 7. Verification

Tests run against the real solver with no Minecraft present, using the existing `TestHelper`
harness. **78 new tests, all passing** when this section was written; the table below is that
first set. Counts elsewhere in this file (141 later in §7, 466 in §3.17) are as of the commit that wrote them.

**Current: 494 tests after the 0.6.2 merge (ac.17), 0 failures, 1 skipped
(`SolverGoldenTest.regenerate`), run 2026-12-20.** The merge brought 13 upstream tube tests
(`PentodeTest`, `ThyratronTest`); the fixes on top added `ThyratronAcTest` (6),
`IncompleteCircuitLegacyIdTest` (3) and `FloatPropertyTextTest` (5).

| Test | Asserts |
|---|---|
| `producesSineWave` | Peak `= lambda*omega`, symmetric, mean zero over a full cycle |
| `phaseAdvancesAtTheCorrectRate` | After 0.25 s at 1 Hz, `theta == pi/2` |
| `polePairsMultiplyElectricalFrequency` | `p=4` gives 8 zero crossings per mechanical revolution |
| `rmsOfSineIsPeakOverRootTwo` | `V_rms == peak/sqrt(2)`; resistive `PF == 1` |
| `resistiveLoadPowerMatchesRmsProduct` | `S == P` for a resistive load |
| `phaseKeepsAdvancingWhileNotConverged` | **Phase advances during warm-up** — the blocker |
| `subTickRateTracksSpeedAndIsBounded` | Stopped asks 1; 272 rpm asks 8; ceiling honoured |
| `networkTakesTheMaximumRequestedSubTicks` | Config acts as a floor, not a cap |
| `torqueOpposesRotationUnderLoad` | A loaded alternator loads its shaft |
| `resistorDividerIsExactWithoutHooks` | Fast path exact to 1e-9 |
| `resultIsStableAcrossRepeatedSolves` | No drift across 50 solves |
| `reactiveNetworkStaysLinearAndStillIntegrates` | RC charges to 1-1/e in one time constant on the fast path |
| `nonlinearNetworkIsExcludedFromTheFastPath` | A PN junction still registers a hook |
| `inductorPresentsOmegaL` / `capacitorPresentsOneOverOmegaC` | Reactance matches theory |
| `inductiveReactanceScalesWithFrequency` / `capacitiveReactanceFalls...` | ∝f and ∝1/f |
| `reactiveComponentsCarryNoRealPower` | Voltage and current a quarter cycle apart |
| `resistorIsInPhaseAndCarriesRealPower` | Control case: PF 1, P = Vrms²/R |
| `seriesLcResonatesWhereTheoryPredicts` | Resonance at 1/(2π√(LC)) |
| `leakageDoesNotDependOnSubTickRate` | Charge retention equal at 1, 8 and 16 sub-ticks |
| `currentSourceDrivesItsSetCurrentThroughAnyLoad` | Current fixed, voltage scales with load |
| `phaseOffsetsMakeABalancedThreePhaseSet` | Three sources 120° apart sum to zero |
| `offsetShiftsTheWaveformWithoutChangingItsSwing` | DC offset arithmetic |
| `retuningFrequencyDoesNotStepTheWaveform` | Integrated phase stays continuous |
| `sourcesOnTheWorldClockKeepTheirOffsetsWhateverTheBuildOrder` | Sources built 777 ticks apart, in islands at different rates, differ by exactly their offsets |
| `theWorldClockIsContinuousAcrossTicksAtAnyGameTime` | No step at a tick boundary at a billion ticks of game time |
| `windingsAt0And120And240AreABalancedThreePhaseSet` | L2 lags L1 by 120°, full EMF on each, instantaneous sum zero |
| `reversingTheShaftReversesThePhaseSequence` | Turned backwards, L2 leads |
| `windingsInIslandsSteppedAtDifferentRatesStayInStep` | Same angle after 100,000 ticks at 32 and 4 sub-ticks — **fails with private integrators** |
| `aWindingAddedToARunningMachineStartsInStep` | A late winding joins at the running angle — **fails with private integrators** |
| `aBalancedThreePhaseLoadPutsASteadyTorqueOnTheShaft` | One winding's torque ripple > 1.9× mean; three windings' < 10⁻⁴, at 3× the torque |
| `aDeltaWiredCorrectlyCirculatesNothing` / `aDeltaWithOneWindingReversedShortCircuitsTheMachine` | Zero, and 2E/3Z within 2 % |
| `deltaStarStepsThePhaseVoltageUpByRootThree…` / `starDeltaMovesTheLineVoltageThirtyDegreesBack` / `starStarAndDeltaDeltaShiftNothing` | Ratios within 1 %, shifts within 0.05° |
| `theTurnsRatioScalesTheWholeBank` | 10:40 and 40:10 delta-star, including `buildCircuit`'s coil swap |
| `anUnbalancedLoadOnAConnectedNeutralKeepsItsVoltages` / `…WithoutItsNeutralFloatsTheStarPoint` | Within 1 % with a neutral; Millman's 0.25 E and 1.52 E within 3 % without |
| `PhasorTest` (9 tests) | Amplitude recovery, DC rejection, the 90° convention, resistive and reactive impedance signs, frequency estimation, SWR, non-integer cycle counts |
| `motorCoilPresentsInductiveReactance` | Motor coil is sqrt(R² + X²), not R |
| `motorPowerFactorLagsUnderAc` | cos(phi) = R/\|Z\|; not purely resistive |
| `reactanceRisesWithFrequency` | Doubling f doubles X |
| `steadyDirectCurrentIsUnchanged` | DC still V/R to within the 2 ppm leakage floor |
| `zeroTimeConstantIsExactlyTheOldResistor` | The config escape hatch is an exact restoration |
| `capacitorStraightAcrossTheSourceIsInPhaseAndShouldBe` | The reading reported as a bug, and why it is not one |
| `rcDividerLagsBy45Degrees` / `rlDividerLeadsBy45Degrees` | Textbook ±45° where the shift can actually appear |
| `dividerMidpointSitsAtOneOverRootTwo` | Reactive divider gives 1/√2, not 1/2 |
| `singleSteppedIslandStillYieldsOneSamplePerTick` | **A probe on a 1×-stepped island still reports** — the multi-channel blocker |
| `sourcelessIslandStillAdvancesItsProbes` | A dead island reports its genuine zero rather than a gap |
| `subSteppedIslandYieldsOneSamplePerStep` | 8 solver steps give 8 samples |
| `currentProbeKeepsTheSignOfBothHalfCycles` | Sub-tick current samples are signed, not rectified |
| `decimationSpansTheWholeTickForAnyLimit` | A limit that does not divide the count still reaches the tick's end |
| `snapshotNeverExceedsItsLimit` | Cap, no padding, and `0` disables the stream |

`singleSteppedIslandStillYieldsOneSamplePerTick` and `sourcelessIslandStillAdvancesItsProbes`
fail against the pre-change dispatch, and `decimationSpansTheWholeTickForAnyLimit` fails against
the pre-change `snapshot()` — verified by reconstructing each old form and re-running, not by
inspection. That is what makes them regression tests rather than descriptions.

> The decimation cases originally drove a **DC** divider, so every sample in the tick was the
> same number and any choice of indices passed. They proved nothing about the change they were
> named for until they were rebuilt on a supply that moves within the tick.

**Regression check.** The suite has **15 pre-existing failures on upstream `4acf0805`**. This was
confirmed by running the same suite in a clean worktree at that commit: the failing test names
*and their assertion messages* are byte-identical before and after these changes. Totals go from
63 tests / 48 passing to **141 / 141** (at the time) — the suite is green for the first time. Fourteen failures had been carried since before this branch: five were one bug in `updateConductance` skipping every grounded wire, five were one unguarded `ModdedConfigs.server()` dereference, and four were assertions that could not pass. None was caused by the AC work, verified by running the suite at the branch base and diffing outcomes test by test. **Zero new failures**, and one pre-existing failure fixed:
guarding a null field provider in `GeneratorCoupling.preSolve` makes upstream
`SolverTests.testGenerator` pass, taking the pre-existing count from 15 to 14.

That the existing DC tests did not move is itself the check on the leakage change: `Math.pow`
with an exponent of exactly 1.0 returns its base, so at one sub-tick the arithmetic is unchanged.

That matters for the fast path specifically: most of the passing tests are linear networks that
now take it, and their numbers did not move.

### What was NOT verified

- **The author never ran a game client.** As first written, nothing had been observed in world.
  Since then testers have used the alternator, its sliders and the multimeter screen, and their
  reports and screenshots drove the fixes in §3.16, §3.17, §5.2 and §5.4. None of those fixes has
  been re-checked in a live client. The dev dedicated server has placed every block and reloaded
  the world cleanly (`3a79e3dd`), with no client attached.
- **The UIs are known only from tester reports.** The value-box placement on the commutator
  model in particular is a guess at voxel coordinates and wants checking in game.
- **Nothing was profiled.** Every performance claim is an operation count.
- **The native backend was not built or run.** See §8.
- **Two alternators have never been paralleled.** Phase-locking is the design's most interesting
  claim and it is the least tested; the tests cover a single machine.
- **Save/load of the shaft angle was not exercised**, only implemented.
- **No three-phase machine or bank has been built in game.** The windings, the shared shaft angle and
  the transformer banks are tested against the solver; the sliders, the proxy change on a real
  assembly, and whether star and delta are pleasant to wire by hand are not.

---

## 8. The native backend

`CSolver.solverBackend` defaults to `NATIVE`, and the native path was **not** modified, built, or
run. It could not be: the `native/OpenBLAS` and `native/superlu` submodules are not checked out,
and building requires CMake plus a GCC/MinGW toolchain (`-mavx2`, `-static-libgcc`).

What this means:

- **The AC feature works on both backends.** The alternator, per-network sub-stepping and RMS
  metering are all above the `IMNA` boundary and use only the existing stamping API.
- **The linear fast path is Java-only.** `NativeMNA` keeps running its full Newton loop. That is
  a performance difference, not a correctness one — both backends solve the same system to the
  same tolerance.
- Porting it means adding the same early-exit to `solver_single_tick` in `native/src/.../solver.c`,
  guarded on the hook count. `sparsematrix_solve()` already skips factorisation when
  `SPARSE_MATRIX_REFACTORIZE` is clear, so the reuse half is already there.

---

## 9. Deliberate omissions

**Magnetic T-model transformer.** The assessment proposes a new transformer with winding
resistance, leakage inductance and a magnetising branch, built from `InductorWire` plus mutual
inductance through `CouplingNode`. It is not here: it needs its own block, so it is an enhancement
rather than a prerequisite. The existing transformer's `G_MIN/2` stabilising shunts and its
zero-resistance warning are unchanged.

This section used to add that "the existing ideal `TransformerCoupling` already passes AC
unchanged", which is true and reads as reassurance when it is in fact the defect. It passes AC
unchanged **because it passes everything unchanged.** `TransformerBlockEntity.buildCircuit`
computes `primaryInductance = turns² * coreAl` and the mutual and stray inductances from it, all in
henries, and then hands them to `CircuitBuilder.connect(float resistance, …)` and
`couple(ratio, float resistance, …)` — so every one of them is stamped as an ohm. The transformer
therefore has **no frequency dependence at all.** Measured on the small core, 4:8 turns into a
100 Ω load at the shipped config:

| | DC | 4.533 Hz | 72.533 Hz | true magnetising X |
|---|---:|---:|---:|---:|
| secondary / primary | 1.999596 | 1.999596 | 1.999596 | — |
| phase | 0.00° | −0.00° | 0.00° | — |
| primary current | 10.5976 A | 10.5976 A | 10.5976 A | — |
| no-load input Z | — | 239.98 Ω ∠180° | 239.98 Ω ∠180° | 6.8 kΩ … 109 kΩ |

Identical to six significant figures from DC to the top of the alternator's range, and the no-load
magnetising branch is a **resistor burning 120 W continuously** where a real magnetising reactance
consumes no real power. A battery on the primary appears on the secondary at full turns ratio.

This is not an oversight to be quietly corrected: `electricity.transformerMutualInductanceMultiplier`
is documented as "Multiplies the mutual inductance of transformers **to get a resistance**", so the
ohm reading is deliberate, and it is what the whole block is balanced around. Converting the
T-network to real inductances would change magnetising current, regulation under load, DC blocking
and heat, and is a balance decision rather than a bug fix. It is recorded here with numbers so that
decision can be taken on evidence.

**Transmission lines shift the phase of a purely resistive circuit.** `TransmissionLinePort` splits
one circuit across two islands and exchanges voltage and current in `postUpperSolve`, so each end
sees the other's node voltage from the **previous sub-tick**. That delay is one sub-tick — 40.8° of
phase at 72.5 Hz and 32 sub-ticks — partly masked by the fixed `Ieq = 0.5*Ieq + 0.5*I` relaxation
in `startIteration`, which carries its own state across sub-ticks and has no `dt` in it.

Measured against the identical circuit solved as a single island, which is what the line *is* when
both endpoints land in the same island. Source 240 V peak, 1 Ω source, 5 Ω line, 50 Ω load — no
reactance anywhere, so every row should read 0.000°:

| f | sub-ticks | \|G\| direct | \|G\| split | magnitude error | phase error |
|---:|---:|---:|---:|---:|---:|
| 4.533 Hz | 8 | 0.017857 | 0.018049 | +1.07% | −5.87° |
| 36.267 Hz | 32 | 0.017857 | 0.018636 | +4.36% | −12.00° |
| 72.533 Hz | 32 | 0.017857 | 0.021156 | **+18.47%** | **−26.25°** |

This happens only when `solver.splittingTransmissionLines` is on, and it is **off by default**
(`CSolver.java:30`). When it is on it applies to any line above `solver.transmissionLineThreshold` =
0.2 Ω. The config comment describes "propagation delay of roughly 1 tick", which was written for the
direct-current era; it is now one *sub-tick*, a shorter time but a far larger fraction of an electrical
cycle. The port also implements `ISolverHook`, so it forces the full Newton loop — about 20 iterations
per sub-tick were observed — on an island that would otherwise take the linear fast path. On three
phases the same split shifts a current the other way (a lead, not a lag) and by more; see §3.15, *If
line splitting is on*.

The delay is inherent to splitting the solve and cannot be removed while the split exists, so the
options are a trade rather than a fix: raise the threshold so AC grids split less, predict the far
end forward by one sub-tick, or accept it and document the limit. Not decided here.

**Three-phase motor.** Three-phase generation and transmission are in, §3.15; a motor that runs on
a rotating field is not, and until one exists no load draws three-phase differently from three
single-phase loads.

**Rectifier block.** None added — `PNJunctionWire` already exists and a bridge can be built from
it. Note that any network containing one is nonlinear, so it keeps the full Newton path at every
sub-tick; a rectifier on an AC island at up to `acMaxSubTicks` sub-ticks (64 by default) is the
real performance cost of this feature and should be placed deliberately. The Newton path has since
been made cheaper, measured in [perf/newton.md](perf/newton.md).

---

## 10. Corrections to the feasibility assessment

Three claims in the assessment this work was based on did not survive contact with the source.

**1. "Warm-up stalls for five ticks."** It stalls for one.
`ElectricalNetwork.warmUp()` clamps every positive argument to 1 before it reaches the MNA:

```java
public void warmUp(int ticks) {
    if(mna != null)
        mna.warmUp(ticks > 0 ? 1 : ticks);
}
```

so the graded call sites — `warmUp(5)` in `addNode`, `warmUp(3)` in `removeNode`, `warmUp(1)` in
`addWire` — all collapse to a single frozen solve. The `-1` sentinel is preserved, so the clamp
may be deliberate, but the three distinct values only make sense if graded warm-up was intended.
**This looks like a bug and is worth a maintainer's eye** — it is unrelated to AC.

**2. "There is no theta, anywhere."** `RotorBehaviour` has an `angle` field. The assessment's
conclusion still holds, but the reasoning needs restating: `angle` is unusable as an electrical
phase because it is explicitly render-only (`// Angle is only for rendering and doesn't have to
be saved.`), a `float` in degrees, advanced once per world tick *after* the electrical solve, never
synced (only angular velocity crosses the wire), and never persisted. A separate double-precision
radian accumulator is genuinely required — which is what `AlternatorCoupling.phase` is.

**3. "The swing equation emerges rather than being implemented."** Only partly.
`applyTickForce()` accumulates into the rotor's force sum, which is consumed in the block-entity
tick — and that runs *after* `WorldNetworks.preTick()` has finished every sub-tick of the solve.
Angular velocity is therefore **constant across all sub-ticks**, and the speed→phase→torque loop
closes once per world tick, one tick late.

This is acceptable: mechanical swing of a synchronous machine is a sub-hertz phenomenon while the
electrical waveform is a few hertz, so the two want very different resolutions and 20 Hz is ample
for the mechanical loop. But it is a real limitation, it means the swing dynamics are *not*
resolved at the sub-tick rate, and light rotors may hunt rather than settle. Anyone expecting
sub-tick electromechanical transients should know this before relying on them.

---

## 11. Open questions for the maintainer

1. **Is the `warmUp` clamp intentional?** §10.1.
2. **Should EMF peak scale with pole pairs?** §3.2.
3. **Is inheriting `AlternatorCoupling` from `GeneratorCoupling` acceptable**, or would you prefer
   a shared abstract base? §6.
4. ~~**Should the lockstep rule use a real union-find** over transmission lines?~~ Done in ac.8:
   `SubTickScheduler` groups islands by union-find over the lines. §3.7.
5. **Usage complexity.** The maintainer's stated objection in issue #936 is a design position
   about the mod's audience, not a technical one, and nothing here answers it. AC introduces
   synchronisation, power factor and rectification as things players must understand.
