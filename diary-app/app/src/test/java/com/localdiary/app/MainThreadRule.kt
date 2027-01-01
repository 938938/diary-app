package com.localdiary.app

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf

/**
 * 화면을 쓰는 테스트는 모두 이 규칙을 `order = 0`으로 둔다. Compose의 규칙이 화면을 치운 뒤에 메인 스레드에 남은 일을 끝낸다.
 *
 * Compose가 상태가 바뀐 것을 화면에 전하는 일은 JVM에 하나뿐인 `AndroidUiDispatcher`가 맡는다.
 * 그 일이 예약된 채 테스트가 끝나면 Robolectric이 예약만 버리고 "예약했다"는 표시는 남아, 뒤의 모든 테스트에서 다시 예약되지 않는다.
 * 그러면 상태가 바뀌어도 다른 까닭으로 화면을 그릴 때까지 전해지지 않아, 장면을 세며 기다리는 테스트가 가끔 실패한다.
 */
class MainThreadRule : ExternalResource() {
    override fun after() {
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        // 이미 끊겨 있으면 엉뚱한 테스트가 가끔 실패하기 전에 여기서 알린다.
        var told = false
        val observer = Snapshot.registerApplyObserver { _, _ -> told = true }
        val probe = mutableStateOf(false)
        Snapshot.notifyObjectsInitialized()
        probe.value = true
        main.idle()
        observer.dispose()
        check(told) { "상태가 바뀐 것이 화면에 전해지지 않는다. 앞의 테스트가 메인 스레드에 일을 남기고 끝났다." }
    }
}
