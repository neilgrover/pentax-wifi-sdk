package pentax.wifi;

import static org.junit.Assert.*;

import org.junit.Test;

public class IntervalPlanTest {
    private IntervalPlan plan() {
        return new IntervalPlan(new IntervalPlan.Config(1000, 2000, 3), 100);
    }

    @Test
    public void gapStartsAfterCaptureCompletion() {
        IntervalPlan p = plan();
        assertFalse(p.begin(1099));
        assertTrue(p.begin(1100));
        assertFalse(p.begin(1101));
        p.confirmed(6800);
        assertFalse(p.begin(8799));
        assertTrue(p.begin(8800));
        p.confirmed(9000);
        assertTrue(p.begin(11000));
        p.confirmed(16000);
        assertTrue(p.finished());
        assertEquals(3, p.completed());
    }

    @Test
    public void stopDuringExposureWaitsAndNeverStartsAnother() {
        IntervalPlan p = plan();
        assertTrue(p.begin(1100));
        p.stop();
        assertFalse(p.finished());
        assertFalse(p.begin(5000));
        p.confirmed(1500);
        assertTrue(p.finished());
        assertEquals(1, p.completed());
        assertFalse(p.ready(9000));
    }

    @Test
    public void zeroGapAllowsBackToBackLongExposures() {
        IntervalPlan p = new IntervalPlan(new IntervalPlan.Config(0, 0, 2), 100);
        assertTrue(p.begin(100));
        assertFalse(p.begin(5000));
        p.confirmed(5100);
        assertTrue(p.begin(5100));
        p.confirmed(10100);
        assertTrue(p.finished());
        assertEquals(2, p.completed());
    }

    @Test
    public void failureAndWaitingStopDoNotAddShots() {
        IntervalPlan p = plan();
        p.stop();
        assertTrue(p.finished());
        assertEquals(0, p.completed());
        IntervalPlan failed = plan();
        failed.begin(1100);
        failed.fail("rejected");
        assertEquals(0, failed.completed());
        assertTrue(failed.finished());
        assertFalse(failed.begin(5000));
    }

    @Test
    public void zeroGapWaitsForLongExposureAndCameraRecovery() {
        IntervalPlan p = new IntervalPlan(new IntervalPlan.Config(0, 0, 2), 0);
        assertTrue(p.begin(0));
        p.confirmed(400, IntervalPlan.exposureMillis("25.10"), 400);
        assertFalse(p.ready(2999));
        assertTrue(p.ready(3000));
        assertEquals(500, IntervalPlan.delayAfterConfirmation(0, 2500, 3000));
        assertEquals(2000, IntervalPlan.delayAfterConfirmation(2000, 2500, 3000));
        assertEquals(
                0,
                IntervalPlan.delayAfterConfirmation(0, IntervalPlan.exposureMillis("1.160"), 50));
    }

    @Test
    public void invalidOrUnboundedSequencesRejected() {
        assertThrows(IllegalArgumentException.class, () -> new IntervalPlan.Config(0, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new IntervalPlan.Config(0, 1000, 0));
        assertThrows(IllegalArgumentException.class, () -> new IntervalPlan.Config(0, 86400000, 3));
    }
}
