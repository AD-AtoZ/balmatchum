package kr.ac.cnu.balmatchum

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kr.ac.cnu.balmatchum.core.WallMap
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.atomic.AtomicReference
import kr.ac.cnu.balmatchum.core.WalkPath
import kr.ac.cnu.balmatchum.core.IndoorSetup
import kr.ac.cnu.balmatchum.core.IndoorPose
import kr.ac.cnu.balmatchum.core.IndoorDemo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import java.util.Locale

/** 지금 켜져 있는 카메라 추적. 앱이 뒤로 가거나 돌아올 때 MainActivity가 멈추고 다시 켠다. */
object IndoorTracking {
    @Volatile
    var active: IndoorTracker? = null
}

/**
 * 실내 시연 화면. 휴대폰 카메라로 본 주변을 w5 복도 스캔 지도와 비교해 위치를 찾고, 워치로 보낸다.
 *
 * 쓰는 순서
 * 1. 출발점(기본: 시연 출발선, 미니맵 초록 선)에 서서 휴대폰으로 복도 앞쪽을 비추고 "출발점에서 시작"을 누른다
 * 2. 그때부터 카메라 이동량으로 위치를 따라가며 1초마다 스캔 지도와 비교해 바로잡고, 워치로 위치를 보낸다
 * 3. 워치에서 "실내 시연 · 카메라"를 눌러 출발한다
 *
 * 출발점은 "시작점 바꾸기", 도착점은 "도착점 바꾸기"로 지도 전체에서 고른다(두 손가락으로 확대·이동). 도착점은 복도 끝에서
 * 꺾은 곳처럼 걸을 수 있는 곳 어디든 되고, 지도에서 찾은 길을 따라 간 거리로 진행·남은 거리를 잰다([WalkPath]). 목표 시간은 기본이 거리로 자동 계산이고
 * ±5초 버튼으로 바꾼다. 도착점까지 거리와 목표 시간은 바뀔 때마다 워치로 보낸다([IndoorSetup]).
 * 한 바퀴 돌며 찾기는 실험 기능으로 남겨 둔다.
 */
/** 미니맵에서 무엇을 고르는 중인지. */
private enum class Pick { NONE, START, GOAL }

@Composable
fun IndoorTrackingScreen(modifier: Modifier = Modifier, onClose: () -> Unit) {
    val context = LocalContext.current
    val activity = context as Activity
    val watchLink = remember { WatchLink(context) }
    val wallMap = remember {
        runCatching { WallMap.parse(context.assets.open(WALL_MAP).use { it.readBytes() }) }.getOrNull()
    }

    var hasCamera by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var error by remember { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf(TrackerUpdate(tracking = false, pose = null, canAlign = false)) }
    var watches by remember { mutableStateOf(0) }
    var refineOn by remember { mutableStateOf(true) }
    /** 출발점(지도 좌표 forward, lateral). */
    var start by remember { mutableStateOf(0.0 to 0.0) }
    /** 도착점(지도 좌표). 기본은 시연 도착선(앞으로 55m, 중심선). 복도 끝에서 꺾은 곳 등 걸을 수 있는 곳 어디든 된다. */
    var goal by remember { mutableStateOf(IndoorDemo.ROUTE_LENGTH_M to 0.0) }
    /** 출발점 → 도착점 걸어갈 길. 지도에서 찾는다(걸을 수 있는 곳만 지나는 가장 짧은 길). */
    var path by remember { mutableStateOf<WalkPath?>(null) }
    var pathSearching by remember { mutableStateOf(false) }
    /** 그리기 스레드(위치 전송)에서 읽는 길과 직전 진행 거리. */
    val pathRef = remember { AtomicReference<WalkPath?>(null) }
    val lastAlongRef = remember { AtomicReference<Double?>(null) }
    /** 지금 위치를 길에 투영한 것(길 따라 간 거리, 길에서 떨어진 거리). */
    var progress by remember { mutableStateOf<WalkPath.Projection?>(null) }
    /** 직접 정한 목표 시간(초). null 이면 거리로 자동 계산. */
    var customTargetSec by remember { mutableStateOf<Int?>(null) }
    var picking by remember { mutableStateOf(Pick.NONE) }
    var pickMessage by remember { mutableStateOf<String?>(null) }
    var setupSentTo by remember { mutableStateOf<Int?>(null) }
    /** 마지막으로 알던 위치. 뛰다가 카메라 추적이 잠깐 끊겨도 미니맵에 회색으로 남긴다. */
    var lastPose by remember { mutableStateOf<IndoorPose?>(null) }

    val tracker = remember {
        var lastShownAt = 0L
        var lastSentAt = 0L
        IndoorTracker(activity, wallMap) { update ->
            // 화면을 그리는 스레드에서 1초에 수십 번 불린다. 화면 갱신과 워치 전송은 간격을 두고 한다.
            val now = System.currentTimeMillis()
            val current = update.pose
            // 지금 위치를 길에 투영한다(길 따라 간 거리). 꺾인 길에서 옆 구간으로 건너뛰지 않게 직전 값을 힌트로 쓴다.
            val walkPath = pathRef.get()
            val proj = if (current != null && update.step == LocateStep.LOCATED && walkPath != null) {
                walkPath.project(current.forwardM, current.lateralM, lastAlongRef.get()).also { lastAlongRef.set(it.along) }
            } else {
                null
            }
            if (now - lastShownAt >= SHOW_INTERVAL_MILLIS) {
                lastShownAt = now
                state = update
                if (current != null && update.step == LocateStep.LOCATED) lastPose = current
                progress = proj
                watches = watchLink.poseWatchCount
            }
            if (current != null && update.step == LocateStep.LOCATED && now - lastSentAt >= SEND_INTERVAL_MILLIS) {
                lastSentAt = now
                // 워치는 "길 따라 간 거리"로 남은 거리를 계산한다(워치 쪽 경로 = 길이가 같은 직선).
                watchLink.sendIndoorPose(
                    if (proj != null) {
                        current.copy(forwardM = proj.along, lateralM = proj.offset)
                    } else {
                        current.copy(forwardM = current.forwardM - update.startF)
                    },
                )
            }
        }
    }

    // 출발점·도착점·목표 시간 → 워치로 보낼 설정. 출발한 뒤에는 실제 출발점을 쓴다.
    val located = state.step == LocateStep.LOCATED
    val pathStart = if (located) state.startF to state.startL else start
    // 출발점이나 도착점이 바뀌면 길을 다시 찾는다(지도 전체를 훑어 0.1~0.5초 걸릴 수 있어 별도 스레드에서).
    LaunchedEffect(pathStart, goal, wallMap) {
        val map = wallMap ?: return@LaunchedEffect
        pathSearching = true
        val found = withContext(Dispatchers.Default) { WalkPath.find(map, pathStart, goal) }
        path = found
        pathRef.set(found)
        lastAlongRef.set(null)
        pathSearching = false
    }
    val lengthM = path?.length ?: if (wallMap == null) goal.first - pathStart.first else 0.0
    val setup = if (lengthM >= IndoorSetup.MIN_LENGTH_M) {
        val target = (customTargetSec ?: IndoorDemo.targetSec(lengthM)).coerceIn(IndoorSetup.MIN_TARGET_SEC, IndoorSetup.MAX_TARGET_SEC)
        IndoorSetup(lengthM, target, path?.turns().orEmpty())
    } else {
        null
    }
    // 설정이 바뀔 때마다 워치로 보낸다. 워치 앱이 꺼져 있어도 받아 둔다.
    LaunchedEffect(setup?.encode()) {
        setupSentTo = null
        setup?.let { watchLink.sendIndoorSetup(it) { n -> setupSentTo = n } }
    }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
        if (!granted) error = "카메라 권한이 있어야 실내에서 위치를 추적할 수 있습니다"
    }
    LaunchedEffect(Unit) {
        if (!hasCamera) askCamera.launch(Manifest.permission.CAMERA)
    }

    // 카메라 권한을 받은 뒤에 추적을 시작하고, 화면을 떠나면 카메라를 놓아준다.
    DisposableEffect(hasCamera) {
        if (hasCamera) {
            error = tracker.resume()
            IndoorTracking.active = tracker
        }
        onDispose {
            IndoorTracking.active = null
            tracker.pause()
            tracker.close()
        }
    }

    // 글 줄 수를 고정한다. 글이 길어지면 가운데 카메라·미니맵 칸이 그만큼 줄어, 뛸 때 상태 글이 길어지며
    // 미니맵이 안 보이게 되는 일이 있었다(세로로 쌓인 화면에서 남는 높이만 카메라 칸에 준다).
    Column(modifier = modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("실내 시연 · 카메라로 위치 찾기", style = MaterialTheme.typography.titleLarge, maxLines = 1)
        if (!located) {
            Text(
                if (wallMap == null) {
                    "복도 지도를 읽지 못했습니다. 출발선에 서서 \"출발점에서 시작\"을 누르면 카메라 이동량만으로 따라갑니다."
                } else {
                    "미니맵 초록 점(출발점)에 서서 휴대폰을 세워 복도 앞쪽을 비추고 \"출발점에서 시작\". " +
                        "빨간 선이 도착점입니다. 노란 점이 벽 위에 줄지어 있으면 지도와 잘 맞는 것입니다."
                },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (hasCamera) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { viewContext -> GLSurfaceView(viewContext).also { tracker.attach(it) } },
                )
                if (wallMap != null) {
                    val shownStart = if (located && picking != Pick.START) pathStart else start
                    val choosing = picking != Pick.NONE
                    IndoorMiniMap(
                        map = wallMap,
                        pose = if (choosing) null else state.pose,
                        lastPose = if (choosing || !located) null else lastPose,
                        seenPoints = if (choosing) null else state.seenPoints,
                        trail = if (choosing) null else state.trail,
                        startF = shownStart.first,
                        startL = shownStart.second,
                        routeLengthM = goal.first - shownStart.first,
                        routePath = if (choosing) null else path?.points,
                        goal = goal,
                        pickLabel = when (picking) {
                            Pick.START -> "출발점으로 쓸 곳을 누르세요"
                            Pick.GOAL -> "도착점으로 쓸 곳을 누르세요"
                            Pick.NONE -> null
                        },
                        onPick = if (!choosing) null else { f, l ->
                            val spot = wallMap.nearestWalkable(f, l, 3.0)
                            when {
                                spot == null -> pickMessage = "복도 안을 눌러 주세요"
                                picking == Pick.START -> {
                                    start = spot
                                    pickMessage = null
                                    picking = Pick.NONE
                                }
                                else -> {
                                    goal = spot
                                    pickMessage = null
                                    picking = Pick.NONE
                                }
                            }
                        },
                        // 고를 때는 카메라 칸 전체를 지도로 덮어 지도 전체를 크게 본다.
                        modifier = if (choosing) {
                            Modifier.fillMaxSize().padding(4.dp)
                        } else {
                            Modifier.align(Alignment.BottomEnd).padding(8.dp).size(width = 170.dp, height = 250.dp)
                        },
                    )
                }
            }
        } else {
            Text("카메라 권한을 기다리는 중입니다.", modifier = Modifier.weight(1f))
        }

        Text(
            pickMessage ?: statusText(error, hasCamera, state, watches, picking != Pick.NONE),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(poseText(state, progress, path), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            matchText(state, refineOn) ?: " ",
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        // 시연 설정: 도착점(미니맵에서 고름)과 목표 시간. 출발한 뒤에는 한 줄 요약만.
        Text(
            setupText(setup, customTargetSec == null, setupSentTo, pathSearching, wallMap != null && path == null),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!located && wallMap != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                SmallButton(if (picking == Pick.GOAL) "고르기 취소" else "도착점 바꾸기") {
                    picking = if (picking == Pick.GOAL) Pick.NONE else Pick.GOAL
                    pickMessage = null
                }
                SmallButton("-5초", enabled = setup != null) {
                    customTargetSec = (setup!!.targetSec - TARGET_STEP_SEC).coerceAtLeast(IndoorSetup.MIN_TARGET_SEC)
                }
                SmallButton("+5초", enabled = setup != null) {
                    customTargetSec = (setup!!.targetSec + TARGET_STEP_SEC).coerceAtMost(IndoorSetup.MAX_TARGET_SEC)
                }
                SmallButton("자동", enabled = customTargetSec != null) { customTargetSec = null }
            }
        }

        when (state.step) {
            LocateStep.SCANNING -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = state.pointCount >= 120, onClick = { tracker.searchNow() }) { Text("지금 찾기") }
                OutlinedButton(onClick = { tracker.startHere(start.first, start.second) }) { Text("그만하고 출발점에서 시작") }
            }
            LocateStep.UNSURE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { tracker.acceptPending() }) { Text("이 위치로 시작") }
                OutlinedButton(onClick = { tracker.startScan() }) { Text("다시 돌아보기") }
            }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = state.tracking && state.canAlign && picking == Pick.NONE && setup != null,
                    onClick = {
                        lastPose = null
                        lastAlongRef.set(null)
                        tracker.startHere(start.first, start.second)
                    },
                ) {
                    Text(if (located) "출발점에서 다시 시작" else "출발점에서 시작")
                }
                OutlinedButton(enabled = wallMap != null, onClick = {
                    picking = if (picking == Pick.START) Pick.NONE else Pick.START
                    pickMessage = null
                }) {
                    Text(if (picking == Pick.START) "고르기 취소" else "시작점 바꾸기")
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (refineOn) "지도 보정" else "카메라만")
            Switch(
                checked = refineOn,
                enabled = wallMap != null,
                onCheckedChange = {
                    refineOn = it
                    tracker.refineEnabled = it
                },
            )
            OutlinedButton(enabled = wallMap != null && state.tracking, onClick = { tracker.startScan() }) {
                Text("자동 찾기(실험)")
            }
            OutlinedButton(onClick = onClose) { Text("닫기") }
        }
    }
}

@Composable
private fun SmallButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
        modifier = Modifier.height(34.dp),
    ) { Text(label, style = MaterialTheme.typography.labelMedium) }
}

private fun setupText(setup: IndoorSetup?, auto: Boolean, sentTo: Int?, searching: Boolean, noPath: Boolean): String {
    if (searching) return "출발점 → 도착점 길 찾는 중…"
    if (noPath) return "출발점에서 도착점까지 걸어갈 길이 없습니다 — \"도착점 바꾸기\"로 다시 고르세요"
    if (setup == null) return "도착점이 출발점에서 ${IndoorSetup.MIN_LENGTH_M.toInt()}m 넘게 떨어져야 합니다 — \"도착점 바꾸기\"로 다시 고르세요"
    val sent = when (sentTo) {
        null -> "워치로 보내는 중"
        0 -> "워치 연결 안 됨"
        else -> "워치 ${sentTo}대에 보냄"
    }
    return String.format(
        Locale.US, "도착점까지 길 따라 %.1fm%s · 목표 %d초%s · %s",
        setup.lengthM, if (setup.turns.isEmpty()) "" else " (꺾는 곳 ${setup.turns.size})", setup.targetSec, if (auto) "(자동)" else "", sent,
    )
}

private fun statusText(error: String?, hasCamera: Boolean, s: TrackerUpdate, watches: Int, picking: Boolean): String = when {
    error != null -> error
    !hasCamera -> "카메라 권한 필요"
    picking -> "미니맵에서 출발점으로 쓸 곳을 누르세요 (가까운 복도 안으로 맞춰집니다)"
    !s.tracking && s.step == LocateStep.LOCATED -> "카메라 추적이 잠깐 끊김 — 휴대폰을 덜 흔들리게 들어 주세요 (미니맵 회색 = 마지막 위치)"
    !s.tracking -> "주변을 인식하는 중… 휴대폰을 천천히 좌우로 움직여 주세요"
    s.step == LocateStep.SCANNING && s.lastSearchFailed ->
        "지도와 잘 맞는 자리를 못 찾았습니다. 한 바퀴 더 돌거나, 출발점에서 시작하세요 (${s.scanDegrees}° / 360°)"
    s.step == LocateStep.SCANNING ->
        "(실험) 제자리에서 천천히 한 바퀴 도세요: ${s.scanDegrees}° / 360° · 점 ${s.pointCount}개"
    s.step == LocateStep.SEARCHING -> "지도에서 위치를 찾는 중…"
    s.step == LocateStep.UNSURE -> "위치가 확실하지 않습니다. 다른 곳과 비슷하게 보입니다"
    s.pose == null && !s.canAlign -> "휴대폰을 세워 복도 앞쪽을 비춰 주세요"
    s.pose == null -> "출발점에 서서 \"출발점에서 시작\"을 누르세요"
    else -> "워치로 보내는 중 (연결된 워치 ${watches}대)"
}

private fun poseText(s: TrackerUpdate, progress: WalkPath.Projection?, path: WalkPath?): String {
    val p = s.pose ?: return "길 따라 — · 남은 — · 길에서 —"
    if (progress == null || path == null) {
        return String.format(Locale.US, "앞으로 %.1fm · 옆으로 %+.1fm", p.forwardM - s.startF, p.lateralM)
    }
    return String.format(
        Locale.US, "길 따라 %.1fm · 남은 %.1fm · 길에서 %.1fm",
        progress.along, path.length - progress.along, progress.offset,
    )
}

private fun matchText(s: TrackerUpdate, refineOn: Boolean): String? {
    val m = s.lastMatch
    val pts = s.seenPoints
    val yellow = pts?.let { a -> (0 until a.size / 3).count { a[3 * it + 2] < 0.25f } }
    val parts = ArrayList<String>()
    if (m != null) parts += String.format(Locale.US, "지도 일치 %.0f%%", m.score * 100)
    if (pts != null) parts += "노란 점 $yellow / ${pts.size / 3}개"
    if (s.step == LocateStep.UNSURE && m != null) parts += String.format(Locale.US, "다른 후보 %.0f%%", m.runnerUpScore * 100)
    if (s.step == LocateStep.LOCATED) {
        val ago = if (s.lastMatchAt > 0) (System.currentTimeMillis() - s.lastMatchAt) / 1000 else null
        parts += when {
            !refineOn -> "카메라 이동량만 (지도 보정 끔)"
            ago == null -> "바로잡기 전"
            ago > 5 -> "${ago}초째 못 맞춤"
            else -> "${ago}초 전 바로잡음"
        }
        if (s.snaps > 0) parts += "당겨 옴 ${s.snaps}번"
        if (s.jumps > 0) parts += "튐 막음 ${s.jumps}번"
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** 휴대폰 앱에 넣은 w5 복도 벽 지도(`tools/build_w5_wallmap.py`로 만듦). */
private const val WALL_MAP = "w5_wallmap.bin"

private const val SHOW_INTERVAL_MILLIS = 200L

/** 목표 시간 버튼 한 번에 바뀌는 초. */
private const val TARGET_STEP_SEC = 5

/** 워치로 위치를 보내는 간격. 1초에 두 번. */
private const val SEND_INTERVAL_MILLIS = 500L
