package kr.ac.cnu.balmatchum.core

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 실내 시연에서 출발점부터 도착점까지 걸어갈 길. 지도 좌표(forward, lateral, m)의 꺾은선이다.
 *
 * 도착점이 복도를 따라 곧게 있지 않아도(예: 복도 끝에서 왼쪽으로 꺾은 곳) 이 길을 따라 간 거리로 진행과 남은 거리를 잰다.
 * 휴대폰은 지금 위치를 이 길에 투영한 "길 따라 간 거리"를 워치로 보내고, 워치는 길이가 [length]인 직선 경로로 받아
 * 남은 거리를 계산한다.
 */
class WalkPath(val points: List<Pair<Double, Double>>) {

    init {
        require(points.size >= 2) { "길에는 점이 두 개 이상 있어야 한다" }
    }

    private val cumulative = DoubleArray(points.size).also { c ->
        for (i in 1 until points.size) {
            c[i] = c[i - 1] + hypot(points[i].first - points[i - 1].first, points[i].second - points[i - 1].second)
        }
    }

    /** 길 전체 길이(m). */
    val length: Double get() = cumulative.last()

    /** 길 위의 한 자리. [along]은 출발점에서 길 따라 간 거리, [offset]은 길에서 떨어진 거리(m). */
    data class Projection(val along: Double, val offset: Double)

    /**
     * 지도 위치를 길에 투영한다. [hintAlong](직전 진행 거리)이 있으면 그 근처 구간을 우선한다.
     * 꺾인 길에서 옆 구간으로 잘못 건너뛰지 않게 하려는 것이다.
     */
    fun project(forward: Double, lateral: Double, hintAlong: Double? = null): Projection {
        var best: Projection? = null
        var bestNear: Projection? = null
        var bestNearScore = Double.MAX_VALUE
        for (i in 0 until points.size - 1) {
            val c = projectOnSegment(i, forward, lateral)
            if (best == null || c.offset < best.offset) best = c
            if (hintAlong != null && cumulative[i + 1] >= hintAlong - HINT_BEHIND_M && cumulative[i] <= hintAlong + HINT_AHEAD_M) {
                val score = c.offset + HINT_WEIGHT * abs(c.along - hintAlong)
                if (score < bestNearScore) {
                    bestNear = c
                    bestNearScore = score
                }
            }
        }
        return if (bestNear != null && bestNear.offset <= best!!.offset + HINT_SLACK_M) bestNear else best!!
    }

    /** 길 따라 [along]만큼 간 자리. */
    fun pointAt(along: Double): Pair<Double, Double> {
        val a = along.coerceIn(0.0, length)
        var i = 0
        while (i < points.size - 2 && cumulative[i + 1] < a) i++
        val seg = cumulative[i + 1] - cumulative[i]
        val t = if (seg <= 0) 0.0 else (a - cumulative[i]) / seg
        return Pair(
            points[i].first + (points[i + 1].first - points[i].first) * t,
            points[i].second + (points[i + 1].second - points[i].second) * t,
        )
    }

    private fun projectOnSegment(i: Int, f: Double, l: Double): Projection {
        val (af, al) = points[i]
        val (bf, bl) = points[i + 1]
        val df = bf - af
        val dl = bl - al
        val len2 = df * df + dl * dl
        val t = if (len2 == 0.0) 0.0 else (((f - af) * df + (l - al) * dl) / len2).coerceIn(0.0, 1.0)
        val offset = hypot(f - (af + t * df), l - (al + t * dl))
        return Projection(cumulative[i] + t * sqrt(len2), offset)
    }

    companion object {
        private const val HINT_BEHIND_M = 3.0
        private const val HINT_AHEAD_M = 15.0
        private const val HINT_SLACK_M = 1.5
        private const val HINT_WEIGHT = 0.2

        /** 벽에서 이보다 가까운 칸은 지나가는 값을 더 쳐서, 길이 복도 가운데 쪽으로 나게 한다. */
        private const val NEAR_WALL_M = 0.5
        private const val NEAR_WALL_COST = 2.0

        /** 꺾은선을 줄일 때 원래 칸 경로에서 이만큼(m)까지 벗어나도 된다. */
        private const val SIMPLIFY_M = 0.25

        /**
         * [map]의 걸을 수 있는 칸만 지나 [start]에서 [goal]까지 가는 가장 짧은 길(벽 가까이는 피함).
         * 두 점은 3m 안의 가장 가까운 걸을 수 있는 칸으로 맞춘다. 길이 없으면 null.
         */
        fun find(map: WallMap, start: Pair<Double, Double>, goal: Pair<Double, Double>): WalkPath? {
            val s = map.nearestWalkable(start.first, start.second, 3.0) ?: return null
            val g = map.nearestWalkable(goal.first, goal.second, 3.0) ?: return null
            val nf = map.forwardCells
            val nl = map.lateralCells
            fun cellOf(p: Pair<Double, Double>): Int {
                val fi = floor((p.first - map.forwardMin) / map.cellM).toInt().coerceIn(0, nf - 1)
                val li = floor((p.second - map.lateralMin) / map.cellM).toInt().coerceIn(0, nl - 1)
                return li * nf + fi
            }
            val from = cellOf(s)
            val to = cellOf(g)
            val dist = DoubleArray(nf * nl) { Double.POSITIVE_INFINITY }
            val prev = IntArray(nf * nl) { -1 }
            val queue = PriorityQueue<Long>()
            // 우선순위 큐에 (거리, 칸)을 long 하나로 넣는다: 거리(mm)를 위 비트, 칸 번호를 아래 비트에.
            fun push(cell: Int, d: Double) = queue.add(((d * 1000).toLong() shl 22) or cell.toLong())
            dist[from] = 0.0
            push(from, 0.0)
            val nearCells = (NEAR_WALL_M / map.cellM).toInt()
            while (queue.isNotEmpty()) {
                val top = queue.poll()
                val cell = (top and 0x3FFFFF).toInt()
                val d = (top ushr 22) / 1000.0
                if (d > dist[cell] + 1e-6) continue
                if (cell == to) break
                val fi = cell % nf
                val li = cell / nf
                for (dl in -1..1) for (df in -1..1) {
                    if (dl == 0 && df == 0) continue
                    val f2 = fi + df
                    val l2 = li + dl
                    if (f2 < 0 || f2 >= nf || l2 < 0 || l2 >= nl || !map.cellWalkable(f2, l2)) continue
                    val step = if (dl != 0 && df != 0) 1.41421356 else 1.0
                    val near = if (map.cellDistance(f2, l2) < nearCells) NEAR_WALL_COST else 1.0
                    val nd = d + step * map.cellM * near
                    val n = l2 * nf + f2
                    if (nd < dist[n]) {
                        dist[n] = nd
                        prev[n] = cell
                        push(n, nd)
                    }
                }
            }
            if (dist[to].isInfinite()) return null
            val cells = ArrayList<Pair<Double, Double>>()
            var c = to
            while (c != -1) {
                cells += Pair(map.forwardMin + (c % nf + 0.5) * map.cellM, map.lateralMin + (c / nf + 0.5) * map.cellM)
                c = prev[c]
            }
            cells.reverse()
            // 끝점은 고른 자리 그대로(칸 가운데가 아니라)
            cells[0] = s
            cells[cells.size - 1] = g
            val simple = simplify(cells, SIMPLIFY_M)
            return if (simple.size >= 2) WalkPath(simple) else WalkPath(listOf(s, g))
        }

        /** 더글러스-포이커: 원래 점들에서 [tolerance] 넘게 벗어나지 않는 범위에서 꼭짓점을 줄인다. */
        internal fun simplify(pts: List<Pair<Double, Double>>, tolerance: Double): List<Pair<Double, Double>> {
            if (pts.size <= 2) return pts
            val keep = BooleanArray(pts.size)
            keep[0] = true
            keep[pts.size - 1] = true
            val stack = ArrayDeque<Pair<Int, Int>>()
            stack.addLast(0 to pts.size - 1)
            while (stack.isNotEmpty()) {
                val (a, b) = stack.removeLast()
                var worst = -1.0
                var at = -1
                for (i in a + 1 until b) {
                    val d = segmentDistance(pts[i], pts[a], pts[b])
                    if (d > worst) {
                        worst = d
                        at = i
                    }
                }
                if (worst > tolerance && at > 0) {
                    keep[at] = true
                    stack.addLast(a to at)
                    stack.addLast(at to b)
                }
            }
            return pts.filterIndexed { i, _ -> keep[i] }
        }

        private fun segmentDistance(p: Pair<Double, Double>, a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
            val df = b.first - a.first
            val dl = b.second - a.second
            val len2 = df * df + dl * dl
            val t = if (len2 == 0.0) 0.0 else (((p.first - a.first) * df + (p.second - a.second) * dl) / len2).coerceIn(0.0, 1.0)
            return hypot(p.first - (a.first + t * df), p.second - (a.second + t * dl))
        }
    }
}
