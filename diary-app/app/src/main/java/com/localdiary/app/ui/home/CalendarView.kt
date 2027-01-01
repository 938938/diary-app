package com.localdiary.app.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.localdiary.app.R
import com.localdiary.app.ui.format
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

private val RING_GAP = 2.5.dp
private val RING_WIDTH = 1.5.dp
private val DOT_SIZE = 5.dp

/** 동그라미와 점 사이. */
private val DOT_GAP = 1.5.dp

/** 점과 다음 주 사이. 점이 아래 날짜의 것으로 보이지 않게 더 넓게 둔다. */
private val WEEK_GAP = 3.dp

/** 동그라미의 지름은 숫자 크기의 이만큼이다. 두 자리 숫자가 들어간다. */
private const val CIRCLE_PER_NUMBER = 2.15f

/** 날짜 칸의 크기. 폰의 글자 크기를 따라 커지되 동그라미가 칸 너비를 넘지 않는다. */
@Immutable
class DaySizes(val circle: Dp) {
    /** 오늘을 선택했을 때 바깥에 두르는 테두리의 지름. */
    val outerRing = circle + (RING_GAP + RING_WIDTH) * 2
    val week = outerRing + DOT_GAP + DOT_SIZE + WEEK_GAP

    companion object {
        /** 동그라미를 [wanted]만큼 키우되 오늘 테두리까지 [cellWidth]에 들어가게 한다. */
        fun fit(wanted: Dp, cellWidth: Dp) = DaySizes(min(wanted, cellWidth - (RING_GAP + RING_WIDTH) * 2))

        fun of(cellWidth: Dp, density: Density): DaySizes {
            val wanted = with(density) { 15.sp.toDp() } * CIRCLE_PER_NUMBER
            return fit(wanted, cellWidth)
        }
    }
}

/**
 * 요일 줄과 달력. 줄어들면 선택한 날짜의 주만 남는다. [hideIfLow]이면 한 주도 다 보이지 않을 만큼 자리가 모자랄 때 숨는다. [weeks]는 달력의 높이(주의 수)다.
 * [above]는 요일 줄 위에 놓을 것 하나다. 그것 때문에 한 주도 다 보이지 않게 되면 놓지 않는다.
 */
@Composable
fun CalendarView(
    calendar: CalendarState,
    selected: LocalDate,
    today: LocalDate,
    counts: Map<LocalDate, Int>,
    sizes: DaySizes,
    onSelect: (LocalDate) -> Unit,
    hideIfLow: Boolean,
    modifier: Modifier = Modifier,
    weeks: () -> Float = calendar::visibleWeeks,
    above: @Composable () -> Unit = {},
) {
    val folded by remember(calendar) { derivedStateOf { calendar.fold == 1f } }
    val calendarContent = @Composable {
        WeekdayRow()
        HorizontalPager(
            state = calendar.pager,
            modifier = Modifier.clipToBounds(),
            verticalAlignment = Alignment.Top,
        ) { page ->
            val month = monthAt(page)
            val selectedRow = if (YearMonth.from(selected) == month) selected.weekRow else 0
            Column(
                Modifier
                    .wrapContentHeight(Alignment.Top, unbounded = true)
                    .graphicsLayer { translationY = -calendar.fold * selectedRow * sizes.week.toPx() },
            ) {
                weeksOf(month).forEachIndexed { row, week ->
                    // 줄어든 달력에서 보이지 않는 주는 화면 읽기 기능과 키보드로도 갈 수 없게 한다.
                    val hidden = folded && row != selectedRow
                    Row(
                        if (hidden) {
                            Modifier.focusProperties { canFocus = false }.clearAndSetSemantics { }
                        } else {
                            Modifier
                        },
                    ) {
                        for (date in week) {
                            Box(Modifier.weight(1f).height(sizes.week)) {
                                if (date != null) {
                                    val count = counts[date] ?: 0
                                    DayCell(date, date == selected, date == today, count, sizes, onSelect)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Layout(listOf(above, calendarContent), modifier) { (extra, parts), constraints ->
        val (weekdays, pager) = parts
        val top = weekdays.measure(constraints.copy(minHeight = 0))
        val oneWeek = top.height + sizes.week.toPx().toInt()
        val notice = extra.firstOrNull()
            ?.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            ?.takeIf { it.height + oneWeek <= constraints.maxHeight }
        val start = notice?.height ?: 0
        val room = (constraints.maxHeight - start - top.height).coerceAtLeast(0)
        if (hideIfLow && constraints.maxHeight - start < oneWeek) return@Layout layout(constraints.maxWidth, 0) { }
        // 자리가 모자라면 아래쪽을 잘라 낸다. 더 큰 높이를 알리면 가운데로 맞춰져 첫 주가 요일과 겹친다.
        val height = (weeks() * sizes.week.toPx()).roundToInt().coerceAtMost(room)
        val days = pager.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(constraints.maxWidth, start + top.height + height) {
            notice?.place(0, 0)
            top.place(0, start)
            days.place(0, start + top.height)
        }
    }
}

@Composable
private fun WeekdayRow() {
    Row(Modifier.padding(bottom = 4.dp).semantics(mergeDescendants = true) { }) {
        for (column in 0L..6L) {
            val weekday = DayOfWeek.SUNDAY.plus(column)
            Text(
                weekday.getDisplayName(TextStyle.NARROW, Locale.KOREAN),
                modifier = Modifier.weight(1f),
                color = with(MaterialTheme.colorScheme) {
                    if (weekday == DayOfWeek.SUNDAY) error else onSurfaceVariant
                },
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun DayCell(
    date: LocalDate,
    selected: Boolean,
    today: Boolean,
    count: Int,
    sizes: DaySizes,
    onSelect: (LocalDate) -> Unit,
) {
    val look = dayLook(selected = selected, today = today, hasEntries = count > 0, sunday = date.isSunday)
    val description = listOfNotNull(
        date.format(R.string.date_spoken),
        if (today) stringResource(R.string.today) else null,
        if (count > 0) stringResource(R.string.entry_count, count) else stringResource(R.string.no_entries),
    ).joinToString()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(sizes.week)
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = ripple(bounded = false, radius = sizes.week / 2),
                onClick = { onSelect(date) },
            )
            .semantics { contentDescription = description }
            .dayMarks(look, sizes),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(Modifier.height(sizes.outerRing), contentAlignment = Alignment.Center) {
            Text(
                date.dayOfMonth.toString(),
                // 위의 설명에 날짜가 들어 있다.
                modifier = Modifier.clearAndSetSemantics { },
                color = when (look.number) {
                    NumberColor.TEXT -> MaterialTheme.colorScheme.onSurface
                    NumberColor.RED -> MaterialTheme.colorScheme.error
                    NumberColor.ON_FILL -> MaterialTheme.colorScheme.onPrimary
                },
                fontSize = with(LocalDensity.current) { (sizes.circle / CIRCLE_PER_NUMBER).toSp() },
                fontWeight = if (look.bold) FontWeight.Bold else FontWeight.Normal,
                softWrap = false,
                maxLines = 1,
            )
        }
    }
}

/** 채움, 테두리, 점을 그린다. 점은 항상 동그라미 바깥 아래에 있어 셋이 겹쳐도 모두 보인다. */
@Composable
fun Modifier.dayMarks(look: DayLook, sizes: DaySizes): Modifier {
    val fill = MaterialTheme.colorScheme.primary
    val accent = MaterialTheme.colorScheme.tertiary
    return drawBehind {
        val center = Offset(size.width / 2, sizes.outerRing.toPx() / 2)
        val ringWidth = RING_WIDTH.toPx()
        if (look.filled) drawCircle(fill, sizes.circle.toPx() / 2, center)
        val ring = when (look.ring) {
            DayRing.NONE -> null
            DayRing.BORDER -> sizes.circle
            DayRing.OUTER -> sizes.outerRing
        }
        if (ring != null) drawCircle(accent, (ring.toPx() - ringWidth) / 2, center, style = Stroke(ringWidth))
        if (look.dot) {
            val dotRadius = DOT_SIZE.toPx() / 2
            drawCircle(accent, dotRadius, Offset(center.x, (sizes.outerRing + DOT_GAP).toPx() + dotRadius))
        }
    }
}
