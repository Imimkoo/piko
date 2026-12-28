package app.morphe.extension.newx.misc;

/** Immediate two-threshold hysteresis for X's forward-buffer loading. */
final class IbrahimBufferPolicy {
    private boolean throttled;
    private int previousTarget = Integer.MIN_VALUE;
    private int previousResume = Integer.MIN_VALUE;
    private float previousSpeed = Float.NaN;

    synchronized boolean shouldThrottle(long bufferedUs, int targetSeconds, int resumeSeconds) {
        return shouldThrottle(bufferedUs, targetSeconds, resumeSeconds, 1f);
    }

    synchronized boolean shouldThrottle(
            long bufferedUs,
            int targetSeconds,
            int resumeSeconds,
            float playbackSpeed
    ) {
        if (targetSeconds <= 0) {
            reset();
            return false;
        }

        int target = Math.max(1, Math.min(120, targetSeconds));
        int resume = Math.max(0, Math.min(Math.min(60, target - 1), resumeSeconds));
        float speed = validSpeed(playbackSpeed) ? playbackSpeed : 1f;

        // Changing speed changes both thresholds; clear the old hysteresis state so the
        // newly calculated thresholds take effect immediately in either direction.
        if (target != previousTarget || resume != previousResume ||
                Float.isNaN(previousSpeed) || Math.abs(speed - previousSpeed) > 0.001f) {
            throttled = false;
            previousTarget = target;
            previousResume = resume;
            previousSpeed = speed;
        }

        double effectiveTargetUs = effectiveSeconds(target, speed) * 1_000_000d;
        double effectiveResumeUs = effectiveSeconds(resume, speed) * 1_000_000d;
        long safeBufferedUs = Math.max(0L, bufferedUs);

        if (throttled) {
            if (safeBufferedUs <= effectiveResumeUs) throttled = false;
        } else if (safeBufferedUs >= effectiveTargetUs) {
            throttled = true;
        }
        return throttled;
    }

    static double effectiveSeconds(int configuredSeconds, float playbackSpeed) {
        if (configuredSeconds <= 0) return 0d;
        float speed = validSpeed(playbackSpeed) ? playbackSpeed : 1f;
        return configuredSeconds + Math.max(0d, speed - 1d);
    }

    private static boolean validSpeed(float speed) {
        return speed > 0f && !Float.isNaN(speed) && !Float.isInfinite(speed);
    }

    synchronized void reset() {
        throttled = false;
        previousTarget = Integer.MIN_VALUE;
        previousResume = Integer.MIN_VALUE;
        previousSpeed = Float.NaN;
    }
}
