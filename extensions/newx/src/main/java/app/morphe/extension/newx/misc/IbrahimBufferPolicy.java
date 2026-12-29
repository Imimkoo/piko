package app.morphe.extension.newx.misc;

/**
 * Two-threshold hysteresis. A resume target equal to the stop target is supported:
 * in that case loading resumes only after the buffered duration falls below the target,
 * preventing rapid state flipping at the exact boundary.
 */
final class IbrahimBufferPolicy {
    private boolean throttled;

    synchronized boolean shouldThrottle(long bufferedUs, int forwardSeconds, int resumeSeconds) {
        if (forwardSeconds <= 0) {
            throttled = false;
            return false;
        }
        int forward = Math.max(1, Math.min(10, forwardSeconds));
        int resume = Math.max(1, Math.min(forward, resumeSeconds));
        long safeBufferedUs = Math.max(0L, bufferedUs);
        long forwardUs = forward * 1_000_000L;
        long resumeUs = resume * 1_000_000L;

        if (throttled) {
            boolean reachedResume = resume < forward
                    ? safeBufferedUs <= resumeUs
                    : safeBufferedUs < forwardUs;
            if (reachedResume) throttled = false;
        } else if (safeBufferedUs >= forwardUs) {
            throttled = true;
        }
        return throttled;
    }

    synchronized void reset() {
        throttled = false;
    }
}
