package app.morphe.extension.newx.misc;

/** Two-threshold hysteresis that stops prefetch at the forward target and resumes at the lower threshold. */
final class IbrahimBufferPolicy {
    private boolean throttled;

    synchronized boolean shouldThrottle(long bufferedUs, int forwardSeconds, int resumeSeconds) {
        if (forwardSeconds <= 0) {
            throttled = false;
            return false;
        }
        int forward = Math.max(1, Math.min(60, forwardSeconds));
        int resume = Math.max(0, Math.min(forward - 1, resumeSeconds));
        long safeBufferedUs = Math.max(0L, bufferedUs);
        long forwardUs = forward * 1_000_000L;
        long resumeUs = resume * 1_000_000L;

        if (throttled) {
            if (safeBufferedUs <= resumeUs) throttled = false;
        } else if (safeBufferedUs >= forwardUs) {
            throttled = true;
        }
        return throttled;
    }

    synchronized void reset() {
        throttled = false;
    }
}
