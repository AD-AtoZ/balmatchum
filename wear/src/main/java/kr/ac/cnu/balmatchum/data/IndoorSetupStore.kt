package kr.ac.cnu.balmatchum.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kr.ac.cnu.balmatchum.core.IndoorSetup
import java.io.File

/**
 * 휴대폰 실내 시연 화면이 마지막으로 보내 준 설정(도착점까지 거리, 목표 시간). 파일로도 남겨서 워치 앱을 다시 켜도 쓴다.
 * 받는 쪽은 [kr.ac.cnu.balmatchum.datalayer.PhoneMessageService]. 받은 적이 없으면 null(기본 55m·자동 목표 시간).
 */
object IndoorSetupStore {

    private val _latest = MutableStateFlow<IndoorSetup?>(null)
    val latest: StateFlow<IndoorSetup?> = _latest

    private fun file(context: Context) = File(context.filesDir, "indoor_setup.txt")

    /** 앱 시작 때 한 번 부른다. */
    fun load(context: Context) {
        val f = file(context)
        if (_latest.value == null && f.exists()) {
            _latest.value = runCatching { IndoorSetup.decode(f.readText()) }.getOrNull()
        }
    }

    fun save(context: Context, setup: IndoorSetup) {
        file(context).writeText(setup.encode())
        _latest.value = setup
    }
}
