package app.morphe.extension.newx.misc;

/**
 * Per-player target/resume hysteresis for X's Timeline and Failover LoadControl adapters.
 */
final class IbrahimBufferPolicy {
    private boolean throttled;

    synchronized boolean shouldThrottle(long bufferedUs, int targetSeconds, int resumeSeconds) {
        if (targetSeconds <= 0) {
            reset();
            return false;
        }

        int target = Math.max(1, Math.min(60, targetSeconds));
        int resume = Math.max(0, Math.min(target - 1, resumeSeconds));
        long safeBufferedUs = Math.max(0L, bufferedUs);
        long targetUs = target * 1_000_000L;
        long resumeUs = resume * 1_000_000L;

        if (throttled) {
            // Resume immediately when the real buffered duration reaches the lower threshold.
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
