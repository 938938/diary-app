package com.localdiary.app.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.DiaryTopBar
import com.localdiary.app.ui.LoseTextDialog
import com.localdiary.app.ui.fullDate
import java.time.LocalDate

@Composable
fun WriteScreen(
    snackbar: SnackbarHostState,
    onShowDate: (LocalDate) -> Unit,
    onClose: () -> Unit,
    viewModel: WriteViewModel = viewModel(factory = WriteViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editor = state.editor

    BackHandler(onBack = viewModel::saveAndClose)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onHidden() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onShown() }
    if (state.closed) {
        LaunchedEffect(Unit) {
            // 닫기 전에 선택해야 메인에 오늘이 잠깐 보이지 않는다.
            state.showDate?.let(onShowDate)
            onClose()
        }
    }

    DiaryScreen(
        snackbar = snackbar,
        topBar = {
            DiaryTopBar(onBack = viewModel::saveAndClose) {
                if (editor != null) {
                    val hasText by remember(editor) { derivedStateOf { editor.text.text.isNotBlank() } }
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
            Column(Modifier.padding(padding).padding(horizontal = 20.dp)) {
                Text(
                    fullDate(editor.date),
                    modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.titleSmall,
                )
                EditorField(editor, viewModel)
            }
        }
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
private fun EditorField(editor: Editor, viewModel: WriteViewModel) {
    val focus = remember { FocusRequester() }
    val textColor = MaterialTheme.colorScheme.onSurface
    LaunchedEffect(editor) { focus.requestFocus() }
    BasicTextField(
        state = editor.text,
        modifier = Modifier.fillMaxSize().focusRequester(focus),
        inputTransformation = viewModel.inputLimit,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
        cursorBrush = SolidColor(textColor),
    )
}
