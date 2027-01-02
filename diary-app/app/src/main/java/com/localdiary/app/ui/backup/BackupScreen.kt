package com.localdiary.app.ui.backup

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localdiary.app.R
import com.localdiary.app.data.BackupFailure
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.RestoreFailure
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.DiaryTopBar
import com.localdiary.app.ui.SIDE
import com.localdiary.app.ui.format
import com.localdiary.app.ui.theme.LocalDisabledTextColor
import java.io.File
import java.time.Instant
import java.time.ZonedDateTime

private const val BACKUP_TYPE = "application/json"

/** 일기를 파일로 내보내고 다시 가져오는 화면(설계 1.5). 파일의 위치는 폰의 파일 창에서 사용자가 고른다. */
@Composable
fun BackupScreen(
    snackbar: SnackbarHostState,
    isOnTop: () -> Boolean,
    isLeaving: () -> Boolean,
    onClose: () -> Unit,
    viewModel: BackupViewModel = viewModel(factory = BackupViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val info by viewModel.info.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val working = state is BackupState.Working

    // 파일 창이나 보내기 창을 열고 있다. 이때 또 열거나 화면을 나가면, 파일을 골라도 받을 곳이 없어 빈 파일만 남는다.
    var picking by remember { mutableStateOf(false) }
    // 결과 없이 돌아와도 풀린다. 화면의 것을 쓰면 화면이 나타나는 중에 눌렀을 때 파일 창이 뜨기도 전에 풀린다.
    val activity = LocalActivity.current!!
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, activity as LifecycleOwner) { picking = false }
    // 파일 창을 보는 사이에 시스템이 앱을 끝내도, 되살아난 화면이 고른 파일을 받는다.
    val create = rememberLauncherForActivityResult(CreateDocument(BACKUP_TYPE)) { file ->
        picking = false
        if (file != null) viewModel.backUp(file)
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { file ->
        picking = false
        if (file != null) viewModel.check(file)
    }
    fun <T> pick(launcher: ManagedActivityResultLauncher<T, *>, input: T) {
        if (picking || !isOnTop()) return
        try {
            launcher.launch(input)
            picking = true
        } catch (e: ActivityNotFoundException) {
            viewModel.tellNoPicker()
        }
    }
    fun send(copy: File) {
        if (picking || !isOnTop()) return
        val uri = viewModel.uriOf(copy) ?: return
        try {
            // 어느 앱을 골랐는지 묻지 않는다. 골랐다고 보낸 것은 아니다(A30).
            activity.startActivity(Intent.createChooser(sendRequest(uri), null))
            picking = true
        } catch (e: ActivityNotFoundException) {
            viewModel.tellNoReceiver()
        }
    }

    val close = {
        if (!working && !picking) {
            // 결과를 보고 나갔으면 다음에 열 때는 보여주지 않는다.
            viewModel.dismiss()
            onClose()
        }
    }
    BackHandler(onBack = close)

    DiaryScreen(
        snackbar = snackbar,
        topBar = { DiaryTopBar(onBack = close, title = stringResource(R.string.backup), canGoBack = !working) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)
                .padding(start = SIDE, top = 8.dp, end = SIDE, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.backup_about), style = MaterialTheme.typography.bodyLarge)
            MakeButton(
                enabled = !working && (info as? BackupInfo.Loaded)?.count?.isEmpty == false,
                onClick = { pick(create, now(viewModel).format(resources, R.string.backup_file_name)) },
            )
            BackupStatus(state, onSend = ::send)
            Info(info, viewModel)
            OutlineButton(
                stringResource(R.string.import_backup),
                Modifier.padding(top = 20.dp),
                enabled = !working,
                // 파일 앱에 따라 .json이 다른 종류로 표시되어 고를 수 없게 되는 일이 있어 모두 보여준다.
                onClick = { pick(open, arrayOf("*/*")) },
            )
            RestoreStatus(state)
            Quiet(stringResource(R.string.import_about))
        }
    }

    // 위젯을 눌러 나가면 답하지 않은 것이므로 돌아왔을 때 다시 묻는다.
    (state as? BackupState.Confirm)?.takeUnless { isLeaving() }?.let { AskToMerge(it, viewModel) }
}

private fun now(viewModel: BackupViewModel): ZonedDateTime =
    Instant.ofEpochMilli(viewModel.time.now()).atZone(viewModel.time.zone())

/** [uri]의 읽기 권한만 준다. 권한은 `ClipData`에 든 주소에 붙고, 받는 앱은 대개 `EXTRA_STREAM`을 읽는다. */
private fun sendRequest(uri: Uri): Intent = Intent(Intent.ACTION_SEND)
    .setType(BACKUP_TYPE)
    .putExtra(Intent.EXTRA_STREAM, uri)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    .apply { clipData = ClipData(null, arrayOf(BACKUP_TYPE), ClipData.Item(uri)) }

@Composable
private fun MakeButton(enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick,
        Modifier.fillMaxWidth().padding(top = 12.dp),
        enabled = enabled,
        elevation = null,
        colors = ButtonDefaults.buttonColors(
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContentColor = LocalDisabledTextColor.current,
        ),
    ) { Text(stringResource(R.string.backup_make)) }
}

@Composable
private fun OutlineButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick,
        modifier.fillMaxWidth(),
        enabled = enabled,
        border = BorderStroke(
            1.dp,
            if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContentColor = LocalDisabledTextColor.current,
        ),
    ) { Text(text) }
}

/** 마지막 백업, 일기의 수, 암호로 잠기지 않는다는 안내. */
@Composable
private fun Info(info: BackupInfo, viewModel: BackupViewModel) {
    val count = when (info) {
        BackupInfo.Loading -> ""
        BackupInfo.Failed -> stringResource(R.string.load_failed)
        is BackupInfo.Loaded -> {
            val last = info.lastBackupAt?.let {
                val date = Instant.ofEpochMilli(it).atZone(viewModel.time.zone())
                stringResource(R.string.backup_last, date.format(R.string.date_short_with_year))
            } ?: stringResource(R.string.backup_never)
            val now = if (info.count.isEmpty) {
                stringResource(R.string.backup_nothing)
            } else {
                stringResource(R.string.backup_count, info.count.entries, info.count.trashed)
            }
            last + "\n" + now
        }
    }
    if (count.isNotEmpty()) Quiet(count)
    Quiet(stringResource(R.string.backup_not_locked))
}

@Composable
private fun BackupStatus(state: BackupState, onSend: (File) -> Unit) {
    when (state) {
        BackupState.Working(restoring = false) -> Progress(stringResource(R.string.backup_working))
        is BackupState.BackedUp -> {
            Outcome(
                if (state.count.trashed == 0) {
                    stringResource(R.string.backup_done, state.count.entries)
                } else {
                    stringResource(R.string.backup_done_with_trash, state.count.entries, state.count.trashed)
                },
            )
            val copy = state.toShare
            if (copy == null) {
                Outcome(stringResource(R.string.share_not_ready), isError = true)
            } else {
                Quiet(stringResource(R.string.share_warning))
                OutlineButton(stringResource(R.string.share), onClick = { onSend(copy) })
            }
        }
        is BackupState.BackupFailed -> Outcome(failureText(state.reason), isError = true)
        else -> Unit
    }
}

@Composable
private fun RestoreStatus(state: BackupState) {
    when (state) {
        BackupState.Working(restoring = true) -> Progress(stringResource(R.string.import_working))
        is BackupState.Restored -> Outcome(
            with(state.result) { stringResource(R.string.import_done, added, updated, revived, unchanged) },
        )
        is BackupState.RestoreFailed -> Outcome(
            reasonText(LocalResources.current, state.reason) + "\n" + stringResource(R.string.import_nothing_changed),
            isError = true,
        )
        else -> Unit
    }
}

@Composable
private fun failureText(reason: BackupFailure): String = when (reason) {
    BackupFailure.Unknown -> stringResource(R.string.backup_failed)
    BackupFailure.DiaryDamaged -> stringResource(R.string.damage_found)
    BackupFailure.TooLarge -> stringResource(R.string.backup_too_large)
    is BackupFailure.BadEntry -> stringResource(
        if (reason.trashed) R.string.backup_bad_entry_in_trash else R.string.backup_bad_entry,
        reason.date.format(R.string.date_short_with_year),
    )
}

private fun reasonText(resources: Resources, reason: RestoreFailure): String = when (reason) {
    RestoreFailure.NotBackup -> resources.getString(R.string.import_not_backup)
    RestoreFailure.Damaged -> resources.getString(R.string.import_damaged)
    RestoreFailure.NewerVersion -> resources.getString(R.string.import_newer)
    is RestoreFailure.BadEntry -> resources.getString(R.string.import_bad_entry, reason.number)
    RestoreFailure.TooLarge -> resources.getString(R.string.import_too_large)
    RestoreFailure.CannotOpen -> resources.getString(R.string.import_cannot_open)
    RestoreFailure.NotSaved -> resources.getString(R.string.import_failed)
    RestoreFailure.DiaryDamaged -> resources.getString(R.string.damage_found)
}

@Composable
private fun Progress(text: String) = Status {
    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

/** 끝난 일의 결과. 오류는 색 대신 느낌표로 구분한다(설계 1.8). */
@Composable
private fun Outcome(text: String, isError: Boolean = false) = Status {
    if (isError) Icon(painterResource(R.drawable.ic_error), contentDescription = null)
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

/** 글자가 크면 화면 밖에 놓일 수 있어, 새로 나타날 때 보이는 곳까지 화면을 민다. */
@Composable
private fun Status(content: @Composable () -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(requester) { requester.bringIntoView() }
    Row(
        Modifier.fillMaxWidth().bringIntoViewRequester(requester).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun Quiet(text: String) =
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun AskToMerge(confirm: BackupState.Confirm, viewModel: BackupViewModel) {
    val context = LocalContext.current
    val count = confirm.count
    val sentences = listOfNotNull(
        confirm.exportedAt?.let {
            val madeAt = Instant.ofEpochMilli(it).atZone(viewModel.time.zone())
            val time = madeAt.format(if (DateFormat.is24HourFormat(context)) R.string.time_24 else R.string.time_12)
            stringResource(R.string.import_made_at, madeAt.format(R.string.date_short_with_year), time)
        },
        if (count.trashed == 0) {
            stringResource(R.string.import_holds, count.entries)
        } else {
            stringResource(R.string.import_holds_with_trash, count.entries, count.trashed)
        },
        stringResource(R.string.import_question),
    )
    AlertDialog(
        onDismissRequest = viewModel::dismiss,
        text = {
            Text(
                sentences.joinToString(" "),
                Modifier.verticalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
            )
        },
        confirmButton = { Button(onClick = viewModel::restore, elevation = null) { Text(stringResource(R.string.import_merge)) } },
        dismissButton = { DiaryTextButton(stringResource(R.string.cancel), viewModel::dismiss) },
    )
}
