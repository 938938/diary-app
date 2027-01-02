package com.localdiary.app.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localdiary.app.R
import com.localdiary.app.data.Excerpt
import com.localdiary.app.data.FoundEntry
import com.localdiary.app.ui.DiaryIconButton
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.EntryRow
import com.localdiary.app.ui.HideKeyboard
import com.localdiary.app.ui.OnKeyboardHidden
import com.localdiary.app.ui.PREVIEW_LINES
import com.localdiary.app.ui.QuietMessage
import com.localdiary.app.ui.SIDE
import com.localdiary.app.ui.TopBarRow
import com.localdiary.app.ui.fullDate
import kotlinx.coroutines.delay
import java.time.LocalDate

/** 찾는 데 이보다 오래 걸리면 찾는 중이라고 알린다. */
private const val SLOW_MILLIS = 1_000L

private val CALENDAR_ICON = 20.dp
private val TOUCH_SIZE = 48.dp

/** 키보드를 내린 뒤에 할 일. 누를 때마다 다른 것이다. */
private class Departure(val next: () -> Unit)

/** 글자로 일기를 찾는 화면(설계 1.4). */
@Composable
fun SearchScreen(
    snackbar: SnackbarHostState,
    onRead: (uid: String) -> Unit,
    onShowDate: (LocalDate) -> Unit,
    onClose: () -> Unit,
    viewModel: SearchViewModel = viewModel(factory = SearchViewModel.Factory),
) {
    val result by viewModel.result.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onShown() }

    // 키보드가 남은 채 다음 화면으로 가면 거기서 내려가면서 화면이 흔들린다(R24).
    var leaving by remember { mutableStateOf<Departure?>(null) }
    fun leave(next: () -> Unit) {
        if (leaving == null) leaving = Departure(next)
    }
    leaving?.let { departure ->
        // 화면이 바뀌는 순간에 또 누르면 앞의 것을 비우자마자 다시 채워진다. 그때도 처음부터 다시 해야 비워진다.
        key(departure) {
            HideKeyboard {
                leaving = null
                departure.next()
            }
        }
    }
    BackHandler { leave(onClose) }

    DiaryScreen(
        snackbar = snackbar,
        topBar = { SearchBar(viewModel, enabled = leaving == null, onBack = { leave(onClose) }) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val query = viewModel.query
            // 앞 검색어의 결과를 지금 검색어의 결과로 오해하지 않도록 검색어가 같을 때만 보여준다.
            val shown = result?.takeIf { it.query == query }
            when {
                query.isEmpty() -> QuietMessage(stringResource(R.string.search_guide))
                shown == null -> SlowNotice(query)
                shown is SearchResult.Failed ->
                    Text(stringResource(R.string.load_failed), Modifier.padding(horizontal = SIDE, vertical = 16.dp))
                shown is SearchResult.Found && shown.entries.isEmpty() -> NothingFound(query)
                // 검색어가 바뀌면 목록이 사라졌다가 새로 생겨 첫 결과부터 보이고, 읽고 돌아오면 보던 자리에서 이어 본다.
                shown is SearchResult.Found ->
                    FoundList(
                        shown,
                        viewModel::onVisible,
                        onRead = { uid -> leave { onRead(uid) } },
                        onShowDate = { date -> leave { onShowDate(date) } },
                    )
            }
        }
    }
}

/** 뒤로 가기, 입력칸, 지우기. 입력칸은 아래의 선 하나로만 나타낸다. */
@Composable
private fun SearchBar(viewModel: SearchViewModel, enabled: Boolean, onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // 열렸을 때는 바로 입력할 수 있게 한다. 다시 만들어진 화면은 그전에 입력하고 있었을 때만 키보드를 올린다.
    var typing by rememberSaveable { mutableStateOf(true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val startTyping = remember { typing }
    LaunchedEffect(Unit) { if (startTyping) focus.requestFocus() }
    val focusManager = LocalFocusManager.current
    OnKeyboardHidden { focusManager.clearFocus() }

    Column {
        TopBarRow {
            DiaryIconButton(R.drawable.ic_back, stringResource(R.string.back), onBack)
            val style = MaterialTheme.typography.bodyLarge
            val textColor = MaterialTheme.colorScheme.onSurface
            BasicTextField(
                state = viewModel.text,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .focusRequester(focus)
                    // 화면이 다시 만들어지며 없어질 때 선택이 풀린 것은 입력을 그만둔 것이 아니다.
                    .onFocusChanged { if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) typing = it.isFocused },
                // 나가는 중에 입력칸을 눌러 키보드를 다시 올리지 못하게 한다.
                enabled = enabled,
                inputTransformation = viewModel.inputLimit,
                textStyle = style.copy(color = textColor),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // 결과는 저절로 나오므로 키보드만 내려 결과를 넓게 보여준다.
                onKeyboardAction = { keyboard?.hide() },
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(textColor),
                decorator = { field ->
                    Box(Modifier.padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                        if (viewModel.text.text.isEmpty()) {
                            Text(
                                stringResource(R.string.search_hint),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                style = style,
                            )
                        }
                        field()
                    }
                },
            )
            if (viewModel.text.text.isNotEmpty()) {
                DiaryIconButton(R.drawable.ic_clear, stringResource(R.string.search_clear), enabled = enabled, onClick = {
                    viewModel.clear()
                    focus.requestFocus()
                    keyboard?.show()
                })
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = SIDE))
    }
}

@Composable
private fun SlowNotice(query: String) {
    var slow by remember(query) { mutableStateOf(false) }
    LaunchedEffect(query) {
        delay(SLOW_MILLIS)
        slow = true
    }
    if (slow) QuietMessage(stringResource(R.string.searching))
}

@Composable
private fun NothingFound(query: String) {
    val subject = stringResource(
        when (endsWithConsonant(query)) {
            true -> R.string.subject_after_consonant
            false -> R.string.subject_after_vowel
            null -> R.string.subject_unknown
        },
    )
    QuietMessage(
        stringResource(R.string.search_none, query.replace('\n', ' '), subject),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** 마지막 글자에 받침이 있는지. 한글이 아니면 읽는 법을 알 수 없어 `null`이다. */
internal fun endsWithConsonant(word: String): Boolean? =
    word.lastOrNull()?.takeIf { it in '가'..'힣' }?.let { (it - '가') % 28 != 0 }

@Composable
private fun FoundList(
    found: SearchResult.Found,
    onVisible: (IntRange) -> Unit,
    onRead: (uid: String) -> Unit,
    onShowDate: (LocalDate) -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.let { it.firstOrNull()?.index to it.lastOrNull()?.index } }
            .collect { (first, last) ->
                // 맨 위의 개수를 빼고 센다.
                if (first != null && last != null) onVisible((first - 1).coerceAtLeast(0)..(last - 1).coerceAtLeast(0))
            }
    }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item {
            Text(
                stringResource(R.string.search_count, found.entries.size),
                modifier = Modifier
                    .padding(start = SIDE, top = 12.dp, end = SIDE, bottom = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        itemsIndexed(found.entries, key = { _, entry -> entry.uid }) { index, entry ->
            FoundRow(entry, found.excerpts[entry], line = index > 0, onRead, onShowDate)
        }
    }
}

/** 날짜와 찾은 글자 주변의 글. 찾은 글자는 색을 구분하기 어려워도 알 수 있게 굵기도 다르게 한다. */
@Composable
private fun FoundRow(
    entry: FoundEntry,
    excerpt: Excerpt?,
    line: Boolean,
    onRead: (uid: String) -> Unit,
    onShowDate: (LocalDate) -> Unit,
) {
    EntryRow(line, onClick = { onRead(entry.uid) }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                fullDate(entry.date),
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.titleSmall,
            )
            GoToDateButton(entry.date, onClick = { onShowDate(entry.date) })
        }
        val mark = SpanStyle(color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
        Text(
            remember(excerpt, mark) {
                buildAnnotatedString {
                    append(excerpt?.text.orEmpty())
                    excerpt?.matches?.forEach { addStyle(mark, it.first, it.last + 1) }
                }
            },
            style = MaterialTheme.typography.bodyLarge,
            // 아직 읽지 못한 동안 세 줄의 자리를 두면, 되살린 화면의 보던 자리가 어긋나지 않는다.
            minLines = if (excerpt == null) PREVIEW_LINES else 1,
            maxLines = PREVIEW_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 메인에서 [date]를 보는 버튼. 누르는 자리는 위아래의 글과 여백에 겹치게 두고 높이를 차지하지 않아 결과가 길어지지 않는다. */
@Composable
private fun GoToDateButton(date: LocalDate, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .layout { measurable, _ ->
                val touch = TOUCH_SIZE.roundToPx()
                val button = measurable.measure(Constraints.fixed(touch, touch))
                val width = CALENDAR_ICON.roundToPx()
                layout(width, 0) { button.place((width - touch) / 2, -touch / 2) }
            }
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = TOUCH_SIZE / 2),
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_calendar),
            contentDescription = stringResource(R.string.search_go_to_date, fullDate(date)),
            modifier = Modifier.size(CALENDAR_ICON),
            tint = MaterialTheme.colorScheme.outline,
        )
    }
}
