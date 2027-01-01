package com.localdiary.app.ui.home

import androidx.compose.animation.core.animate
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.sign

/** 손을 뗄 때의 빠르기로 이만큼 더 움직였을 자리를 어림한다(초). */
private const val FLING_SECONDS = 0.1f

/**
 * 달력이 보여주는 달과 줄어든 정도. 메인 스레드에서만 부른다.
 * 선택한 날짜의 달([home])도 여기 둔다. 보는 달과 따로 바뀌면 그 사이에 다른 달을 구경하는 것으로 착각해 달력이 펼쳐진다.
 */
@Stable
class CalendarState(month: YearMonth, home: YearMonth, folded: Boolean) {
    val pager = PagerState(currentPage = pageOf(month)) { MONTH_COUNT }

    /** 보고 있는 달. 넘기는 중이면 넘어갈 달이다. */
    val month: YearMonth get() = monthAt(pager.targetPage)

    /** 선택한 날짜의 달. 줄어든 달력에는 선택한 날짜의 주만 나온다. */
    var home by mutableStateOf(home)
        private set

    /** 0이면 한 달이 펼쳐져 있고 1이면 선택한 날짜가 있는 한 주로 줄어 있다. */
    var fold by mutableFloatStateOf(if (folded) 1f else 0f)
        private set

    /** 줄어든 채 다른 달로 넘어갔다. 그 달에는 보여줄 주가 없으므로 펼쳐야 한다. */
    val mustExpand: Boolean get() = fold > 0f && month != home

    private var settling: Job? = null

    /** [month]의 날짜를 선택했다. 움직이지 않고 바로 그 달을 보여준다. */
    fun moveTo(month: YearMonth) {
        home = month
        showHome()
    }

    /** 연·월 창에서 [month]를 골랐다. 선택한 날짜는 그대로 두고 그 달을 펼쳐서 바로 보여준다. */
    fun jumpTo(month: YearMonth) {
        settling?.cancel()
        fold = 0f
        show(month)
    }

    /**
     * 두 달 사이에 멈추면 더 많이 보이는 달로 맞춘다. 화면이 보이는 동안 계속 지켜본다.
     * 달을 넘기던 중에 화면이 사라졌거나, 화면 읽기 기능이 조금만 밀었을 때 생긴다.
     */
    suspend fun keepMonthAligned() = coroutineScope {
        snapshotFlow { pager.isScrollInProgress }.collect {
            // 그 사이에 다시 넘기기 시작했으면 끼어들지 않는다. 맞추는 중에 넘기면 맞추기만 취소된다.
            launch {
                if (!pager.isScrollInProgress && pager.currentPageOffsetFraction != 0f) {
                    pager.animateScrollToPage(pager.currentPage)
                }
            }
        }
    }

    /** 달력이 차지하는 높이(주의 수). 달마다 주의 수가 달라 넘기는 동안 사이 값이 된다. */
    fun visibleWeeks(): Float {
        val page = pager.currentPage
        val offset = pager.currentPageOffsetFraction
        val weeks = lerp(weekCount(page), weekCount(page + offset.sign.toInt()), abs(offset))
        return lerp(weeks, 1f, fold)
    }

    /** 손가락을 [dy]만큼 움직인 만큼 줄이거나 늘리고, 쓴 거리를 돌려준다. 줄이기 시작하면 선택한 날짜의 달로 돌아간다. */
    fun drag(dy: Float, weekHeight: Float): Float {
        val distance = foldDistance(weekHeight)
        val before = fold
        val after = (before - dy / distance).coerceIn(0f, 1f)
        if (after == before) return 0f
        settling?.cancel()
        if (after > before) showHome()
        fold = after
        return (before - after) * distance
    }

    /** 손을 뗐을 때 가까운 쪽으로 맞춘다. 다른 달로 넘어갔으면 펼친다. 이미 맞아 있으면 `false`다. */
    suspend fun settle(velocity: Float, weekHeight: Float): Boolean {
        if (fold == 0f || fold == 1f) return false
        val landing = fold - velocity * FLING_SECONDS / foldDistance(weekHeight)
        if (landing > 0.5f && !mustExpand) collapse() else expand()
        return true
    }

    /** 던진 힘 없이 멈췄을 때 부른다. 이미 줄어들거나 펼쳐지는 중이면 그대로 둔다. */
    suspend fun settleIfIdle(weekHeight: Float) {
        if (settling?.isActive != true) settle(0f, weekHeight)
    }

    suspend fun expand() = animateFold(0f)

    suspend fun collapse() {
        showHome()
        animateFold(1f)
    }

    private fun showHome() = show(home)

    private fun show(wanted: YearMonth) {
        if (month != wanted || pager.isScrollInProgress || pager.currentPageOffsetFraction != 0f) {
            pager.requestScrollToPage(pageOf(wanted))
        }
    }

    private suspend fun animateFold(target: Float) = coroutineScope {
        settling?.cancel()
        settling = launch { animate(fold, target) { value, _ -> fold = value.coerceIn(0f, 1f) } }
    }

    private fun foldDistance(weekHeight: Float): Float = (weekCount(pageOf(home)) - 1) * weekHeight

    private fun weekCount(page: Int): Float = weeksOf(monthAt(page.coerceIn(0, MONTH_COUNT - 1))).size.toFloat()
}
