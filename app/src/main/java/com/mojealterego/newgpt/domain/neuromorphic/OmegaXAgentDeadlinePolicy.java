package com.mojealterego.newgpt.domain.neuromorphic;

/**
 * Pure, deterministic virtual-deadline admission policy for an agent DAG.
 * This is a software scheduler heuristic, not physical CPU/NPU scheduling.
 * Its only inputs are DAG metadata; prompts, outputs and tenant memories are never inspected.
 */
public final class OmegaXAgentDeadlinePolicy {
    public static final double CACHE_WEIGHT = 0.45;
    public static final double SPEEDUP_WEIGHT = 0.35;
    public static final double CRITICALITY_WEIGHT = 0.20;
    public static final long QUANTUM_US = 500L;

    private OmegaXAgentDeadlinePolicy() { }

    public static double priorityScore(
            double cacheWarmth, double speedupFactor, double latencyCriticality) {
        if (!Double.isFinite(cacheWarmth) || !Double.isFinite(speedupFactor)
                || !Double.isFinite(latencyCriticality)) {
            throw new IllegalArgumentException("Scheduler telemetry must be finite");
        }
        return CACHE_WEIGHT * clamp(cacheWarmth, 0.0, 1.0)
                + SPEEDUP_WEIGHT * clamp(speedupFactor / 4.0, 0.0, 1.0)
                + CRITICALITY_WEIGHT * clamp(latencyCriticality, 0.0, 1.0);
    }

    /** Lower virtual deadline has higher admission priority. */
    public static long virtualDeadlineUs(
            long virtualRuntimeUs, double cacheWarmth,
            double speedupFactor, double latencyCriticality) {
        if (virtualRuntimeUs < 0) {
            throw new IllegalArgumentException("Negative virtual runtime");
        }
        double score = priorityScore(cacheWarmth, speedupFactor, latencyCriticality);
        long delta = (long) Math.ceil(QUANTUM_US / Math.max(0.05, score));
        return virtualRuntimeUs > Long.MAX_VALUE - delta
                ? Long.MAX_VALUE : virtualRuntimeUs + delta;
    }

    /**
     * DAG-derived telemetry; never based on the text of an agent request.
     * A larger downstream critical path is admitted first under contention.
     */
    public static long deadlineForDagNode(
            int dependencyCount, int downstreamDepth, int maximumDepth) {
        if (dependencyCount < 0 || downstreamDepth < 0 || maximumDepth < 0
                || downstreamDepth > maximumDepth) {
            throw new IllegalArgumentException("Invalid DAG topology metrics");
        }
        double cacheWarmth = Math.min(1.0, dependencyCount / 4.0);
        double criticality = (downstreamDepth + 1.0) / (maximumDepth + 1.0);
        double speedup = 4.0 * criticality;
        return virtualDeadlineUs(0, cacheWarmth, speedup, criticality);
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
