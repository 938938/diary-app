package com.localdiary.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.localdiary.app.R
import com.localdiary.app.data.Entry
import com.localdiary.app.ui.DiaryIconButton
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.TopBarRow
import com.localdiary.app.ui.format
import com.localdiary.app.ui.fullDate
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

/** 목록에서 일기 하나를 보여주는 줄 수(R20). */
private const val PREVIEW_LINES = 3

private val SIDE = 20.dp
private val CALENDAR_SIDE = 8.dp

/** 쓰기 버튼과 화면 아래 사이(Scaffold가 정한 값), 쓰기 버튼과 마지막 일기 사이. */
private val BUTTON_MARGIN = 16.dp

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    snackbar: SnackbarHostState,
    onWrite: (LocalDate) -> Unit,
    onRead: (uid: String) -> Unit,
) {
    val calendar = viewModel.calendar
    val today by viewModel.today.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val day by viewModel.day.collectAsStateWithLifecycle()
    val shown = rememberShownDay(day, selected)
    val counts by viewModel.counts.collectAsStateWithLifecycle()

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.followToday() }
    }

    var buttonHeight by remember { mutableIntStateOf(0) }
    DiaryScreen(
        snackbar = snackbar,
        topBar = { MonthBar(calendar, selected, today, onToday = viewModel::selectToday) },
        floatingButton = {
            WriteButton(selected, today, { onWrite(selected) }, Modifier.onSizeChanged { buttonHeight = it.height })
        },
    ) { padding ->
        BoxWithConstraints(
            Modifier.padding(
                start = padding.calculateStartPadding(LocalLayoutDirection.current),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(LocalLayoutDirection.current),
            ),
        ) {
            val density = LocalDensity.current
            val sizes = remember(maxWidth, density) { DaySizes.of((maxWidth - CALENDAR_SIDE * 2) / 7, density) }
            val weekHeight = with(density) { sizes.week.toPx() }
            val scroll = rememberFoldOnScroll(calendar, weekHeight)
            LaunchedEffect(calendar) { calendar.keepMonthAligned() }
            LaunchedEffect(calendar) {
                snapshotFlow { calendar.mustExpand }.collect { if (it) calendar.expand() }
            }

            // 달력은 목록 안에 넣지 않는다. 넣으면 스크롤할 때 화면 밖으로 나간다(R19).
            Column(Modifier.fillMaxSize().nestedScroll(scroll)) {
                // 달력을 위아래로 밀어도 목록을 밀 때와 같다. 가로 화면에서는 펼친 달력이 목록을 다 가린다.
                val header = rememberScrollableState { 0f }
                SettleWhenStopped(calendar, header, weekHeight)
                Column(Modifier.scrollable(header, Orientation.Vertical)) {
                    CalendarView(
                        calendar = calendar,
                        selected = selected,
                        today = today,
                        counts = counts,
                        sizes = sizes,
                        onSelect = viewModel::select,
                        // 자리가 모자라도 날짜 줄은 남긴다.
                        modifier = Modifier.weight(1f, fill = false).padding(horizontal = CALENDAR_SIDE),
                    )
                    DateTitle(shown?.date ?: selected, today)
                }
                val bottom = padding.calculateBottomPadding() + with(density) { buttonHeight.toDp() } + BUTTON_MARGIN * 2
                shown?.let {
                    key(it.date) {
                        val list = rememberLazyListState()
                        SettleWhenStopped(calendar, list, weekHeight)
                        EntryList(it, list, bottom = PaddingValues(bottom = bottom), onRead)
                    }
                }
            }
        }
    }
}

/** 연·월과 달을 넘기는 화살표. 글자가 커서 자리가 모자라면 연·월을 줄여 버튼이 밀려나지 않게 한다. */
@Composable
private fun MonthBar(calendar: CalendarState, selected: LocalDate, today: LocalDate, onToday: () -> Unit) {
    val scope = rememberCoroutineScope()
    val month = calendar.month
    val page = pageOf(month)
    TopBarRow {
        Row(Modifier.weight(1f).padding(start = SIDE - 8.dp), verticalAlignment = Alignment.CenterVertically) {
            MonthTitle(calendar, month)
            DiaryIconButton(
                R.drawable.ic_previous,
                stringResource(R.string.previous_month),
                onClick = { scope.launch { calendar.turn(-1) } },
                enabled = page > 0,
            )
            DiaryIconButton(
                R.drawable.ic_next,
                stringResource(R.string.next_month),
                onClick = { scope.launch { calendar.turn(1) } },
                enabled = page < MONTH_COUNT - 1,
            )
            if (selected != today || month != YearMonth.from(today)) {
                DiaryTextButton(stringResource(R.string.today), onToday)
            }
        }
    }
}

@Composable
private fun RowScope.MonthTitle(calendar: CalendarState, month: YearMonth) {
    val scope = rememberCoroutineScope()
    val expandLabel = stringResource(R.string.expand_calendar)
    val collapseLabel = stringResource(R.string.collapse_calendar)
    val style = MaterialTheme.typography.titleLarge
    val folded = calendar.fold > 0.5f
    Text(
        month.format(R.string.month),
        modifier = Modifier.weight(1f, fill = false).semantics {
            heading()
            // 손가락으로 미는 동작을 할 수 없는 화면 읽기 기능에서 쓴다.
            if (folded) {
                expand(expandLabel) { scope.launch { calendar.expand() }; true }
            } else {
                collapse(collapseLabel) { scope.launch { calendar.collapse() }; true }
            }
        },
        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = style.fontSize),
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        style = style,
    )
}

/** 예: 1월 15일 (금) · 오늘 */
@Composable
private fun DateTitle(date: LocalDate, today: LocalDate) {
    val text = if (date.year == today.year) date.format(R.string.date_this_year) else fullDate(date)
    Text(
        if (date == today) stringResource(R.string.date_is_today, text) else text,
        modifier = Modifier.fillMaxWidth().padding(horizontal = SIDE, vertical = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun EntryList(day: DayEntries, list: LazyListState, bottom: PaddingValues, onRead: (uid: String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = bottom) {
        if (day.failed) {
            item { Text(stringResource(R.string.load_failed), Modifier.padding(horizontal = SIDE, vertical = 16.dp)) }
        } else if (day.entries.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.empty_day),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = SIDE, vertical = 32.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        items(day.entries, key = { it.uid }) { EntryPreview(it, onRead) }
    }
}

@Composable
private fun EntryPreview(entry: Entry, onRead: (uid: String) -> Unit) {
    Column {
        HorizontalDivider(Modifier.padding(horizontal = SIDE))
        Text(
            entry.content,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onRead(entry.uid) }
                .padding(horizontal = SIDE, vertical = 16.dp),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = PREVIEW_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 어느 날짜에 쓰는지 버튼에 적는다. */
@Composable
private fun WriteButton(selected: LocalDate, today: LocalDate, onClick: () -> Unit, modifier: Modifier) {
    val text = when {
        selected == today -> stringResource(R.string.write_today)
        selected.year == today.year -> stringResource(R.string.write_on, selected.format(R.string.date_short))
        else -> stringResource(R.string.write_on, selected.format(R.string.date_short_with_year))
    }
    // Scaffold가 오른쪽만 띄우므로, 글자가 커서 버튼이 화면만큼 넓어지면 왼쪽이 잘린다.
    Button(onClick, modifier.padding(start = BUTTON_MARGIN * 2), elevation = null) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}

/**
 * 목록을 위로 밀면 목록보다 먼저 달력을 줄이고, 아래로 당기면 목록이 맨 위에 닿은 뒤에 펼친다.
 * 던진 힘으로 목록이 맨 위에 닿았을 때는 펼치지 않는다. 첫 일기를 보려던 것일 수 있다.
 */
@Composable
private fun rememberFoldOnScroll(calendar: CalendarState, weekHeight: Float): NestedScrollConnection {
    val height by rememberUpdatedState(weekHeight)
    return remember(calendar) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0) drag(available, source) else Offset.Zero

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y > 0) drag(available, source) else Offset.Zero

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (available.y == 0f) {
                    // 천천히 놓았거나 달력을 옆으로 밀었다. 옆으로 던진 힘은 달을 넘기는 데 써야 하고,
                    // 달이 넘어가면서 이미 펼쳐지는 중이면 멈추거나 되돌리지 않는다.
                    calendar.settleIfIdle(height)
                    return Velocity.Zero
                }
                return if (calendar.settle(available.y, height)) available else Velocity.Zero
            }

            private fun drag(available: Offset, source: NestedScrollSource): Offset =
                if (source == NestedScrollSource.UserInput) {
                    Offset(0f, calendar.drag(available.y, height))
                } else {
                    Offset.Zero
                }
        }
    }
}

/** 마우스 휠, 화면 읽기 기능, 도중에 닫힌 화면처럼 손을 떼는 동작 없이 멈춰도 달력이 중간 높이로 남지 않게 한다. */
@Composable
private fun SettleWhenStopped(calendar: CalendarState, scroll: ScrollableState, weekHeight: Float) {
    val height by rememberUpdatedState(weekHeight)
    LaunchedEffect(calendar, scroll) {
        snapshotFlow { scroll.isScrollInProgress }.collect { if (!it) calendar.settleIfIdle(height) }
    }
}

/**
 * 목록과 날짜 줄에 보여줄 하루. 날짜를 바꾸면 새 일기를 읽을 때까지 앞의 것을 두어 깜빡이지 않게 한다.
 * 화면에 막 들어왔을 때는 선택한 날짜가 아닌 일기를 보여주지 않는다.
 */
@Composable
private fun rememberShownDay(loaded: DayEntries?, selected: LocalDate): DayEntries? {
    val last = remember { arrayOfNulls<DayEntries>(1) }
    if (loaded?.date == selected) last[0] = loaded
    return last[0]
}
