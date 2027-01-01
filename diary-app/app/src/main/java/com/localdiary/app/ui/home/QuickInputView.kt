package com.localdiary.app.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.localdiary.app.R
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.HideKeyboard
import com.localdiary.app.ui.LoseTextDialog
import com.localdiary.app.ui.SIDE

/** 입력칸은 글에 맞춰 이만큼까지 늘어난다. 더 길면 안에서 스크롤한다. */
private const val MAX_LINES = 8

private val FIELD_PADDING = 12.dp

/** 입력칸이 [lines]줄일 때의 높이. */
@Composable
fun inputHeight(lines: Int): Dp =
    with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() } * lines + FIELD_PADDING * 2

/** 목록의 맨 위에 놓는 바로 입력칸. [input]이 없으면 밀고 있는 옆 날짜라서 모양만 그린다. */
@Composable
fun InputItem(input: QuickInput?, maxHeight: () -> Int) {
    Column(Modifier.padding(horizontal = SIDE)) {
        if (input == null) {
            Box(Modifier.padding(vertical = FIELD_PADDING).clearAndSetSemantics { }) { Hint() }
        } else {
            InputField(
                input,
                // 키보드가 올라와 낮아진 화면에서도 커서가 있는 줄이 보이게 한다.
                Modifier.layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(maxHeight = maxHeight()))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                },
            )
        }
        HorizontalDivider()
    }
}

@Composable
private fun InputField(input: QuickInput, modifier: Modifier) {
    val textColor = MaterialTheme.colorScheme.onSurface
    // 선택된 채 사라지면 선택이 풀렸다는 알림이 오지 않는다.
    DisposableEffect(input) { onDispose { input.onFocus(false) } }
    BasicTextField(
        state = input.text,
        modifier = modifier
            .fillMaxWidth()
            // 글을 쓰다가 입력칸 안에서 옆으로 움직인 손가락이 날짜를 바꾸지 않게 한다.
            .draggable(rememberDraggableState { }, Orientation.Horizontal, enabled = input.typing)
            .onFocusChanged { input.onFocus(it.isFocused) },
        enabled = !input.closing,
        inputTransformation = input.inputLimit,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
        cursorBrush = SolidColor(textColor),
        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = MAX_LINES),
        decorator = { field ->
            Box(Modifier.padding(vertical = FIELD_PADDING)) {
                if (input.text.text.isEmpty()) Hint()
                field()
            }
        },
    )
}

@Composable
private fun Hint() {
    Text(
        stringResource(R.string.write_here),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** 입력하는 동안 키보드 바로 위에, 키보드가 없으면 화면 아래에 있는 버튼 줄(D21). */
@Composable
fun InputBar(input: QuickInput, onWiden: () -> Unit, onSave: () -> Unit) {
    Row(
        modifier = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        DiaryTextButton(stringResource(R.string.cancel), input::cancel, enabled = input.canCancel)
        DiaryTextButton(stringResource(R.string.write_wide), onWiden, enabled = input.canCancel)
        DiaryTextButton(stringResource(R.string.save), onSave, enabled = input.canSave, fontWeight = FontWeight.Bold)
    }
}

/** 입력칸에 딸린 동작: 뒤로 가기, 키보드 내리기, 버릴지 묻는 창. */
@Composable
fun InputEffects(input: QuickInput, onBack: () -> Unit) {
    BackHandler(enabled = input.active, onBack)

    DisposableEffect(input) {
        input.onReturned()
        onDispose { input.onGone() }
    }
    // 메인이 다 사라지기 전에 돌아오면 위의 효과가 다시 실행되지 않는다.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { input.onReturned() }

    val focus = LocalFocusManager.current
    if (input.closing) {
        LaunchedEffect(input) { focus.clearFocus() }
        HideKeyboard(then = input::onKeyboardHidden)
    }

    // 글이 없는 채 키보드가 내려가면 입력을 그만둔 것으로 본다. 다 내려간 뒤에 쓰기 버튼이 돌아온다.
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(input, density) {
        var wasShown = false
        snapshotFlow { keyboard.getBottom(density) > 0 }.collect { shown ->
            if (wasShown && !shown && input.canStop) focus.clearFocus()
            wasShown = shown
        }
    }

    if (input.askDiscard) {
        LoseTextDialog(
            question = stringResource(R.string.discard_question),
            keep = stringResource(R.string.discard_keep),
            lose = stringResource(R.string.discard),
            onKeep = input::keepWriting,
            onLose = input::discard,
        )
    }
}
