package com.localdiary.app.ui.editor

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localdiary.app.R
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.DropdownLabel
import com.localdiary.app.ui.format
import com.localdiary.app.ui.home.CalendarState
import com.localdiary.app.ui.home.CalendarView
import com.localdiary.app.ui.home.DaySizes
import com.localdiary.app.ui.home.MonthChooser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import java.time.LocalDate
import java.time.YearMonth

/** 창과 화면 끝 사이. */
private val MARGIN = 12.dp

/** 창 안의 여백. */
private val INSET = 12.dp

/** 날짜 칸 하나의 너비가 48dp가 되는 창의 너비. 화면이 좁으면 칸도 좁아진다. */
private val MAX_WIDTH = 48.dp * 7 + INSET * 2

/** 한 달은 여섯 주를 넘지 않는다. */
private const val MAX_WEEKS = 6f

/** 일기의 날짜를 고르는 창(R17). 날짜를 누르면 바로 [onPick]을 부른다. 연·월을 누르면 창 안에서 달 고르기로 바뀐다. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun DatePicker(
    selected: LocalDate,
    time: DiaryTime,
    watchCounts: (YearMonth) -> Flow<Map<LocalDate, Int>>,
    onPick: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val home = YearMonth.from(selected)
    val calendar = rememberSaveable(saver = calendarSaver(home)) { CalendarState(home, home, folded = false) }
    val today by remember { time.watchToday() }.collectAsStateWithLifecycle(time.today())
    val counts by remember(calendar) { snapshotFlow { calendar.month }.flatMapLatest(watchCounts) }
        .collectAsStateWithLifecycle(emptyMap())
    var choosingMonth by rememberSaveable { mutableStateOf(false) }
    var calendarHeight by rememberSaveable { mutableIntStateOf(0) }

    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        LeaveKeyboardAlone()
        BackHandler(enabled = choosingMonth) { choosingMonth = false }
        val title = stringResource(R.string.change_date)
        Surface(
            modifier = Modifier.padding(MARGIN).widthIn(max = MAX_WIDTH).semantics { paneTitle = title },
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(Modifier.padding(INSET), horizontalAlignment = Alignment.End) {
                // 화면이 낮으면 위쪽이 안에서 스크롤된다. [닫기]는 늘 보인다.
                val content = Modifier.weight(1f, fill = false)
                if (choosingMonth) {
                    MonthChooser(
                        viewed = calendar.month,
                        thisMonth = YearMonth.from(today),
                        onPick = {
                            choosingMonth = false
                            calendar.jumpTo(it)
                        },
                        modifier = content,
                        // 달력과 달 고르기를 오갈 때 창의 크기가 바뀌지 않게 한다.
                        minHeight = with(LocalDensity.current) { calendarHeight.toDp() },
                    )
                } else {
                    Column(
                        content.verticalScroll(rememberScrollState()).onSizeChanged { calendarHeight = it.height },
                        horizontalAlignment = Alignment.Start,
                    ) {
                        DropdownLabel(
                            calendar.month.format(R.string.month),
                            MaterialTheme.typography.titleMedium,
                            actionLabel = stringResource(R.string.choose_month),
                            onClick = { choosingMonth = true },
                        )
                        PickerCalendar(calendar, selected, today, counts, onPick)
                    }
                }
                DiaryTextButton(stringResource(R.string.close), onDismiss)
            }
        }
    }
}

/** 메인과 같은 달력. 달을 넘길 때 창의 크기가 바뀌지 않도록 늘 여섯 주만큼 자리를 둔다. */
@Composable
private fun PickerCalendar(
    calendar: CalendarState,
    selected: LocalDate,
    today: LocalDate,
    counts: Map<LocalDate, Int>,
    onPick: (LocalDate) -> Unit,
) {
    LaunchedEffect(calendar) { calendar.keepMonthAligned() }
    BoxWithConstraints {
        val density = LocalDensity.current
        CalendarView(
            calendar = calendar,
            selected = selected,
            today = today,
            counts = counts,
            sizes = remember(maxWidth, density) { DaySizes.of(maxWidth / 7, density) },
            onSelect = onPick,
            hideIfLow = false,
            weeks = { MAX_WEEKS },
        )
    }
}

/** 화면이 다시 만들어져도 보던 달이 남는다. */
private fun calendarSaver(home: YearMonth) = Saver<CalendarState, String>(
    save = { it.month.toString() },
    restore = { CalendarState(YearMonth.parse(it), home, folded = false) },
)

/** 창에는 글자를 넣을 곳이 없다. 키보드와 상관없는 창이라고 알려, 키보드가 오르내려도 창이 따라 움직이지 않게 한다. */
@Composable
private fun LeaveKeyboardAlone() {
    val window = (LocalView.current.parent as DialogWindowProvider).window
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        onDispose { }
    }
}
