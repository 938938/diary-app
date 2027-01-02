package com.localdiary.app.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localdiary.app.R
import com.localdiary.app.data.hasDiaryText
import com.localdiary.app.ui.DROPDOWN_START
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.DiaryTopBar
import com.localdiary.app.ui.DropdownLabel
import com.localdiary.app.ui.HideKeyboard
import com.localdiary.app.ui.LoseTextDialog
import com.localdiary.app.ui.SIDE
import com.localdiary.app.ui.fullDate
import java.time.LocalDate

@Composable
fun WriteScreen(
    snackbar: SnackbarHostState,
    /** 위젯을 눌렀다. 쓰던 글을 저장하고 닫거나 [onStay]를 부른다. */
    todayAsk: () -> Any?,
    onStay: (isSaveFailed: Boolean) -> Unit,
    onShowDate: (LocalDate) -> Unit,
    onClose: () -> Unit,
    viewModel: WriteViewModel = viewModel(factory = WriteViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editor = state.editor

    var choosingDate by rememberSaveable { mutableStateOf(false) }

    var left by remember { mutableStateOf(false) }
    fun leave() {
        if (left) return
        left = true
        // 닫기 전에 선택해야 메인에 오늘이 잠깐 보이지 않는다.
        state.showDate?.let(onShowDate)
        viewModel.onLeave()
        onClose()
    }

    val ask = todayAsk()
    if (ask != null) {
        LaunchedEffect(viewModel, ask) {
            choosingDate = false
            if (!viewModel.makeWayForToday()) onStay(viewModel.hasOtherThanToday)
        }
    }

    BackHandler(onBack = viewModel::saveAndClose)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.onHidden()
        // 키보드를 기다리던 중에 앱이 가려지면 바로 닫는다. 그대로 두고 시스템이 앱을 끝내면 이미 저장한 글의 쓰기 화면이 되살아난다.
        if (state.closed) leave()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onShown() }
    // 키보드가 남은 채 다음 화면으로 가면 거기서 내려가면서 화면이 흔들린다(R24).
    if (state.closed) HideKeyboard(then = ::leave)

    DiaryScreen(
        snackbar = snackbar,
        topBar = {
            DiaryTopBar(onBack = viewModel::saveAndClose) {
                if (editor != null) {
                    val hasText by remember(editor) { derivedStateOf { hasDiaryText(editor.text.text) } }
                    DiaryTextButton(stringResource(R.string.cancel), viewModel::cancel, enabled = !state.busy)
                    DiaryTextButton(
                        stringResource(R.string.save),
                        viewModel::saveAndClose,
                        enabled = hasText && !state.busy,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) { padding ->
        if (editor != null) {
            Column(Modifier.padding(padding).padding(horizontal = SIDE)) {
                DropdownLabel(
                    fullDate(editor.date),
                    MaterialTheme.typography.titleMedium,
                    actionLabel = stringResource(R.string.change_date),
                    onClick = { choosingDate = true },
                    // 누르는 곳은 글자보다 넓지만 글자는 아래의 글과 왼쪽을 맞춘다.
                    modifier = Modifier.padding(bottom = 4.dp).offset(x = -DROPDOWN_START),
                )
                EditorField(editor, viewModel, enabled = !state.closed)
            }
        }
    }

    if (choosingDate && editor != null && !state.closed) {
        DatePicker(
            selected = editor.date,
            time = viewModel.time,
            watchCounts = viewModel::watchCounts,
            onPick = {
                choosingDate = false
                viewModel.changeDate(it)
            },
            onDismiss = { choosingDate = false },
        )
    }

    if (state.askDiscard) {
        LoseTextDialog(
            question = stringResource(R.string.discard_question),
            keep = stringResource(R.string.discard_keep),
            lose = stringResource(R.string.discard),
            onKeep = viewModel::keepWriting,
            onLose = viewModel::discardAndClose,
        )
    }
}

/** 남은 자리를 모두 차지하고 안에서 스크롤한다. 글이 길어도 위의 날짜는 그대로 보인다. */
@Composable
private fun EditorField(editor: Editor, viewModel: WriteViewModel, enabled: Boolean) {
    val focus = remember { FocusRequester() }
    val textColor = MaterialTheme.colorScheme.onSurface
    LaunchedEffect(editor) { focus.requestFocus() }
    BasicTextField(
        state = editor.text,
        modifier = Modifier.fillMaxSize().focusRequester(focus),
        // 나가는 중에 입력칸을 눌러 키보드를 다시 올리지 못하게 한다.
        enabled = enabled,
        inputTransformation = viewModel.inputLimit,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
        cursorBrush = SolidColor(textColor),
    )
}
