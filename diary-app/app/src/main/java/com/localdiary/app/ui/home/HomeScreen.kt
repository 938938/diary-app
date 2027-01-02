package com.localdiary.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.localdiary.app.R
import com.localdiary.app.data.DamageNotice
import com.localdiary.app.data.Entry
import com.localdiary.app.data.ThemeMode
import com.localdiary.app.data.firstWrittenLine
import com.localdiary.app.ui.DiaryIconButton
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.DropdownLabel
import com.localdiary.app.ui.EntryRow
import com.localdiary.app.ui.LoseTextDialog
import com.localdiary.app.ui.PREVIEW_LINES
import com.localdiary.app.ui.QuietMessage
import com.localdiary.app.ui.Routes
import com.localdiary.app.ui.SIDE
import com.localdiary.app.ui.TopBarRow
import com.localdiary.app.ui.format
import com.localdiary.app.ui.fullDate
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

private val CALENDAR_SIDE = 8.dp

/** 쓰기 버튼과 화면 아래 사이(Scaffold가 정한 값), 쓰기 버튼과 마지막 일기 사이. */
private val BUTTON_MARGIN = 16.dp

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    snackbar: SnackbarHostState,
    isLeaving: () -> Boolean,
    onOpen: (Opening) -> Unit,
) {
    val calendar = viewModel.calendar
    val input = viewModel.input
    val today by viewModel.today.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val days by viewModel.days.collectAsStateWithLifecycle()
    val shown = rememberShownDate(viewModel.swipe, days)
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val needsBackup by viewModel.needsBackup.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val damage by viewModel.damageNotice.collectAsStateWithLifecycle()

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.followToday() }
    }
    // 밀던 중에 화면이 사라져도 두 날짜가 반씩 걸린 채 남지 않게 한다.
    DisposableEffect(viewModel) { onDispose { viewModel.swipe.stop() } }
    OpenWhenReady(viewModel, onOpen)
    InputEffects(input, onBack = viewModel::saveInput)

    DeleteDialog(viewModel, days[selected], isLeaving)
    // 창 두 개가 겹치지 않도록 지울지 답한 뒤에 알린다.
    damage?.takeIf { !isLeaving() && viewModel.opening == null && viewModel.askDelete == null }?.let { notice ->
        DamageDialog(
            notice,
            onRead = { viewModel.onDamageNoticeRead(notice) },
            onBackup = {
                viewModel.onDamageNoticeRead(notice)
                viewModel.open(Routes.BACKUP)
            },
        )
    }

    var buttonHeight by remember { mutableIntStateOf(0) }
    DiaryScreen(
        snackbar = snackbar,
        topBar = {
            MonthBar(
                calendar,
                selected,
                today,
                themeMode,
                isLeaving,
                onToday = viewModel::selectToday,
                onSearch = { viewModel.open(Routes.SEARCH) },
                onTrash = { viewModel.open(Routes.TRASH) },
                onBackup = { viewModel.open(Routes.BACKUP) },
                onTheme = viewModel::chooseTheme,
            )
        },
        floatingButton = {
            if (!input.active) {
                WriteButton(
                    selected,
                    today,
                    onClick = { viewModel.open(Routes.writeNew(selected)) },
                    Modifier.onSizeChanged { buttonHeight = it.height },
                )
            }
        },
        bottomBar = {
            if (input.active) InputBar(input, onWiden = viewModel::widenInput, onSave = viewModel::saveInput)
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
            val width = constraints.maxWidth.toFloat()
            val scroll = rememberFoldOnScroll(calendar, weekHeight)
            // 키보드와 버튼 줄, 내비게이션 막대가 가리는 높이.
            val covered = padding.calculateBottomPadding()
            val header = maxHeight - covered - inputHeight(lines = if (input.typing) 2 else 1)
            LaunchedEffect(calendar) { calendar.keepMonthAligned() }
            LaunchedEffect(calendar, input) {
                snapshotFlow { input.typing }.collect { if (it) calendar.collapse() }
            }
            LaunchedEffect(calendar) {
                snapshotFlow { calendar.mustExpand }.collect { if (it) calendar.expand() }
            }

            // 달력은 목록 안에 넣지 않는다. 넣으면 스크롤할 때 화면 밖으로 나간다(R19).
            Column(Modifier.fillMaxSize().nestedScroll(scroll)) {
                // 달력을 위아래로 밀어도 목록을 밀 때와 같다. 화면을 나눠 쓰면 펼친 달력이 목록을 다 가린다.
                val headerScroll = rememberScrollableState { 0f }
                SettleWhenStopped(calendar, headerScroll, weekHeight)
                Column(
                    Modifier.heightIn(max = header.coerceAtLeast(0.dp)).scrollable(headerScroll, Orientation.Vertical),
                ) {
                    CalendarView(
                        calendar = calendar,
                        selected = selected,
                        today = today,
                        counts = counts,
                        sizes = sizes,
                        onSelect = viewModel::select,
                        hideIfLow = input.typing,
                        // 자리가 모자라도 날짜 줄과 입력칸은 남긴다.
                        modifier = Modifier.weight(1f, fill = false).padding(horizontal = CALENDAR_SIDE),
                        above = { if (needsBackup) BackupNotice(onClick = { viewModel.open(Routes.BACKUP) }) },
                    )
                    DayStrip(viewModel.swipe, shown, width, viewModel::turnTo) { DateTitle(it, today) }
                }
                // 쓰기 버튼은 목록 위에 떠 있고, 버튼 줄과 키보드 뒤로는 목록이 들어가지 않는다. 그래야 커서가 가려지지 않는다.
                val bottom = if (input.active) 0.dp else covered + with(density) { buttonHeight.toDp() } + BUTTON_MARGIN * 2
                DayStrip(
                    viewModel.swipe,
                    shown,
                    width,
                    viewModel::turnTo,
                    Modifier.fillMaxSize().padding(bottom = if (input.active) covered else 0.dp),
                ) { date ->
                    days[date]?.let { day ->
                        val list = rememberListState(viewModel.restarts) { viewModel.moves }
                        SettleWhenStopped(calendar, list, weekHeight)
                        // 미는 동안 쓰던 글은 쓰던 날짜에만 보이고 옆 날짜에는 빈 입력칸이 보인다.
                        EntryList(
                            day,
                            list,
                            bottom = PaddingValues(bottom = bottom),
                            input = input.takeIf { date == viewModel.swipe.date },
                            onRead = { viewModel.open(Routes.read(it)) },
                            onAskDelete = { if (!isLeaving()) viewModel.askToDelete(date, it) },
                        )
                    }
                }
            }
        }
    }
}

/** 열어야 할 화면이 있으면 키보드가 내려간 뒤에 연다. 키보드가 남은 채 열면 다음 화면이 흔들린다(R24). */
@Composable
private fun OpenWhenReady(viewModel: HomeViewModel, onOpen: (Opening) -> Unit) {
    val opening = viewModel.opening
    if (opening != null && !viewModel.input.closing) {
        LaunchedEffect(opening) {
            viewModel.onOpened()
            onOpen(opening)
        }
    }
}

/** 연·월, `[오늘]`, 검색, `⋮`. 글자가 커서 자리가 모자라면 연·월을 줄여 버튼이 밀려나지 않게 한다. */
@Composable
private fun MonthBar(
    calendar: CalendarState,
    selected: LocalDate,
    today: LocalDate,
    themeMode: ThemeMode,
    isLeaving: () -> Boolean,
    onToday: () -> Unit,
    onSearch: () -> Unit,
    onTrash: () -> Unit,
    onBackup: () -> Unit,
    onTheme: (ThemeMode) -> Unit,
) {
    val month = calendar.month
    val thisMonth = YearMonth.from(today)
    var choosing by rememberSaveable { mutableStateOf(false) }
    // 다른 까닭으로 화면이 다시 만들어져도 창이 그대로 떠 있게 기억해 둔다.
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    if (isLeaving()) {
        SideEffect {
            choosing = false
            choosingTheme = false
            menuOpen = false
        }
    }
    TopBarRow {
        Row(Modifier.weight(1f).padding(start = SIDE - 16.dp), verticalAlignment = Alignment.CenterVertically) {
            MonthTitle(calendar, month, onClick = { choosing = true }, Modifier.weight(1f, fill = false))
            if (selected != today || month != thisMonth) DiaryTextButton(stringResource(R.string.today), onToday)
        }
        DiaryIconButton(R.drawable.ic_search, stringResource(R.string.search), onSearch)
        MoreMenu(menuOpen, { menuOpen = it }, onTrash, onBackup, onTheme = { choosingTheme = true })
    }
    if (choosing) {
        MonthPicker(
            viewed = month,
            thisMonth = thisMonth,
            onPick = {
                choosing = false
                calendar.jumpTo(it)
            },
            onDismiss = { choosing = false },
        )
    }
    if (choosingTheme) ThemeDialog(themeMode, onChoose = onTheme, onDismiss = { choosingTheme = false })
}

/** 가끔 쓰는 것을 모아 둔 메뉴(D14). 그림자를 쓰지 않으므로 얇은 선으로 바탕과 구분한다. */
@Composable
private fun MoreMenu(
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    onTrash: () -> Unit,
    onBackup: () -> Unit,
    onTheme: () -> Unit,
) {
    Box {
        DiaryIconButton(R.drawable.ic_more, stringResource(R.string.more), onClick = { onOpen(true) })
        DropdownMenu(
            expanded = open,
            onDismissRequest = { onOpen(false) },
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            for ((name, onClick) in listOf(R.string.trash to onTrash, R.string.backup to onBackup, R.string.theme to onTheme)) {
                DropdownMenuItem(
                    text = { Text(stringResource(name), style = MaterialTheme.typography.bodyLarge) },
                    onClick = {
                        onOpen(false)
                        onClick()
                    },
                )
            }
        }
    }
}

/** 누르면 다른 달을 고르는 창이 뜬다. 화면 읽기 기능으로는 달력을 펼치고 줄일 수도 있다. */
@Composable
private fun MonthTitle(calendar: CalendarState, month: YearMonth, onClick: () -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val expandLabel = stringResource(R.string.expand_calendar)
    val collapseLabel = stringResource(R.string.collapse_calendar)
    val folded = calendar.fold > 0.5f
    DropdownLabel(
        month.format(R.string.month),
        MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        actionLabel = stringResource(R.string.choose_month),
        onClick = onClick,
        modifier = modifier.semantics {
            heading()
            // 손가락으로 미는 동작을 할 수 없는 화면 읽기 기능에서 쓴다.
            if (folded) {
                expand(expandLabel) { scope.launch { calendar.expand() }; true }
            } else {
                collapse(collapseLabel) { scope.launch { calendar.collapse() }; true }
            }
        },
    )
}

/** 오래 백업하지 않았다는 안내 한 줄(R16). 닫는 버튼은 없고 백업하면 사라진다. 글자가 커서 한 줄에 안 들어가면 "백업하기"가 아래로 내려간다. */
@Composable
private fun BackupNotice(onClick: () -> Unit) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = SIDE - CALENDAR_SIDE, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.backup_overdue),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.backup_now), style = MaterialTheme.typography.bodyMedium)
            Icon(painterResource(R.drawable.ic_next), contentDescription = null, Modifier.size(18.dp))
        }
    }
}

/**
 * 목록에서 길게 누른 일기를 지울지 묻는 창(R33). [day]는 선택한 날짜의 일기이고, 아직 읽는 중이면 `null`이라 기다린다.
 * 그 일기가 목록에서 없어졌거나 메인을 떠나면 지우지 않고 닫는다. 돌아왔을 때 다시 뜨지 않게 물은 것도 잊는다.
 */
@Composable
private fun DeleteDialog(viewModel: HomeViewModel, day: DayEntries?, isLeaving: () -> Boolean) {
    val uid = viewModel.askDelete ?: return
    val entry = day?.entries?.find { it.uid == uid }
    if (isLeaving() || viewModel.opening != null || (day != null && entry == null)) {
        SideEffect { viewModel.keepEntry() }
    } else if (entry != null) {
        LoseTextDialog(
            question = stringResource(R.string.delete_question),
            keep = stringResource(R.string.delete_keep),
            lose = stringResource(R.string.delete),
            onKeep = viewModel::keepEntry,
            onLose = { viewModel.delete(uid) },
            preview = remember(entry.content) { firstWrittenLine(entry.content) },
        )
    }
}

/** 일기 파일이 망가졌다는 안내와 꺼내 온 일기의 수. 놓치면 일기가 까닭 없이 사라진 것으로 보이므로 버튼을 눌러야만 닫힌다. */
@Composable
private fun DamageDialog(notice: DamageNotice, onRead: () -> Unit, onBackup: () -> Unit) {
    AlertDialog(
        onDismissRequest = { },
        text = {
            Text(
                damageText(notice),
                Modifier.verticalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
            )
        },
        confirmButton = { Button(onClick = onBackup, elevation = null) { Text(stringResource(R.string.backup)) } },
        dismissButton = { DiaryTextButton(stringResource(R.string.confirm), onRead) },
    )
}

/** 필요한 말만 이어 붙인다. 모두 꺼냈다고는 하지 않는다(D38). */
@Composable
private fun damageText(notice: DamageNotice): String {
    val result = when (notice) {
        DamageNotice.Working -> return stringResource(R.string.salvage_working)
        DamageNotice.NotNow -> return stringResource(R.string.salvage_not_now)
        is DamageNotice.Done -> notice.result
    }
    if (result.isEmpty) return stringResource(R.string.damage_moved)
    val found = when {
        result.trashed == 0 -> stringResource(R.string.entry_count, result.entries)
        result.entries == 0 -> stringResource(R.string.salvage_only_trash, result.trashed)
        else -> stringResource(R.string.salvage_entries_and_trash, result.entries, result.trashed)
    }
    return listOfNotNull(
        stringResource(R.string.salvage_done, found),
        stringResource(if (result.isMissing) R.string.salvage_missing else R.string.salvage_look),
        if (result.known > 0) stringResource(R.string.salvage_known, result.known) else null,
        if (result.broken > 0) stringResource(R.string.salvage_broken, result.broken) else null,
        stringResource(R.string.salvage_back_up),
    ).joinToString(" ")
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

/**
 * 일기를 읽고 돌아오면 보던 자리에서 이어 보고, 그 사이에 선택한 날짜가 바뀌었으면 첫 일기부터 보여준다.
 * 화면은 날짜마다 자리를 기억해서, [moves]를 견주지 않으면 나중에 그 날짜를 다시 골랐을 때 예전 자리가 되살아난다.
 * 화면에 남아 있는 목록은 [restarts]가 바뀌면 첫 일기로 돌아간다.
 */
@Composable
private fun rememberListState(restarts: Int, moves: () -> Int): LazyListState = rememberSaveable(
    restarts,
    saver = Saver(
        save = { listOf(moves(), it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) },
        restore = { (savedAt, index, offset) -> if (savedAt == moves()) LazyListState(index, offset) else null },
    ),
) { LazyListState() }

@Composable
private fun EntryList(
    day: DayEntries,
    list: LazyListState,
    bottom: PaddingValues,
    input: QuickInput?,
    onRead: (uid: String) -> Unit,
    onAskDelete: (uid: String) -> Unit,
) {
    val height = remember { mutableIntStateOf(0) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().layout { measurable, constraints ->
            height.intValue = constraints.maxHeight
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        },
        state = list,
        contentPadding = bottom,
    ) {
        // 목록과 함께 올라가야 일기를 볼 자리가 넓다. 글은 ViewModel에 있어 화면 밖으로 나가도 그대로다.
        item(key = "input") { InputItem(input, maxHeight = { height.intValue }) }
        if (day.failed) {
            item { Text(stringResource(R.string.load_failed), Modifier.padding(horizontal = SIDE, vertical = 16.dp)) }
        } else if (day.entries.isEmpty()) {
            item { QuietMessage(stringResource(R.string.empty_day)) }
        }
        // 첫 일기 위에는 입력칸의 밑줄이 있다.
        itemsIndexed(day.entries, key = { _, entry -> entry.uid }) { index, entry ->
            EntryPreview(entry, line = index > 0, onRead, onAskDelete)
        }
    }
}

@Composable
private fun EntryPreview(
    entry: Entry,
    line: Boolean,
    onRead: (uid: String) -> Unit,
    onAskDelete: (uid: String) -> Unit,
) {
    EntryRow(
        line,
        onClick = { onRead(entry.uid) },
        onLongClick = { onAskDelete(entry.uid) },
        longClickLabel = stringResource(R.string.delete),
    ) {
        Text(
            entry.content,
            modifier = Modifier.fillMaxWidth(),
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
 * 목록과 날짜 줄의 가운데에 둘 날짜. 멀리 있는 날짜를 고르면 그날의 일기를 읽을 때까지 앞의 날짜를 두어 깜빡이지 않게 한다.
 * 화면에 막 들어왔거나 옆으로 밀고 있을 때는 아직 읽지 못했어도 선택한 날짜를 둔다.
 */
@Composable
private fun rememberShownDate(swipe: DaySwipe, loaded: Map<LocalDate, DayEntries>): LocalDate {
    val moving by remember(swipe) { derivedStateOf { swipe.offset != 0f } }
    val last = remember { arrayOf(swipe.date) }
    if (moving || swipe.date in loaded) last[0] = swipe.date
    return last[0]
}
