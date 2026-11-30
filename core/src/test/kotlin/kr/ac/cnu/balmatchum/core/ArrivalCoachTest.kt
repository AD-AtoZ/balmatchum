package kr.ac.cnu.balmatchum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalCoachTest {

    private val route = Route(listOf(at(0.0, 0.0), at(0.0, 300.0))) // 북쪽으로 300m

    /** 1초마다 [speed]로 북쪽으로 걷는 표본을 [seconds]개 만든다. */
    private fun walk(startSec: Int, seconds: Int, startNorthM: Double, speed: Double): List<LocationSample> =
        (0 until seconds).map { i ->
            LocationSample(
                timeMillis = (startSec + i) * 1_000L,
                point = at(0.0, startNorthM + speed * i),
                speedMps = speed,
            )
        }

    @Test
    fun relaxedWalkStaysRelaxedAndArrives() {
        // 300m, 목표 6분 뒤. 기본 보통 걸음(1.3m/s)으로 231초라 여유가 충분하다.
        val coach = ArrivalCoach(route, deadlineMillis = 360_000)
        val updates = walk(0, 220, 0.0, 1.4).map(coach::update)
        assertTrue(updates.first().stateChanged)
        assertTrue(updates.all { it.state == ArrivalState.RELAXED })
        assertEquals(1, updates.count { it.stateChanged })
        assertTrue(updates.last().arrived)
    }

    @Test
    fun dawdlingTurnsIntoRunAfterHoldTime() {
        // 목표 200초 뒤, 300m. 빠른 걸음(1.7m/s)이면 176초라 처음엔 "서두르면 맞춤".
        // 0.9m/s로 느릿느릿 걸으면 약 50초 뒤부터 빠른 걸음으로도 못 맞춰 "뛰어야 맞춤"이 된다.
        val coach = ArrivalCoach(route, deadlineMillis = 200_000)
        val updates = walk(0, 80, 0.0, 0.9).map(coach::update)
        assertEquals(ArrivalState.HURRY, updates.first().state)

        val firstRunObserved = updates.indexOfFirst { it.observedState == ArrivalState.RUN }
        val firstRunConfirmed = updates.indexOfFirst { it.state == ArrivalState.RUN }
        assertTrue(firstRunObserved in 45..55)
        assertEquals(firstRunObserved + 5, firstRunConfirmed) // 5초 유지 뒤 확정
        assertTrue(updates[firstRunConfirmed].stateChanged)
    }

    @Test
    fun personalSpeedsChangeTheVerdict() {
        // 같은 길, 같은 목표 시각이라도 걸음이 빠른 사람은 "여유 있음".
        val fast = PersonalSpeeds(walkMps = 1.8, briskMps = 2.2, runMps = 3.2)
        val slowCoach = ArrivalCoach(route, deadlineMillis = 200_000)
        val fastCoach = ArrivalCoach(route, deadlineMillis = 200_000, speeds = fast)
        val sample = LocationSample(0, at(0.0, 0.0), speedMps = 0.0)
        assertEquals(ArrivalState.HURRY, slowCoach.update(sample).state)
        assertEquals(ArrivalState.RELAXED, fastCoach.update(sample).state)
    }

    @Test
    fun showsWalkSpeedBeforeMoving() {
        val coach = ArrivalCoach(route, deadlineMillis = 600_000, speeds = PersonalSpeeds(1.1, 1.5, 2.4))
        val u = coach.update(LocationSample(0, at(0.0, 0.0), speedMps = 0.0))
        assertEquals(1.1, u.movingSpeedMps, 1e-9)
    }

    @Test
    fun derivesSpeedWhenPlatformGivesNone() {
        val coach = ArrivalCoach(route, deadlineMillis = 600_000)
        coach.update(LocationSample(0, at(0.0, 0.0)))
        val u = coach.update(LocationSample(10_000, at(0.0, 15.0)))
        assertEquals(1.5, u.movingSpeedMps, 0.01)
    }

    @Test
    fun waitingAtCrossingDoesNotChangeMovingSpeed() {
        val coach = ArrivalCoach(route, deadlineMillis = 600_000)
        walk(0, 20, 0.0, 1.4).forEach { coach.update(it) }
        val waiting = (20 until 80).map { t ->
            coach.update(LocationSample(t * 1_000L, at(0.0, 28.0), speedMps = 0.0))
        }
        assertEquals(1.4, waiting.last().movingSpeedMps, 1e-9)
        assertFalse(waiting.last().offRoute)
    }

    @Test
    fun standingStillWarnsEarlyOnlyWhenPaceCheckIsOn() {
        // 300m, 목표 400초. 100m를 걸은 뒤(약 71초) 그 자리에 서 있는다.
        // 보통 걸음 기준으로는 남은 200m에 154초 + 여유 30초면 되니, 서 있어도 한참 "여유 있음"이다.
        // 지금 페이스(최근 8초, 멈춤 포함)를 보면 서 있는 순간 늦는다고 보고 곧 "서두르면 맞춤"이 된다.
        fun run(config: CoachConfig): List<CoachUpdate> {
            val coach = ArrivalCoach(route, deadlineMillis = 400_000, config = config)
            val moving = walk(0, 72, 0.0, 1.4).map(coach::update)
            val standing = (72 until 140).map { s -> coach.update(LocationSample(s * 1_000L, at(0.0, 1.4 * 71), speedMps = 0.0)) }
            return moving + standing
        }
        val off = run(CoachConfig())
        assertTrue(off.all { it.state == ArrivalState.RELAXED })

        val on = run(CoachConfig(currentPaceWindowMillis = 8_000))
        assertTrue(on.take(72).all { it.state == ArrivalState.RELAXED }) // 걷는 동안은 여유
        val hurryAt = on.indexOfFirst { it.state == ArrivalState.HURRY }
        assertTrue("서두르면 맞춤 확정: ${hurryAt}초", hurryAt in 72..90) // 서고 나서 페이스가 떨어지고 5초 유지 뒤
    }
}
