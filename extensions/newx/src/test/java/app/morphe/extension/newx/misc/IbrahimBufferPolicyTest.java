package app.morphe.extension.newx.misc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class IbrahimBufferPolicyTest {
    @Test
    public void stopsAtForwardBufferTargetAndResumesAtLowerThreshold() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertFalse(policy.shouldThrottle(2_900_000L, 3.0d, 2.0d));
        assertTrue(policy.shouldThrottle(3_000_000L, 3.0d, 2.0d));
        assertTrue(policy.shouldThrottle(2_100_000L, 3.0d, 2.0d));
        assertFalse(policy.shouldThrottle(2_000_000L, 3.0d, 2.0d));
        assertFalse(policy.shouldThrottle(2_500_000L, 3.0d, 2.0d));
        assertTrue(policy.shouldThrottle(3_000_000L, 3.0d, 2.0d));
    }

    @Test
    public void targetOfZeroRestoresNativeLoadControl() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, 3.0d, 2.0d));
        assertFalse(policy.shouldThrottle(10_000_000L, 0.0d, 0.0d));
        assertFalse(policy.shouldThrottle(1_000_000L, 3.0d, 2.0d));
    }

    @Test
    public void resumeThresholdCannotReachOrExceedTarget() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(5_000_000L, 5.0d, 40.0d));
        assertFalse(policy.shouldThrottle(4_950_000L, 5.0d, 40.0d));
    }

    @Test
    public void speedTwoAddsOneSecondToBothSavedThresholds() {
        assertEquals(4.0d, IbrahimBufferPolicy.effectiveSeconds(3, 2.0f), 0.0001d);
        assertEquals(3.0d, IbrahimBufferPolicy.effectiveSeconds(2, 2.0f), 0.0001d);
    }

    @Test
    public void fractionalPlaybackSpeedAddsFractionalSeconds() {
        assertEquals(3.5d, IbrahimBufferPolicy.effectiveSeconds(3, 1.5f), 0.0001d);
        assertEquals(2.5d, IbrahimBufferPolicy.effectiveSeconds(2, 1.5f), 0.0001d);
    }

    @Test
    public void returningToOneXRestoresUnmodifiedBaselineWithoutAccumulation() {
        assertEquals(4.0d, IbrahimBufferPolicy.effectiveSeconds(3, 2.0f), 0.0001d);
        assertEquals(3.0d, IbrahimBufferPolicy.effectiveSeconds(3, 1.0f), 0.0001d);
        assertEquals(2.0d, IbrahimBufferPolicy.effectiveSeconds(2, 1.0f), 0.0001d);
        assertEquals(4.0d, IbrahimBufferPolicy.effectiveSeconds(3, 2.0f), 0.0001d);
    }

    @Test
    public void lowerSpeedReversesTheSpeedAdjustment() {
        assertEquals(2.5d, IbrahimBufferPolicy.effectiveSeconds(3, 0.5f), 0.0001d);
        assertEquals(1.5d, IbrahimBufferPolicy.effectiveSeconds(2, 0.5f), 0.0001d);
    }

    @Test
    public void fractionalThresholdsAreAppliedByTheHysteresisPolicy() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertFalse(policy.shouldThrottle(3_499_000L, 3.5d, 2.5d));
        assertTrue(policy.shouldThrottle(3_500_000L, 3.5d, 2.5d));
        assertTrue(policy.shouldThrottle(2_600_000L, 3.5d, 2.5d));
        assertFalse(policy.shouldThrottle(2_500_000L, 3.5d, 2.5d));
    }

    @Test
    public void eachPlayerPolicyCanBeResetWhenMediaChanges() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, 3.0d, 2.0d));
        policy.reset();
        assertFalse(policy.shouldThrottle(2_500_000L, 3.0d, 2.0d));
    }
}
