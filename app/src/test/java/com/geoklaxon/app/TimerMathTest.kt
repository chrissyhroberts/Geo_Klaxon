package com.geoklaxon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerMathTest {
    @Test
    fun activeDeadlineWinsOverStaleRuntimeRemaining() {
        val now=1_000_000L
        val timer=AlarmPreset(
            type=TriggerType.TIMER,
            mode=AlarmMode.ONE_SHOT,
            timerSeconds=5,
            timerStartedAt=now-2_000L,
            timerEndAtMillis=now+90_000L,
            timerRemainingSeconds=3_300
        )

        assertEquals(now+90_000L,TimerMath.endAtMillis(timer,now))
        assertEquals(90,TimerMath.remainingSeconds(timer,now))
    }

    @Test
    fun savedDurationDoesNotBecomeTheRuntimeRemainder() {
        val now=1_000_000L
        val timer=AlarmPreset(
            type=TriggerType.TIMER,
            mode=AlarmMode.ONE_SHOT,
            timerSeconds=5,
            timerStartedAt=now,
            timerRemainingSeconds=210
        )

        assertEquals(5,TimerMath.durationSeconds(timer))
        assertTrue(TimerMath.remainingSeconds(timer,now)<=5)
    }

    @Test
    fun pausedTimerUsesPausedRemainder() {
        val timer=AlarmPreset(
            type=TriggerType.TIMER,
            mode=AlarmMode.ONE_SHOT,
            timerSeconds=300,
            timerPaused=true,
            timerRemainingSeconds=42
        )

        assertEquals(42,TimerMath.remainingSeconds(timer,9_999_999L))
        assertEquals(9_999_999L+42_000L,TimerMath.endAtMillis(timer,9_999_999L))
    }

    @Test
    fun extensionChangesOnlyTheActiveDeadline() {
        val now=1_000_000L
        val timer=AlarmPreset(
            type=TriggerType.TIMER,
            mode=AlarmMode.ONE_SHOT,
            enabled=true,
            timerSeconds=5,
            timerEndAtMillis=now+10_000L
        )

        val extended=TimerMath.extend(timer,now)!!
        assertEquals(5,timer.timerSeconds)
        assertEquals(now+70_000L,extended.timerEndAtMillis)
        assertEquals(70,TimerMath.remainingSeconds(extended,now))
    }
}
