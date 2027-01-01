package com.localdiary.app.ui.home

import androidx.compose.animation.core.animate
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.sign

/** 손을 뗄 때의 빠르기로 이만큼 더 움직였을 자리를 어림한다(초). */
private const val FLING_SECONDS = 0.1f

/** 달력이 보여주는 달과 줄어든 정도. 메인 스레드에서만 부른다. */
@Stable
class CalendarState(month: YearMonth, folded: Boolean) {
    val pager = PagerState(currentPage = pageOf(month)) { MONTH_COUNT }

    /** 보고 있는 달. 넘기는 중이면 넘어갈 달이다. */
    val month: YearMonth get() = monthAt(pager.targetPage)

    /** 0이면 한 달이 펼쳐져 있고 1이면 선택한 날짜가 있는 한 주로 줄어 있다. */
    var fold by mutableFloatStateOf(if (folded) 1f else 0f)
        private set

    private var settling: Job? = null

    /** 움직이지 않고 바로 그 달을 보여준다. */
    fun show(month: YearMonth) {
        if (this.month != month || pager.isScrollInProgress) pager.requestScrollToPage(pageOf(month))
    }

    suspend fun turn(months: Int) = pager.animateScrollToPage(pager.targetPage + months)

    /** 달력이 차지하는 높이(주의 수). 달마다 주의 수가 달라 넘기는 동안 사이 값이 된다. */
    fun visibleWeeks(): Float {
        val page = pager.currentPage
        val offset = pager.currentPageOffsetFraction
        val weeks = lerp(weekCount(page), weekCount(page + offset.sign.toInt()), abs(offset))
        return lerp(weeks, 1f, fold)
    }

    /**
     * 손가락을 [dy]만큼 움직인 만큼 줄이거나 늘리고, 쓴 거리를 돌려준다.
     * [home]은 선택한 날짜의 달이다. 줄어든 달력에는 선택한 날짜의 주만 나오므로 줄이기 시작할 때 그 달로 돌아간다.
     */
    fun drag(dy: Float, home: YearMonth, weekHeight: Float): Float {
        val distance = (weekCount(pageOf(home)) - 1) * weekHeight
        val before = fold
        val after = (before - dy / distance).coerceIn(0f, 1f)
        if (after == before) return 0f
        settling?.cancel()
        if (after > before) show(home)
        fold = after
        return (before - after) * distance
    }

    /** 손을 뗐을 때 가까운 쪽으로 맞춘다. 이미 맞아 있으면 `false`다. */
    suspend fun settle(velocity: Float, home: YearMonth, weekHeight: Float): Boolean {
        if (fold == 0f || fold == 1f) return false
        val distance = (weekCount(pageOf(home)) - 1) * weekHeight
        if (fold - velocity * FLING_SECONDS / distance > 0.5f) collapse(home) else expand()
        return true
    }

    suspend fun expand() = animateFold(0f)

    suspend fun collapse(home: YearMonth) {
        show(home)
        animateFold(1f)
    }

    private suspend fun animateFold(target: Float) = coroutineScope {
        settling?.cancel()
        settling = launch { animate(fold, target) { value, _ -> fold = value.coerceIn(0f, 1f) } }
    }

    private fun weekCount(page: Int): Float = weeksOf(monthAt(page.coerceIn(0, MONTH_COUNT - 1))).size.toFloat()
}
