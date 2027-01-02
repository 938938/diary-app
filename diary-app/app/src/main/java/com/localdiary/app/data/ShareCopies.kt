package com.localdiary.app.data

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.time.Duration

/**
 * 다른 앱으로 보내는 백업 파일의 사본(R32, 설계 5장). 암호로 잠기지 않은 일기이므로 오래 두지 않는다.
 * 만들 때마다 새 폴더를 써서 앞서 넘긴 주소의 내용이 바뀌지 않는다. [uriOf] 말고는 메인 스레드에서 부르지 않는다.
 */
class ShareCopies(
    private val context: Context,
    private val time: DiaryTime,
    /** 백업을 만든 시각으로 짓는 파일 이름. */
    private val nameOf: (madeAt: Long) -> String,
    private val write: (File, ByteArray) -> Unit = File::writeBytes,
) {
    /** res/xml/share_paths.xml에 적은 폴더와 같아야 한다. 휴대폰이 필요하면 지울 수 있게 캐시에 둔다. */
    private val root get() = File(context.cacheDir, "share")

    /** 다시 읽어 [bytes]와 똑같은 사본만 돌려준다. 만들지 못하면 쓰다 만 것을 지우고 `null`이다. 던지지 않는다. */
    @Synchronized
    fun make(bytes: ByteArray, madeAt: Long): File? {
        removeOld()
        folders().dropLast(1).forEach { it.deleteRecursively() }
        val number = (folders().lastOrNull()?.let(::numberOf) ?: 0) + 1
        val folder = File(root, "$number-${time.now()}")
        try {
            if (!folder.mkdirs()) throw IOException()
            val copy = File(folder, nameOf(madeAt))
            write(copy, bytes)
            if (copy.inputStream().use { it.hasExactly(bytes) }) return copy
            throw IOException()
        } catch (e: Exception) {
            failed(e)
        } catch (e: OutOfMemoryError) {
            failed(e)
        }
        folder.deleteRecursively()
        return null
    }

    /** 만든 지 24시간이 지난 것을 지운다. 폰 시계가 바뀌어 만든 때가 24시간 넘게 앞서 있는 것도 지운다. 지우지 못해도 던지지 않는다. */
    @Synchronized
    fun removeOld() {
        val now = time.now()
        for (folder in root.listFiles().orEmpty()) {
            val madeAt = folder.name.substringAfter('-', "").toLongOrNull()
            if (madeAt == null || now - madeAt !in -KEEP_MILLIS until KEEP_MILLIS) folder.deleteRecursively()
        }
    }

    /** 다른 앱에 넘길 주소. 사본이 없어졌으면 `null`이다. */
    fun uriOf(copy: File): Uri? =
        if (copy.isFile) FileProvider.getUriForFile(context, "${context.packageName}.share", copy) else null

    /** 만든 차례대로. 폰 시계가 바뀌어도 차례가 섞이지 않게 시각이 아니라 번호를 본다. */
    private fun folders(): List<File> = root.listFiles().orEmpty().sortedBy(::numberOf)

    private fun numberOf(folder: File): Long = folder.name.substringBefore('-').toLongOrNull() ?: 0

    private fun failed(e: Throwable) {
        Log.e("Diary", "보낼 사본을 만들지 못함: ${e.javaClass.name}")
    }

    private companion object {
        val KEEP_MILLIS = Duration.ofHours(24).toMillis()
    }
}
