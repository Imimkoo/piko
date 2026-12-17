package app.morphe.extension.newx.misc;

/** Immediate two-threshold hysteresis for X's forward-buffer loading. */
final class IbrahimBufferPolicy {
    private boolean throttled;

    synchronized boolean shouldThrottle(long bufferedUs, int targetSeconds, int resumeSeconds) {
        if (targetSeconds <= 0) {
            reset();
            return false;
        }

        int target = Math.max(1, Math.min(120, targetSeconds));
        int resume = Math.max(0, Math.min(Math.min(60, target - 1), resumeSeconds));
        long safeBufferedUs = Math.max(0L, bufferedUs);

        if (throttled) {
            if (safeBufferedUs <= resume * 1_000_000L) throttled = false;
        } else if (safeBufferedUs >= target * 1_000_000L) {
            throttled = true;
        }
        return throttled;
    }

    synchronized void reset() {
        throttled = false;
    }
}
