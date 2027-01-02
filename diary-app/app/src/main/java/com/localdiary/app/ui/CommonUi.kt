package com.localdiary.app.ui

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.localdiary.app.R
import com.localdiary.app.data.MAX_ENTRY_LENGTH
import com.localdiary.app.ui.theme.LocalDisabledTextColor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale

/** 키보드가 내려가기를 기다리는 가장 긴 시간. 앞뒤로 화면을 그리는 시간까지 더해 0.5초를 넘지 않게 한다. */
private const val KEYBOARD_MILLIS = 400L

/** 목록에서 일기 하나를 보여주는 줄 수(R20). */
const val PREVIEW_LINES = 3

/** 글과 화면 양옆 사이. */
val SIDE = 20.dp

/** 모든 화면의 뼈대. 상태 표시줄, 화면 잘린 곳, 키보드를 피해 내용을 놓는다. */
@Composable
fun DiaryScreen(
    snackbar: SnackbarHostState,
    topBar: @Composable () -> Unit = {},
    floatingButton: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = topBar,
        bottomBar = bottomBar,
        snackbarHost = { NoticeHost(snackbar) },
        floatingActionButton = floatingButton,
        contentWindowInsets = WindowInsets.safeDrawing,
        content = content,
    )
}

/** 모든 화면의 맨 윗줄. */
@Composable
fun TopBarRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** 왼쪽에 뒤로 가기와 [title], 오른쪽에 글자 버튼을 둔 맨 윗줄. */
@Composable
fun DiaryTopBar(
    onBack: () -> Unit,
    title: String = "",
    canGoBack: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopBarRow {
        DiaryIconButton(R.drawable.ic_back, stringResource(R.string.back), onBack, enabled = canGoBack)
        if (title.isEmpty()) {
            Spacer(Modifier.weight(1f))
        } else {
            Text(
                title,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        }
        actions()
    }
}

/** 그림만 있는 버튼. [description]은 화면 읽기 기능이 읽는다. */
@Composable
fun DiaryIconButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(disabledContentColor = LocalDisabledTextColor.current),
    ) {
        Icon(painterResource(icon), contentDescription = description)
    }
}

/** 테두리 없는 글자 버튼. */
@Composable
fun DiaryTextButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface,
    fontWeight: FontWeight? = null,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = color,
            disabledContentColor = LocalDisabledTextColor.current,
        ),
    ) {
        Text(text, fontWeight = fontWeight)
    }
}

/** [DropdownLabel]의 왼쪽 끝과 글자 사이. */
val DROPDOWN_START = 8.dp

/** 누르면 고르는 것이 나오는 글자. 옆에 작은 아래 화살표를 붙인다. 자리가 모자라면 글자를 줄인다. */
@Composable
fun DropdownLabel(
    text: String,
    style: TextStyle,
    actionLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = DROPDOWN_START, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            modifier = Modifier.weight(1f, fill = false),
            autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = style.fontSize),
            maxLines = 1,
            style = style,
        )
        Icon(painterResource(R.drawable.ic_expand), contentDescription = null)
    }
}

/**
 * 키보드를 내리고 다 내려가면 [then]을 한 번 부른다. 키보드가 없었으면 바로 부르고, 내려갔다는 신호가 오지 않아도 0.5초 안에 부른다.
 */
@Composable
fun HideKeyboard(then: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val insets = WindowInsets.ime
    val density = LocalDensity.current
    val done by rememberUpdatedState(then)
    LaunchedEffect(Unit) {
        keyboard?.hide()
        withTimeoutOrNull(KEYBOARD_MILLIS) { snapshotFlow { insets.getBottom(density) }.first { it == 0 } }
        done()
    }
}

/** 올라와 있던 키보드가 다 내려갈 때마다 [then]을 부른다. */
@Composable
fun OnKeyboardHidden(then: () -> Unit) {
    val insets = WindowInsets.ime
    val density = LocalDensity.current
    val done by rememberUpdatedState(then)
    LaunchedEffect(insets, density) {
        var wasShown = false
        snapshotFlow { insets.getBottom(density) > 0 }.collect { shown ->
            if (wasShown && !shown) done()
            wasShown = shown
        }
    }
}

/** 보여줄 일기가 없을 때 화면 가운데에 적는 안내. */
@Composable
fun QuietMessage(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.fillMaxWidth().padding(horizontal = SIDE, vertical = 32.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/**
 * 목록에서 누르면 열리는 일기 하나. [line]이면 위의 일기와 나누는 선을 긋는다.
 * [onLongClick]이 있으면 길게 누를 수도 있고, 화면 읽기 기능이 그 동작을 [longClickLabel]로 읽는다.
 */
@Composable
fun EntryRow(
    line: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column {
        if (line) HorizontalDivider(Modifier.padding(horizontal = SIDE))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onLongClick == null) {
                        Modifier.clickable(onClick = onClick)
                    } else {
                        // 진동도 여기서 낸다. 따로 부르면 두 번 울린다.
                        Modifier.combinedClickable(
                            onLongClickLabel = longClickLabel,
                            onLongClick = onLongClick,
                            onClick = onClick,
                        )
                    },
                )
                .padding(horizontal = SIDE, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

/**
 * 일기나 쓰던 글을 없애기 전에 묻는 창. 남기는 버튼을 채우고, 없애는 버튼은 빨간 글자로 둔다(설계 1.8).
 * [preview]는 무엇을 없애는지 알아보도록 질문 위에 한 줄로 보여줄 글이다.
 */
@Composable
fun LoseTextDialog(
    question: String,
    keep: String,
    lose: String,
    onKeep: () -> Unit,
    onLose: () -> Unit,
    preview: String? = null,
) {
    AlertDialog(
        onDismissRequest = onKeep,
        text = {
            // 화면이 낮고 글자가 크면 질문이 창보다 길다.
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
                if (preview != null) {
                    Text(
                        preview,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Text(question, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { Button(onClick = onKeep, elevation = null) { Text(keep) } },
        dismissButton = { DiaryTextButton(lose, onLose, color = MaterialTheme.colorScheme.error) },
    )
}

/** 예: 2027년 1월 15일 (금) */
@Composable
fun fullDate(date: LocalDate): String = date.format(R.string.date_full)

/** 날짜나 시각을 strings.xml에 적은 [pattern] 모양의 글자로 바꾼다. */
@Composable
fun TemporalAccessor.format(@StringRes pattern: Int): String = format(LocalResources.current, pattern)

fun TemporalAccessor.format(resources: Resources, @StringRes pattern: Int): String =
    DateTimeFormatter.ofPattern(resources.getString(pattern), Locale.KOREAN).format(this)

/** 쓰기 화면과 바로 입력칸의 입력 제한. [locked]이면 아무것도 받지 않고, 너무 긴 입력은 잘라 넣지 않고 통째로 거부한다. */
fun entryInputLimit(notices: Notices, locked: () -> Boolean) = InputTransformation {
    if (locked()) {
        revertAllChanges()
    } else if (length > MAX_ENTRY_LENGTH && length > originalText.length) {
        revertAllChanges()
        notices.error(R.string.too_long)
    }
}

/** 휴대폰 설정처럼 앱 밖에서 바뀌는 값. 화면이 다시 보일 때마다 새로 읽는다. */
@Composable
fun <T> rememberOnStart(read: () -> T): T {
    var value by remember { mutableStateOf(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { value = read() }
    return value
}
