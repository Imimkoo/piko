package app.morphe.extension.newx.misc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class IbrahimBufferPolicyTest {
    @Test
    public void stopsAtForwardBufferTargetAndResumesAtResumeThreshold() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertFalse(policy.shouldThrottle(2_900_000L, 3, 2));
        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2));
        assertTrue(policy.shouldThrottle(2_100_000L, 3, 2));
        assertFalse(policy.shouldThrottle(2_000_000L, 3, 2));
        assertFalse(policy.shouldThrottle(1_900_000L, 3, 2));
    }

    @Test
    public void doublespeedAddsOneSecondToBothThresholds() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertEquals(4d, IbrahimBufferPolicy.effectiveSeconds(3, 2f), 0.001d);
        assertEquals(3d, IbrahimBufferPolicy.effectiveSeconds(2, 2f), 0.001d);
        assertFalse(policy.shouldThrottle(3_900_000L, 3, 2, 2f));
        assertTrue(policy.shouldThrottle(4_000_000L, 3, 2, 2f));
        assertTrue(policy.shouldThrottle(3_100_000L, 3, 2, 2f));
        assertFalse(policy.shouldThrottle(3_000_000L, 3, 2, 2f));
    }

    @Test
    public void fractionalPlaybackSpeedAddsFractionalBufferAndOneXRestoresBase() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertEquals(3.5d, IbrahimBufferPolicy.effectiveSeconds(3, 1.5f), 0.001d);
        assertEquals(3d, IbrahimBufferPolicy.effectiveSeconds(3, 1f), 0.001d);
        assertEquals(1d, IbrahimBufferPolicy.effectiveSeconds(0, 2f), 0.001d);
        assertEquals(2d, IbrahimBufferPolicy.effectiveSeconds(2, 1f), 0.001d);
        assertFalse(policy.shouldThrottle(3_500_000L, 3, 2, 2f));
        assertTrue(policy.shouldThrottle(3_500_000L, 3, 2, 1f));
    }

    @Test
    public void changingSpeedResetsOldThresholdState() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2, 1f));
        assertFalse(policy.shouldThrottle(3_500_000L, 3, 2, 2f));
        assertTrue(policy.shouldThrottle(4_000_000L, 3, 2, 2f));
        assertTrue(policy.shouldThrottle(3_500_000L, 3, 2, 1f));
    }

    @Test
    public void targetZeroRestoresNativeLoadControl() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2));
        assertFalse(policy.shouldThrottle(30_000_000L, 0, 0));
        assertFalse(policy.shouldThrottle(1_000_000L, 3, 2));
    }

    @Test
    public void eachPlayerPolicyCanBeResetWhenPeriodChanges() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();

        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2));
        policy.reset();
        assertFalse(policy.shouldThrottle(1_000_000L, 3, 2));
    }
}
