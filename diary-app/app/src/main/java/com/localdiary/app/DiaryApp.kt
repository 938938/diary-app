package com.localdiary.app

import android.app.Application
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.CreationExtras
import com.localdiary.app.data.Backup
import com.localdiary.app.data.BackupFiles
import com.localdiary.app.data.DamageGuard
import com.localdiary.app.data.DeviceBackupFiles
import com.localdiary.app.data.DiaryDatabase
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.Salvage
import com.localdiary.app.data.Settings
import com.localdiary.app.data.ShareCopies
import com.localdiary.app.ui.Notices
import com.localdiary.app.ui.format
import com.localdiary.app.ui.theme.ThemeChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.time.Instant

/** 화면이 닫혀도 남아 있어야 하는 것을 모아 둔다. 테스트는 이 클래스를 상속해 시계를 바꾼다. */
open class DiaryApp : Application() {
    open val time = DiaryTime()
    val damage by lazy { DamageGuard(this, time) }
    val database by lazy { DiaryDatabase.open(this, damage) }
    val settings by lazy { Settings(this) }
    val theme by lazy { ThemeChoice(this, settings) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store by lazy { DiaryStore(database, settings, time, damage, scope) }
    open val salvage by lazy { Salvage(this, store, damage, time) }
    open val backupFiles: BackupFiles by lazy { DeviceBackupFiles(contentResolver) }
    open val copies by lazy { ShareCopies(this, time, ::backupFileName) }
    val backup by lazy { Backup(store, settings, backupFiles, copies, time, scope, awaitSalvage = salvage::await) }
    val notices = Notices(damaged = { damage.found.value && damage.textsSafe })

    /** 예: 일기백업-20270115-2130.json */
    fun backupFileName(madeAt: Long): String =
        Instant.ofEpochMilli(madeAt).atZone(time.zone()).format(resources, R.string.backup_file_name)
}

val CreationExtras.diaryApp: DiaryApp get() = this[APPLICATION_KEY] as DiaryApp
