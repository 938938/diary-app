package com.localdiary.app.ui.home

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import com.localdiary.app.data.DIARY_DATES
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign

/** 이보다 빠르게 놓으면 짧게 밀었어도 하루를 옮긴다(1초에 화면 너비의 몇 배). */
private const val FLING_SPEED = 1f

/** 빠르게 놓지 않았으면 화면 너비의 이만큼을 넘게 밀어야 하루를 옮긴다. */
private const val TURN_DISTANCE = 0.5f

/** 멈췄다고 보는 거리를 1픽셀보다 작게 둔다. 기본값이면 끝에서 눈에 띄게 튄다. */
private val SETTLE = spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 0.0005f)

/**
 * 일기 영역을 옆으로 밀어 하루씩 옮기는 움직임(D30). 메인 스레드에서만 부른다.
 *
 * 자리를 선택한 날짜([date])에서 얼마나 벗어났는지([offset])로만 기억하고, 날짜를 옮길 때 둘을 함께 바꾼다.
 * 그래서 어디에서 끊겨도 [offset]만 0이 되면 선택한 날짜가 제자리에 온다.
 */
@Stable
class DaySwipe(date: LocalDate) {
    var date by mutableStateOf(date)
        private set

    /** 선택한 날짜가 제자리에서 오른쪽으로 벗어난 정도. 화면 너비가 1이다. */
    var offset by mutableFloatStateOf(0f)
        private set

    /** 그려야 하는 날짜들이 선택한 날짜에서 며칠 떨어져 있는지. 멈춰 있으면 선택한 날짜뿐이다. */
    val visible: IntRange by derivedStateOf {
        floor(-offset).toInt().coerceAtMost(0)..ceil(-offset).toInt().coerceAtLeast(0)
    }

    /** 손가락이 이번에 움직인 거리. 밀고 있지 않으면 비어 있다. */
    private var dragged: Float? = null
    private var turning = false
    private var settling: Job? = null

    /** [newDate]를 선택했다. 밀어서 옮긴 것이면 움직임을 잇고, 아니면 바로 그 날짜를 보여준다. */
    fun moveTo(newDate: LocalDate) {
        if (newDate == date) return
        if (turning) offset += ChronoUnit.DAYS.between(date, newDate) else stop()
        date = newDate
    }

    /** 움직임을 그만두고 선택한 날짜를 제자리에 둔다. 밀고 있던 손가락은 떼었다가 다시 댈 때까지 무시한다. */
    fun stop() {
        settling?.cancel()
        dragged = null
        offset = 0f
    }

    fun startDrag() {
        settling?.cancel()
        dragged = 0f
    }

    /** 한 번에 하루까지만 밀린다. 달력의 처음과 마지막 날짜에서는 그 너머로 밀리지 않는다. */
    fun drag(distance: Float) {
        val before = dragged ?: return
        val wanted = offset + (before + distance).coerceIn(-1f, 1f) - before
        val after = wanted.coerceIn(
            if (canTurn(1)) Float.NEGATIVE_INFINITY else 0f,
            if (canTurn(-1)) Float.POSITIVE_INFINITY else 0f,
        )
        dragged = before + after - offset
        offset = after
    }

    /**
     * 손을 뗐다. 옮길 만큼 밀었으면 [select]로 날짜를 선택하고 남은 거리를 마저 움직인다.
     * 화면의 위치가 아니라 이번에 민 거리로 정한다. 앞서 민 것이 다 움직이기 전에 또 밀어도 민 횟수만큼 옮겨 간다.
     */
    suspend fun release(velocity: Float, select: (LocalDate) -> Unit) {
        val moved = dragged ?: return
        dragged = null
        val enough = if (abs(velocity) > FLING_SPEED) velocity * moved > 0 else abs(moved) > TURN_DISTANCE
        val days = -moved.sign.toInt()
        if (enough && canTurn(days)) {
            turning = true
            select(date.plusDays(days.toLong()))
            turning = false
        }
        settle(velocity)
    }

    private fun canTurn(days: Int) = date.plusDays(days.toLong()) in DIARY_DATES

    private suspend fun settle(velocity: Float) = coroutineScope {
        val start = offset
        if (start == 0f) return@coroutineScope
        settling = launch {
            // 세게 던져도 제자리를 지나쳐 반대쪽 날짜가 보이지 않게 한다.
            animate(start, 0f, velocity, SETTLE) { value, _ ->
                offset = if (start > 0) value.coerceAtLeast(0f) else value.coerceAtMost(0f)
            }
        }
    }
}

/**
 * 날짜마다 하나씩 옆으로 늘어놓는다. 옆 날짜는 밀고 있는 동안에만 그린다.
 * [center]는 가운데 놓을 날짜, [width]는 화면 너비다. 날짜 줄과 목록이 [swipe] 하나를 함께 써서 같이 움직인다.
 */
@Composable
fun DayStrip(
    swipe: DaySwipe,
    center: LocalDate,
    width: Float,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    page: @Composable (LocalDate) -> Unit,
) {
    val visible = swipe.visible
    Layout(
        content = {
            for (days in visible) {
                val date = center.plusDays(days.toLong())
                key(date) { Box { page(date) } }
            }
        },
        modifier = modifier
            .clipToBounds()
            .draggable(
                state = rememberDraggableState { swipe.drag(it / width) },
                orientation = Orientation.Horizontal,
                onDragStarted = { swipe.startDrag() },
                onDragStopped = { velocity -> swipe.release(velocity / width, onSelect) },
            ),
    ) { measurables, constraints ->
        val pages = measurables.map { it.measure(constraints) }
        layout(constraints.maxWidth, pages.maxOf { it.height }) {
            pages.forEachIndexed { index, page ->
                page.place(((visible.first + index + swipe.offset) * constraints.maxWidth).roundToInt(), 0)
            }
        }
    }
}
