package com.mojealterego.newgpt.domain.neuromorphic;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Bounded, deterministic software spiking network. P/E/Sparse are logical roles, NOT hardware cores.
 * Execution budget is cooperative best-effort wall time, not a hard real-time guarantee.
 * This does not replace GPU, NPU, CPU, JNI/llama.cpp inference or a shader compiler.
 */
public final class OmegaXNeuromorphicVArch {
    public enum Mode { STATEFUL, STATELESS_FRAME }
    public enum Status { COMMIT_NEUROMORPHIC_VARCH, COMMIT_R3MEM, ABORT_SAFE }
    public static final int SIGNAL_DIM = 16;
    public static final int RESULT_DIM = 36;

    public static final class Telemetry {
        public final double cacheWarmth, speedupFactor, latencyCriticality;
        public Telemetry(double cacheWarmth, double speedupFactor, double latencyCriticality) {
            if (!Double.isFinite(cacheWarmth) || !Double.isFinite(speedupFactor)
                    || !Double.isFinite(latencyCriticality))
                throw new IllegalArgumentException("Non-finite scheduler telemetry");
            if (cacheWarmth < 0 || speedupFactor < 0 || latencyCriticality < 0)
                throw new IllegalArgumentException("Negative scheduler telemetry");
            this.cacheWarmth = Math.min(1.0, cacheWarmth);
            this.speedupFactor = Math.min(4.0, speedupFactor);
            this.latencyCriticality = Math.min(1.0, latencyCriticality);
        }
    }

    public static final class Result {
        public final Status status;
        public final long tick;
        public final String cacheToken;
        public final double priorityScore, virtualDeadlineUs, elapsedMs, energy;
        public final double[] logic, scene, graphics, physics, systemIo;
        public final int cacheEntries;
        public final long hits, misses;
        private Result(Status status, long tick, String cacheToken, double priorityScore,
                       double virtualDeadlineUs, double elapsedMs, double energy, double[] vector,
                       int cacheEntries, long hits, long misses) {
            this.status = status;
            this.tick = tick;
            this.cacheToken = cacheToken;
            this.priorityScore = priorityScore;
            this.virtualDeadlineUs = virtualDeadlineUs;
            this.elapsedMs = elapsedMs;
            this.energy = energy;
            this.logic = Arrays.copyOfRange(vector, 0, 6);
            this.scene = Arrays.copyOfRange(vector, 6, 12);
            this.graphics = Arrays.copyOfRange(vector, 12, 22);
            this.physics = Arrays.copyOfRange(vector, 22, 30);
            this.systemIo = Arrays.copyOfRange(vector, 30, 36);
            this.cacheEntries = cacheEntries;
            this.hits = hits;
            this.misses = misses;
        }
        public double[] combined() {
            double[] out = new double[RESULT_DIM];
            System.arraycopy(logic, 0, out, 0, 6);
            System.arraycopy(scene, 0, out, 6, 6);
            System.arraycopy(graphics, 0, out, 12, 10);
            System.arraycopy(physics, 0, out, 22, 8);
            System.arraycopy(systemIo, 0, out, 30, 6);
            return out;
        }
    }

    private static final class Neuron {
        double potential;
        int refractory;
        final double threshold, leak;
        Neuron(double threshold, double leak) {
            this.threshold = threshold;
            this.leak = leak;
        }
        double step(double drive, double phase) {
            if (refractory > 0) {
                --refractory;
                potential *= leak * 0.5;
                return 0.0;
            }
            double value = drive * (0.85 + 0.15 * Math.cos(phase));
            potential = Math.max(-2.5, Math.min(2.5, potential * leak + value));
            if (Math.abs(potential) < threshold) return 0.0;
            double spike = Math.tanh(potential);
            potential *= 0.25;
            refractory = 1;
            return spike;
        }
    }

    private static final class Cluster {
        final String id;
        final int inputDim;
        final double phaseSeed;
        final double[][] synapses;
        final Neuron[] neurons;
        Cluster(String id, int inputs, int outputs, double phaseSeed, double sparsity,
                double threshold, double leak) {
            this.id = id;
            this.inputDim = inputs;
            this.phaseSeed = phaseSeed;
            synapses = new double[outputs][inputs];
            neurons = new Neuron[outputs];
            for (int r = 0; r < outputs; r++) {
                neurons[r] = new Neuron(threshold, leak);
                for (int c = 0; c < inputs; c++) {
                    double w = Math.sin((r + 1) * GOLDEN_PHI + (c + 1) * phaseSeed) * 0.64;
                    synapses[r][c] = Math.abs(w) < sparsity ? 0.0 : w;
                }
            }
        }

        // Direct in-process spike bus: no concatenation allocations along the hot path.
        double[] forward(long tick, double[]... spans) {
            int count = 0;
            for (double[] span : spans) count += span.length;
            if (count != inputDim) throw new IllegalArgumentException(id + " input dimension");
            double[] outputs = new double[neurons.length];
            for (int r = 0; r < neurons.length; r++) {
                double acc = 0;
                int c = 0;
                for (double[] span : spans) {
                    for (double value : span) {
                        double w = synapses[r][c++];
                        if (w != 0 && value != 0) acc += w * value;
                    }
                }
                double phase = tick * 0.45 + (r + 1) * GOLDEN_PHI * phaseSeed;
                double spike = neurons[r].step(acc, phase);
                outputs[r] = 0.72 * spike + 0.28 * Math.tanh(neurons[r].potential);
            }
            return outputs;
        }
        void snapshot(double[] potentials, int[] refractory) {
            for (int i = 0; i < neurons.length; i++) {
                potentials[i] = neurons[i].potential;
                refractory[i] = neurons[i].refractory;
            }
        }
        void restore(double[] potentials, int[] refractory) {
            for (int i = 0; i < neurons.length; i++) {
                neurons[i].potential = potentials[i];
                neurons[i].refractory = refractory[i];
            }
        }
        void reset() {
            for (Neuron neuron : neurons) {
                neuron.potential = 0;
                neuron.refractory = 0;
            }
        }
    }

    private static final class CacheSlot {
        final String token;
        final double[] original, result;
        final double energy;
        long hits, used;
        double resonance;
        CacheSlot(String token, double[] original, double[] result, double energy, long used) {
            this.token = token;
            this.original = original.clone();
            this.result = result.clone();
            this.energy = energy;
            this.used = used;
            this.hits = 1;
            this.resonance = 1;
        }
    }

    private static final double GOLDEN_PHI = (1 + Math.sqrt(5.0)) / 2.0;
    private final Cluster[] clusters = {
        new Cluster("P_Spike_Perception", 16, 16, 0.5, 0.00, 0.52, 0.85),
        new Cluster("P_Spike_LogicAndScene", 16, 12, GOLDEN_PHI, 0.05, 0.54, 0.86),
        new Cluster("E_Cluster_Graphics", 28, 10, 1.18, 0.10, 0.55, 0.84),
        new Cluster("E_Cluster_Physics", 22, 8, 0.94, 0.10, 0.57, 0.85),
        new Cluster("Sparse_Spike_SystemIO", 30, 6, 0.82, 0.25, 0.59, 0.88),
        new Cluster("ZeroHop_FeedbackMesh", 36, 16, GOLDEN_PHI * 0.5, 0.15, 0.60, 0.82)
    };
    private final Mode mode;
    private final LongSupplier clock;
    private final long budgetNs;
    private final int capacity;
    private final double quantStep;
    private final Map<String, CacheSlot> cache = new HashMap<>();
    private long tick, hits, misses, useCounter;
    private double virtualRuntimeUs;
    private String statefulScope;
    private long statefulEpoch = -1L;

    public OmegaXNeuromorphicVArch(double frameBudgetMs, int cacheCapacity, double quantStep, Mode mode) {
        this(frameBudgetMs, cacheCapacity, quantStep, mode, System::nanoTime);
    }

    // Package-private clock injection permits deterministic rollback tests without Android.
    OmegaXNeuromorphicVArch(double frameBudgetMs, int cacheCapacity, double quantStep, Mode mode,
                           LongSupplier clock) {
        if (!Double.isFinite(frameBudgetMs) || frameBudgetMs < 0.05 || frameBudgetMs > 1000)
            throw new IllegalArgumentException("frameBudgetMs must be in [0.05,1000]");
        if (cacheCapacity < 0 || cacheCapacity > 8192)
            throw new IllegalArgumentException("cacheCapacity out of range");
        if (!Double.isFinite(quantStep) || quantStep < 0.0001 || quantStep > 1)
            throw new IllegalArgumentException("invalid quantization step");
        this.budgetNs = (long) (frameBudgetMs * 1_000_000.0);
        this.capacity = cacheCapacity;
        this.quantStep = quantStep;
        this.mode = java.util.Objects.requireNonNull(mode);
        this.clock = java.util.Objects.requireNonNull(clock);
    }

    // An authenticated caller must supply a distinct scope per tenant/session.
    public synchronized Result execute(double[] rawSignals, Telemetry telemetry,
                                       String scopeId, long causalEpoch) {
        if (scopeId == null || scopeId.isEmpty() || scopeId.length() > 128 ||
                !scopeId.matches("[A-Za-z0-9._:-]+"))
            throw new IllegalArgumentException("Invalid memory scope identifier");
        if (rawSignals == null || rawSignals.length != SIGNAL_DIM)
            throw new IllegalArgumentException("Expected exactly 16 signals");
        if (telemetry == null || causalEpoch < 0)
            throw new IllegalArgumentException("Invalid telemetry or epoch");
        if (mode == Mode.STATEFUL && statefulScope != null &&
                (!statefulScope.equals(scopeId) || statefulEpoch != causalEpoch))
            throw new IllegalArgumentException("Stateful SNN instance is bound to its initial scope and epoch");
        double[] input = rawSignals.clone();
        for (double x : input)
            if (!Double.isFinite(x) || Math.abs(x) > 1000)
                throw new IllegalArgumentException("Nonfinite or unbounded signal");
        final long start = clock.getAsLong();
        final long candidateTick = tick + 1;
        final double priority = 0.45 * telemetry.cacheWarmth +
                0.35 * telemetry.speedupFactor / 4.0 + 0.20 * telemetry.latencyCriticality;
        final double deadline = virtualRuntimeUs + 500.0 / Math.max(0.05, priority);

        // Stateful LIF history is not cacheable without the full transition state.
        if (mode == Mode.STATELESS_FRAME)
            for (Cluster cluster : clusters) cluster.reset();
        double[][] potentials = new double[clusters.length][];
        int[][] refractory = new int[clusters.length][];
        for (int i = 0; i < clusters.length; i++) {
            potentials[i] = new double[clusters[i].neurons.length];
            refractory[i] = new int[clusters[i].neurons.length];
            clusters[i].snapshot(potentials[i], refractory[i]);
        }

        try {
            long phaseTick = mode == Mode.STATELESS_FRAME ? 0L : candidateTick;
            double[] scaled = new double[16];
            for (int i = 0; i < 16; i++) scaled[i] = Math.tanh(input[i] * GOLDEN_PHI * 0.5);
            double[] spikes = clusters[0].forward(phaseTick, scaled);
            checkBudget(start);
            String token = cacheToken(spikes, scopeId, causalEpoch);
            if (mode == Mode.STATELESS_FRAME && capacity > 0) {
                CacheSlot slot = cache.get(token);
                if (slot != null && Arrays.equals(spikes, slot.original)) {
                    restore(potentials, refractory);
                    checkBudget(start);
                    slot.hits++;
                    slot.used = ++useCounter;
                    double diff = averageAbsoluteDelta(spikes, slot.original);
                    slot.resonance = (1.0 - Math.min(1.0, diff)) *
                            (1.0 + Math.abs(Math.cos(slot.hits * GOLDEN_PHI)));
                    hits++;
                    tick = candidateTick;
                    virtualRuntimeUs += 125.0;
                    return makeResult(Status.COMMIT_R3MEM, token, priority,
                            deadline, slot.energy, slot.result, start);
                }
                misses++;
            }

            double[] logicScene = clusters[1].forward(phaseTick, spikes);
            checkBudget(start);
            double[] graphics = clusters[2].forward(phaseTick, spikes, logicScene);
            checkBudget(start);
            double[] physics = clusters[3].forward(phaseTick, logicScene, graphics);
            checkBudget(start);
            double[] systemIo = clusters[4].forward(phaseTick, logicScene, graphics, physics);
            checkBudget(start);
            clusters[5].forward(phaseTick, logicScene, graphics, physics, systemIo);
            double energy = energy(logicScene, graphics, physics, systemIo);
            double[] output = join(logicScene, graphics, physics, systemIo);
            if (output.length != RESULT_DIM || !Double.isFinite(energy) || energy >= 2.4)
                throw new RejectedFrame();
            for (double value : output)
                if (!Double.isFinite(value)) throw new RejectedFrame();
            checkBudget(start);
            if (mode == Mode.STATELESS_FRAME) {
                restore(potentials, refractory);
                if (capacity > 0) putCache(token, spikes, output, energy);
            }
            tick = candidateTick;
            virtualRuntimeUs += 125.0;
            if (mode == Mode.STATEFUL && statefulScope == null) {
                statefulScope = scopeId;
                statefulEpoch = causalEpoch;
            }
            return makeResult(Status.COMMIT_NEUROMORPHIC_VARCH, token,
                    priority, deadline, energy, output, start);
        } catch (RejectedFrame aborted) {
            restore(potentials, refractory);
            return makeResult(Status.ABORT_SAFE, "", priority, deadline,
                    0.0, new double[RESULT_DIM], start);
        } catch (RuntimeException exception) {
            restore(potentials, refractory);
            throw exception;
        }
    }

    private static final class RejectedFrame extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
    private void checkBudget(long started) {
        if (clock.getAsLong() - started > budgetNs) throw new RejectedFrame();
    }
    private void restore(double[][] potentials, int[][] refractory) {
        for (int i = 0; i < clusters.length; i++)
            clusters[i].restore(potentials[i], refractory[i]);
    }
    private void putCache(String token, double[] source, double[] result, double energy) {
        if (!cache.containsKey(token) && cache.size() >= capacity) {
            String victim = null;
            for (Map.Entry<String, CacheSlot> entry : cache.entrySet()) {
                if (victim == null) victim = entry.getKey();
                else {
                    CacheSlot previous = cache.get(victim);
                    CacheSlot current = entry.getValue();
                    if (current.resonance < previous.resonance ||
                            (current.resonance == previous.resonance && current.used < previous.used))
                        victim = entry.getKey();
                }
            }
            cache.remove(victim);
        }
        cache.put(token, new CacheSlot(token, source, result, energy, ++useCounter));
    }
    public synchronized void invalidateEpoch() { cache.clear(); }
    public synchronized int cacheEntries() { return cache.size(); }
    public synchronized long cacheHits() { return hits; }
    public synchronized long cacheMisses() { return misses; }

    private Result makeResult(Status status, String token, double priority,
                              double deadline, double energy, double[] output, long start) {
        return new Result(status, tick, token, priority, deadline,
                (clock.getAsLong() - start) / 1_000_000.0, energy,
                output, cache.size(), hits, misses);
    }
    private String cacheToken(double[] input, String scopeId, long epoch) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] scope = scopeId.getBytes(StandardCharsets.UTF_8);
            ByteBuffer buffer = ByteBuffer.allocate(8 * (input.length + 2) + 4 + scope.length)
                    .order(ByteOrder.LITTLE_ENDIAN);
            buffer.putLong(1L);
            buffer.putLong(epoch);
            buffer.putInt(scope.length);
            buffer.put(scope);
            for (double value : input) buffer.putLong(Math.round(value / quantStep));
            byte[] hash = digest.digest(buffer.array());
            StringBuilder result = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                result.append(Character.forDigit((hash[i] >>> 4) & 15, 16));
                result.append(Character.forDigit(hash[i] & 15, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
    private static double averageAbsoluteDelta(double[] a, double[] b) {
        double sum = 0.0;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
        return sum / a.length;
    }
    private static double[] join(double[]... spans) {
        int count = 0;
        for (double[] span : spans) count += span.length;
        double[] result = new double[count];
        int position = 0;
        for (double[] span : spans) {
            System.arraycopy(span, 0, result, position, span.length);
            position += span.length;
        }
        return result;
    }
    private static double energy(double[] logicScene, double[] graphics,
                                 double[] physics, double[] systemIo) {
        double l = 0.0, g = 0.0, io = 0.0;
        for (int i = 0; i < 6; i++) l += Math.pow(logicScene[i] - logicScene[i + 6], 2) / 6.0;
        for (int i = 0; i < 10; i++) g += Math.pow(graphics[i] - physics[i % 8], 2) / 10.0;
        for (double value : systemIo) io += value * value / 6.0;
        return (l + g + io) / 3.0;
    }
}
