package app.morphe.extension.newx.misc;

/**
 * Per-player hysteresis state for the Timeline LoadControl hook.
 *
 * <p>The hook returns {@code true} only while X should stop requesting additional media. It
 * leaves the native LoadControl decision untouched as soon as the low-water mark has remained
 * stable for the configured interval.</p>
 */
final class IbrahimBufferPolicy {
    private boolean throttled;
    private long resumeCandidateSinceMs = -1L;

    synchronized boolean shouldThrottle(
            long bufferedUs,
            boolean enabled,
            int targetSeconds,
            int resumeSeconds,
            int stabilityMillis,
            long nowMs) {
        if (!enabled || targetSeconds <= 0) {
            reset();
            return false;
        }

        int target = Math.max(1, Math.min(120, targetSeconds));
        int resume = Math.max(0, Math.min(Math.min(60, target - 1), resumeSeconds));
        int stability = Math.max(0, Math.min(10_000, stabilityMillis));
        long safeBufferedUs = Math.max(0L, bufferedUs);
        long targetUs = target * 1_000_000L;
        long resumeUs = resume * 1_000_000L;

        if (throttled) {
            if (safeBufferedUs <= resumeUs) {
                if (resumeCandidateSinceMs < 0L) {
                    resumeCandidateSinceMs = nowMs;
                }
                if (nowMs - resumeCandidateSinceMs >= stability) {
                    throttled = false;
                    resumeCandidateSinceMs = -1L;
                }
            } else {
                // The buffer rose above the low-water mark. Require a new stable low period.
                resumeCandidateSinceMs = -1L;
            }
        } else if (safeBufferedUs >= targetUs) {
            throttled = true;
            resumeCandidateSinceMs = -1L;
        }

        return throttled;
    }

    synchronized void reset() {
        throttled = false;
        resumeCandidateSinceMs = -1L;
    }
}
