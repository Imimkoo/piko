package app.morphe.extension.newx.misc;

import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class IbrahimBufferPolicyTest {
    @Test public void defaultModeStopsAtThreeAndResumesAtTwo() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        assertFalse(policy.shouldThrottle(2_900_000L, 3, 2));
        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2));
        assertTrue(policy.shouldThrottle(2_100_000L, 3, 2));
        assertFalse(policy.shouldThrottle(2_000_000L, 3, 2));
    }

    @Test public void tapBoostStopsAtFourAndResumesAtThree() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        assertFalse(policy.shouldThrottle(3_900_000L, 4, 3));
        assertTrue(policy.shouldThrottle(4_000_000L, 4, 3));
        assertTrue(policy.shouldThrottle(3_100_000L, 4, 3));
        assertFalse(policy.shouldThrottle(3_000_000L, 4, 3));
    }

    @Test public void eachToggleIsAResetNotAnAccumulatingIncrease() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2));
        policy.reset();
        assertFalse(policy.shouldThrottle(3_000_000L, 4, 3));
        assertTrue(policy.shouldThrottle(4_000_000L, 4, 3));
        policy.reset();
        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2));
    }

    @Test public void customPairUsesSameHysteresis() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        assertFalse(policy.shouldThrottle(7_000_000L, 8, 5));
        assertTrue(policy.shouldThrottle(8_000_000L, 8, 5));
        assertTrue(policy.shouldThrottle(5_100_000L, 8, 5));
        assertFalse(policy.shouldThrottle(5_000_000L, 8, 5));
    }

    @Test public void nonPositiveForwardTargetRestoresNativeLoading() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        assertTrue(policy.shouldThrottle(3_000_000L, 3, 2));
        assertFalse(policy.shouldThrottle(30_000_000L, 0, 0));
    }
    @Test public void equalThresholdDoesNotFlipAtTheBoundary() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        assertTrue(policy.shouldThrottle(5_000_000L, 5, 5));
        assertTrue(policy.shouldThrottle(5_000_000L, 5, 5));
        assertFalse(policy.shouldThrottle(4_999_000L, 5, 5));
    }

    @Test public void lowerAndUpperLimitsAreClampedToTenSeconds() {
        IbrahimBufferPolicy policy = new IbrahimBufferPolicy();
        assertFalse(policy.shouldThrottle(9_999_000L, 11, 10));
        assertTrue(policy.shouldThrottle(10_000_000L, 11, 10));
        policy.reset();
        assertTrue(policy.shouldThrottle(10_000_000L, 10, 12));
        assertTrue(policy.shouldThrottle(10_000_000L, 10, 12));
        assertFalse(policy.shouldThrottle(9_999_000L, 10, 12));
    }
}
