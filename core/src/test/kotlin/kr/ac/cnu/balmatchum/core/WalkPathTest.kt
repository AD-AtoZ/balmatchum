package kr.ac.cnu.balmatchum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** 실제 w5 지도(휴대폰 앱에 넣은 파일)에서 길 찾기·길 투영을 시험한다. */
class WalkPathTest {

    companion object {
        private lateinit var map: WallMap

        @BeforeClass
        @JvmStatic
        fun load() {
            map = WallMap.parse(File("../mobile/src/main/assets/w5_wallmap.bin").readBytes())
        }
    }

    @Test
    fun straightDemoRouteIsAboutFiftyFiveMeters() {
        val path = WalkPath.find(map, 0.0 to 0.0, 55.0 to 0.0)
        assertNotNull(path)
        path!!
        println("기본 경로 길이 %.2fm, 꼭짓점 %d개".format(path.length, path.points.size))
        assertTrue("길이 ${path.length}", abs(path.length - 55.0) < 1.5)
    }

    @Test
    fun reachesTheRampAfterTheLeftTurnAtTheEnd() {
        // 복도 끝(약 95m)에서 왼쪽으로 꺾어 경사로 쪽으로 간 자리
        val goal = 95.8 to -5.5
        assertTrue(map.isWalkable(goal.first, goal.second))
        val path = WalkPath.find(map, 0.0 to 0.0, goal)
        assertNotNull(path)
        path!!
        println("왼쪽 경사로까지 길이 %.2fm: %s".format(path.length, path.points.joinToString { "(%.1f, %.1f)".format(it.first, it.second) }))
        assertTrue(path.length > 95.0 && path.length < 104.0)
        // 꺾인 뒤 구간이 왼쪽(lateral 음수)으로 간다
        assertTrue(path.points.last().second < -4.0)
        // 길 위 모든 꼭짓점은 걸을 수 있는 곳
        assertTrue(path.points.all { map.isWalkable(it.first, it.second) })
    }

    @Test
    fun projectionAdvancesSmoothlyAlongABentPath() {
        val path = WalkPath.find(map, 0.0 to 0.0, 95.8 to -5.5)!!
        var hint: Double? = null
        var last = -1.0
        var a = 0.0
        while (a <= path.length) {
            val (f, l) = path.pointAt(a)
            val p = path.project(f + 0.2, l - 0.2, hint) // 길에서 살짝 벗어나 걸어도
            assertTrue("앞으로 가야 함: ${p.along} < $last", p.along >= last - 0.3)
            assertTrue(abs(p.along - a) < 0.6)
            last = p.along
            hint = p.along
            a += 0.5
        }
        assertEquals(path.length, path.project(95.8, -5.5, hint).along, 0.6)
    }

    @Test
    fun noPathOutsideTheScan() {
        assertEquals(null, WalkPath.find(map, 0.0 to 0.0, 20.0 to 12.0))
    }
}
