package app.morphe.extension.newx.misc;

/**
 * Per-player target/resume hysteresis for X's Timeline and Failover LoadControl adapters.
 */
final class IbrahimBufferPolicy {
    private boolean throttled;

    /**
     * Convert a user-configured threshold (the baseline at 1x) into its active value.
     * Every 1.0x increase in playback speed adds one second to both thresholds.
     * This is a pure calculation, so returning to 1x restores the exact saved baseline.
     */
    static double effectiveSeconds(int configuredSeconds, float playbackSpeed) {
        float speed = playbackSpeed;
        if (!Float.isFinite(speed) || speed <= 0.0f) speed = 1.0f;
        speed = Math.max(0.25f, Math.min(4.0f, speed));

        double adjusted = configuredSeconds + ((double) speed - 1.0d);
        return Math.max(0.0d, Math.min(120.0d, adjusted));
    }

    synchronized boolean shouldThrottle(long bufferedUs, double targetSeconds, double resumeSeconds) {
        if (!Double.isFinite(targetSeconds) || targetSeconds <= 0.0d) {
            reset();
            return false;
        }

        double target = Math.max(0.1d, Math.min(120.0d, targetSeconds));
        double resume = Double.isFinite(resumeSeconds) ? resumeSeconds : 0.0d;
        resume = Math.max(0.0d, Math.min(target - 0.05d, resume));

        long safeBufferedUs = Math.max(0L, bufferedUs);
        long targetUs = Math.round(target * 1_000_000.0d);
        long resumeUs = Math.round(resume * 1_000_000.0d);

        if (throttled) {
            // Resume when the real buffered duration reaches the speed-adjusted lower threshold.
            if (safeBufferedUs <= resumeUs) {
                throttled = false;
            }
        } else if (safeBufferedUs >= targetUs) {
            throttled = true;
        }

        return throttled;
    }

    synchronized void reset() {
        throttled = false;
    }
}
