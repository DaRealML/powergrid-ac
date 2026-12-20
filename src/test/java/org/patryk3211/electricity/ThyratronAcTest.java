/*
 * Copyright 2026 patryk3211
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.patryk3211.electricity;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.patryk3211.powergrid.electricity.sim.AbstractElectricWire;
import org.patryk3211.powergrid.electricity.sim.ElectricWire;
import org.patryk3211.powergrid.electricity.sim.node.FloatingNode;
import org.patryk3211.powergrid.electricity.sim.node.VoltageSourceCoupling;
import org.patryk3211.powergrid.electricity.sim.special.ACVoltageSourceCoupling;
import org.patryk3211.powergrid.electricity.sim.special.LRSeriesWire;
import org.patryk3211.powergrid.electricity.sim.special.ThyratronWire;

/**
 * A thyratron on an alternating supply, stepped at the sub-tick rates an AC island really uses.
 *
 * <p>Upstream's DC tests ({@link ThyratronTest}) step once per world tick and never see a current
 * zero. On an AC island the tube's {@code preSolve} runs once per sub-tick, so anything it counts in
 * sub-ticks becomes a duration that shrinks with the rate. A gas tube goes out when its anode
 * current falls below the holding current, at the current zero, and stays out through the reverse
 * half-cycle because nothing re-ionises it: one strike and one extinction per cycle, no reverse
 * current. The model decides from the previous sub-tick's solution, so one sub-tick of firing lag
 * and at most one sub-tick of conduction past the zero are the irreducible residual; everything
 * beyond that is a bug.
 *
 * <p>Component values are the circuit board's defaults at a 60 V breakdown
 * ({@code ThyratronComponent}): Vh = 0.2 * Vb = 12 V, Ih = 0.5 / Vb, G = 50 S, mu = 20, grid tied
 * to the cathode so the tube strikes at 60 V.
 */
public class ThyratronAcTest extends TestHelper {
    private static final float MU = 20f;
    private static final float VB = 60f;
    private static final float VH = 12f;
    private static final float IH = 0.5f / VB;
    private static final float G_ON = 50f;

    private static final double AMPLITUDE = 100;
    private static final double FREQUENCY = 50;
    private static final float LOAD_R = 10;
    /**
     * 20 mH. Not the general case: from about 0.1 H up the tube still restrikes, because the
     * theta-method rings when the tube interrupts the inductor's current (docs/AC.md 3.18).
     */
    private static final double LOAD_L = 0.02;

    private static final int WARM_UP_TICKS = 40;
    private static final int MEASURED_TICKS = 200;

    /**
     * Below this a current is the open tube's leakage (100 V across OFF_CONDUCTANCE = 1e-6 S is
     * 0.1 mA), not conduction.
     */
    private static final double LEAKAGE = 1e-3;

    /** Anode supply through a load into the tube, cathode and grid at ground. */
    private static final class Rig {
        final Network net = new Network();
        final ACVoltageSourceCoupling source;
        final ThyratronWire tube;

        Rig(boolean inductive) {
            var hot = new FloatingNode();
            net.network.addNode(hot);
            source = new ACVoltageSourceCoupling(hot, null, 0.001f, AMPLITUDE, FREQUENCY);
            net.network.addNode(source);
            var ground = net.N();
            net.network.addNode(new VoltageSourceCoupling(ground, null, 0f, 0f));

            var anode = net.N();
            var grid = net.N();
            AbstractElectricWire load = inductive
                    ? new LRSeriesWire(LOAD_L, LOAD_R, hot, anode)
                    : new ElectricWire(LOAD_R, hot, anode);
            net.network.addWire(load);
            net.network.addWire(new ElectricWire(0.001f, grid, ground));
            tube = new ThyratronWire(MU, VB, VH, IH, G_ON, ground, anode, grid);
            net.network.addWire(tube);
        }

        /** Everything the assertions need, gathered per sub-tick over the measured window. */
        Stats run(int subTicks) {
            var stats = new Stats();
            var wasLit = false;
            var previousPhase = source.getPhase();
            var cycle = 0;
            var firesThisCycle = 0;
            var transitionsThisCycle = 0;
            var reverseThisCycle = 0;
            var belowHoldingRun = 0;

            for(int t = 0; t < WARM_UP_TICKS + MEASURED_TICKS; ++t) {
                var measuring = t >= WARM_UP_TICKS;
                net.network.prepare(subTicks);
                for(int s = 0; s < subTicks; ++s) {
                    net.network.singleTick();
                    // isLit() is the state preSolve chose for the solve that just ran.
                    var lit = tube.isLit();
                    var current = tube.current();
                    var phase = source.getPhase();

                    if(phase < previousPhase) {
                        // A cycle boundary. The first partial cycle of the window is not counted.
                        if(measuring && cycle > 0) {
                            stats.cycles++;
                            stats.minFiresPerCycle = Math.min(stats.minFiresPerCycle, firesThisCycle);
                            stats.maxFiresPerCycle = Math.max(stats.maxFiresPerCycle, firesThisCycle);
                            stats.maxTransitionsPerCycle = Math.max(stats.maxTransitionsPerCycle, transitionsThisCycle);
                            stats.maxReversePerCycle = Math.max(stats.maxReversePerCycle, reverseThisCycle);
                        }
                        if(measuring)
                            cycle++;
                        firesThisCycle = 0;
                        transitionsThisCycle = 0;
                        reverseThisCycle = 0;
                    }
                    previousPhase = phase;

                    if(measuring) {
                        if(lit != wasLit) {
                            transitionsThisCycle++;
                            if(lit) {
                                firesThisCycle++;
                                stats.fires++;
                                stats.firePhaseSum += phase;
                                stats.maxFirePhase = Math.max(stats.maxFirePhase, phase);
                            } else {
                                stats.extinguishPhaseSum += phase;
                            }
                        }
                        if(current < -LEAKAGE) {
                            reverseThisCycle++;
                            stats.reverseSamples++;
                            stats.reverseCharge += current * net.network.getDeltaTime();
                        }
                        // Sub-ticks spent lit below the holding current. The decision is made from
                        // the previous solve, so one is unavoidable; two is a grace period.
                        if(lit && current < IH) {
                            belowHoldingRun++;
                            stats.maxBelowHoldingRun = Math.max(stats.maxBelowHoldingRun, belowHoldingRun);
                        } else {
                            belowHoldingRun = 0;
                        }
                        stats.minCurrent = Math.min(stats.minCurrent, current);
                        stats.currentSum += current;
                        stats.samples++;
                    }
                    wasLit = lit;
                }
            }
            return stats;
        }
    }

    private static final class Stats {
        int samples;
        int cycles;
        int fires;
        int minFiresPerCycle = Integer.MAX_VALUE;
        int maxFiresPerCycle;
        int maxTransitionsPerCycle;
        int maxReversePerCycle;
        int reverseSamples;
        int maxBelowHoldingRun;
        double reverseCharge;
        double minCurrent = Double.MAX_VALUE;
        double currentSum;
        double firePhaseSum;
        double extinguishPhaseSum;
        double maxFirePhase;

        double firesPerSecond() {
            return fires / (MEASURED_TICKS * 0.05);
        }

        double meanCurrent() {
            return currentSum / samples;
        }

        double meanFireDegrees() {
            return Math.toDegrees(firePhaseSum / Math.max(fires, 1));
        }

        double meanExtinguishDegrees() {
            return Math.toDegrees(extinguishPhaseSum / Math.max(fires, 1));
        }

        @Override
        public String toString() {
            return String.format("cycles=%d fires=%d (%.1f/s) fires/cycle=[%d,%d] transitions/cycle<=%d "
                            + "reverse samples=%d (<=%d/cycle) reverse charge=%.4f C min I=%.3f A "
                            + "lit-below-Ih run<=%d mean I=%.4f A strike at %.1f deg (max %.1f) "
                            + "extinction at %.1f deg",
                    cycles, fires, firesPerSecond(), minFiresPerCycle, maxFiresPerCycle,
                    maxTransitionsPerCycle, reverseSamples, maxReversePerCycle, reverseCharge,
                    minCurrent, maxBelowHoldingRun, meanCurrent(), meanFireDegrees(),
                    Math.toDegrees(maxFirePhase), meanExtinguishDegrees());
        }
    }

    /** Supply angle at which the anode reaches the strike voltage, 36.87 deg. */
    private static final double STRIKE_ANGLE = Math.asin(VB / AMPLITUDE);

    /** Supply angle at which the forward current falls to zero, where the supply is back at Vh. */
    private static final double EXTINCTION_ANGLE = Math.PI - Math.asin(VH / AMPLITUDE);

    /** Mean anode current of the ideal half-wave struck at {@code strike} and out at the zero. */
    private static double halfWaveMean(double strike) {
        var area = AMPLITUDE * (Math.cos(strike) - Math.cos(EXTINCTION_ANGLE))
                - VH * (EXTINCTION_ANGLE - strike);
        return area / (LOAD_R + 1 / G_ON) / (2 * Math.PI);
    }

    /**
     * Largest reverse current one sub-tick past the zero: the supply's steepest slope, A * 2 pi f,
     * times one step, through the load. 4.9 A at 32 sub-ticks, 2.5 A at 64.
     */
    private static double oneStepReverseCurrent(int subTicks) {
        return AMPLITUDE * 2 * Math.PI * FREQUENCY * (0.05 / subTicks) / LOAD_R;
    }

    @Test
    void resistiveLoadAt32SubTicksStrikesOncePerCycle() {
        strikesOncePerCycleAndGoesOutAtTheCurrentZero("resistive", 32);
    }

    @Test
    void resistiveLoadAt64SubTicksStrikesOncePerCycle() {
        strikesOncePerCycleAndGoesOutAtTheCurrentZero("resistive", 64);
    }

    @Test
    void inductiveLoadAt32SubTicksStrikesOncePerCycle() {
        strikesOncePerCycleAndGoesOutAtTheCurrentZero("inductive", 32);
    }

    @Test
    void inductiveLoadAt64SubTicksStrikesOncePerCycle() {
        strikesOncePerCycleAndGoesOutAtTheCurrentZero("inductive", 64);
    }

    private static void strikesOncePerCycleAndGoesOutAtTheCurrentZero(String load, int subTicks) {
        var stats = new Rig(load.equals("inductive")).run(subTicks);
        System.out.printf("ThyratronAcTest %s load at %d sub-ticks: %s%n", load, subTicks, stats);

        Assertions.assertTrue(stats.cycles >= 490, "Expected about 500 whole cycles, " + stats);
        // No chatter: exactly one strike and one extinction in every cycle.
        Assertions.assertEquals(1, stats.minFiresPerCycle, "A cycle without a strike: " + stats);
        Assertions.assertEquals(1, stats.maxFiresPerCycle, "Restrikes within a cycle: " + stats);
        Assertions.assertEquals(2, stats.maxTransitionsPerCycle, "Chatter: " + stats);
        Assertions.assertEquals(FREQUENCY, stats.firesPerSecond(), 0.5, "Strikes per second: " + stats);
        // The tube goes out at the first sub-tick that sees the current below Ih, so it spends at
        // most one sub-tick lit there and carries reverse current in at most one sub-tick a cycle.
        Assertions.assertTrue(stats.maxBelowHoldingRun <= 1,
                "Lit below the holding current for more than one sub-tick: " + stats);
        Assertions.assertTrue(stats.maxReversePerCycle <= 1,
                "Reverse conduction for more than one sub-tick a cycle: " + stats);
        // The one reverse sample is bounded by how far the supply moves in one sub-tick past the
        // zero. Derived for the resistive load; the inductor only slows the current down.
        var oneStep = oneStepReverseCurrent(subTicks);
        Assertions.assertTrue(stats.minCurrent > -oneStep,
                String.format("Reverse current beyond one sub-tick's worth (%.2f A): %s", oneStep, stats));
    }

    @Test
    void resistiveHalfWaveAt32SubTicksMatchesTheIdeal() {
        resistiveHalfWaveMatchesTheIdealWithinOneSubTickOfLag(32);
    }

    @Test
    void resistiveHalfWaveAt64SubTicksMatchesTheIdeal() {
        resistiveHalfWaveMatchesTheIdealWithinOneSubTickOfLag(64);
    }

    private static void resistiveHalfWaveMatchesTheIdealWithinOneSubTickOfLag(int subTicks) {
        var stats = new Rig(false).run(subTicks);
        var ideal = halfWaveMean(STRIKE_ANGLE);
        var stepDegrees = 360 * FREQUENCY * 0.05 / subTicks;
        System.out.printf("ThyratronAcTest resistive at %d sub-ticks: ideal mean %.4f A, step %.2f deg: %s%n",
                subTicks, ideal, stepDegrees, stats);

        // The tube sees last sub-tick's anode voltage, so it strikes between one and two steps
        // after the supply crosses Vb (36.87 deg), never before and never later.
        var idealStrike = Math.toDegrees(STRIKE_ANGLE);
        Assertions.assertTrue(stats.meanFireDegrees() > idealStrike,
                "Struck before the anode reached Vb: " + stats);
        Assertions.assertTrue(Math.toDegrees(stats.maxFirePhase) <= idealStrike + 2 * stepDegrees + 1e-6,
                "Struck more than two steps late: " + stats);
        // Extinction no later than two steps past the forward current falling below Ih (173.1 deg):
        // one step of sampling, the sub-tick that first sees the current below Ih, and one of
        // decision lag, because preSolve acts on the previous solve.
        var idealExtinction = Math.toDegrees(EXTINCTION_ANGLE);
        Assertions.assertTrue(stats.meanExtinguishDegrees() <= idealExtinction + 2 * stepDegrees,
                "Went out late: " + stats);
        // Mean current, bracketed by the one-step budget rather than by a percentage: no more than
        // the ideal half-wave (conduction past the zero is reverse, so it only subtracts), no less
        // than the half-wave struck the full two steps late less one sample of reverse current a
        // cycle: 0.84 A at 32 sub-ticks, 1.79 A at 64. A sanity bound, not the discriminating one;
        // upstream's grace period fails the extinction check above.
        var dt = 0.05 / subTicks;
        var lower = halfWaveMean(STRIKE_ANGLE + 2 * Math.toRadians(stepDegrees))
                - oneStepReverseCurrent(subTicks) * dt * FREQUENCY;
        Assertions.assertTrue(stats.meanCurrent() <= ideal && stats.meanCurrent() >= lower,
                String.format("Mean anode current outside [%.4f, %.4f] A: %s", lower, ideal, stats));
    }
}
