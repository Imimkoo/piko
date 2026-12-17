package app.morphe.extension.newx.misc;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class IbrahimBufferPolicyTest {
    @Test
    public void startsThrottlingAtTargetAndResumesAfterStableLowWaterMark() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertFalse(policy.shouldThrottle(2_900_000L, true, 3, 2, 500, 0L));
        assertTrue(policy.shouldThrottle(3_000_000L, true, 3, 2, 500, 100L));

        // Being above the resume threshold must keep loading paused.
        assertTrue(policy.shouldThrottle(2_100_000L, true, 3, 2, 500, 200L));

        // Crossing the low-water mark starts, but does not complete, the stability window.
        assertTrue(policy.shouldThrottle(1_900_000L, true, 3, 2, 500, 300L));
        assertTrue(policy.shouldThrottle(1_900_000L, true, 3, 2, 500, 799L));
        assertFalse(policy.shouldThrottle(1_900_000L, true, 3, 2, 500, 800L));
    }

    @Test
    public void risingAboveResumeResetsTheStabilityWindow() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, true, 3, 2, 500, 0L));
        assertTrue(policy.shouldThrottle(1_900_000L, true, 3, 2, 500, 100L));
        assertTrue(policy.shouldThrottle(2_100_000L, true, 3, 2, 500, 400L));
        assertTrue(policy.shouldThrottle(1_900_000L, true, 3, 2, 500, 600L));
        assertTrue(policy.shouldThrottle(1_900_000L, true, 3, 2, 500, 1_099L));
        assertFalse(policy.shouldThrottle(1_900_000L, true, 3, 2, 500, 1_100L));
    }

    @Test
    public void disablingOrRemovingTargetRestoresNativeBehavior() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, true, 3, 2, 500, 0L));
        assertFalse(policy.shouldThrottle(3_000_000L, false, 3, 2, 500, 100L));
        assertFalse(policy.shouldThrottle(30_000_000L, true, 0, 0, 500, 200L));
        assertFalse(policy.shouldThrottle(1_000_000L, true, 3, 2, 500, 300L));
    }

    @Test
    public void zeroStabilityResumesImmediatelyAtResumeThreshold() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, true, 3, 2, 0, 0L));
        assertFalse(policy.shouldThrottle(2_000_000L, true, 3, 2, 0, 10L));
    }
}
