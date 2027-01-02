package com.localdiary.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.BackupEntry
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.BackupWriter
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val MAKE = "백업 파일 만들기"
private const val IMPORT = "백업 파일에서 복구하기"
private const val SEND = "다른 앱으로 보내기"
private const val WARNING = "받은 사람은 일기를 모두 읽을 수 있어요."
private const val NOT_READY = "다른 앱으로 보낼 준비는 하지 못했어요. 폰의 저장 공간을 확인해 주세요. 백업 파일은 잘 만들어졌어요."
private const val GONE = "보낼 파일이 없어졌어요. 백업 파일을 다시 만들어 주세요."
private const val DONE = "일기 1개를 백업했어요."

/** 백업 화면에서 다른 앱으로 보내기(R32, F16). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class ShareTest : HomeScreenTest() {
    private val file = Uri.parse("content://files/1")
    private val root = File(app.cacheDir, "share")
    private val resume = CountDownLatch(1)

    @After
    fun letGo() {
        resume.countDown()
        root.setWritable(true)
    }

    // 1: 언제 보이는지

    @Test
    fun `백업에 성공한 뒤에만 버튼과 안내가 함께 보이고 나갔다 오면 없다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            assertNoButton("하기 전")
            app.backupFiles.write = { throw IOException() }
            scenario.backUp()
            waitForText("백업하지 못했어요. 방금 만든 파일은 쓰지 말고 다시 백업해 주세요.")
            assertNoButton("실패")

            app.backupFiles.write = { uri ->
                check(resume.await(20, TimeUnit.SECONDS))
                app.backupFiles.defaultWrite(uri)
            }
            scenario.backUp()
            waitForText("백업하는 중이에요.")
            assertNoButton("하는 중")
            resume.countDown()
            waitForText(DONE)
            val places = listOf(MAKE, DONE, WARNING, SEND, "마지막 백업: 2027년 1월 15일\n지금 일기 1개, 휴지통 0개", IMPORT)
                .onEach { waitForText(it) }.map { compose.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot().top.value }
            assertEquals("놓인 차례", places.sorted(), places)

            scenario.pressBack()
            waitForHome()
            openBackup()
            assertNoButton("나갔다 옴")

            scenario.backUp()
            waitForText(SEND)
            scenario.import()
            waitForText("합치기")
            assertNoButton("복구를 시작함")
            click("합치기")
            waitForText("새로 추가 1개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
            assertNoButton("복구한 뒤")
        }
    }

    private fun assertNoButton(name: String) {
        compose.waitForIdle()
        assertFalse(name, exists(SEND) || exists(WARNING) || exists(NOT_READY))
    }

    // 2, 5: 보내는 요청

    @Test
    fun `누르면 저장한 파일과 같은 내용을 읽기 권한만 붙여 보내기 창으로 넘긴다`() {
        app.addEntry("2027-01-15", "일기")
        app.clock.set("2027-01-15T21:30")
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            click(SEND)
            val chooser = scenario.started().single()
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertEquals("새 작업으로 열지 않는다", 0, chooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            val sent = sentBy(chooser)
            assertEquals(Intent.ACTION_SEND, sent.action)
            assertEquals("application/json", sent.type)
            assertEquals("받는 사람, 제목, 본문을 넣지 않는다", setOf(Intent.EXTRA_STREAM), sent.extras!!.keySet())
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, sent.flags)
            val uri = streamOf(chooser)
            assertEquals("${app.packageName}.share", uri.authority)
            assertEquals("일기백업-20270115-2130.json", uri.lastPathSegment)
            assertArrayEquals(app.backupFiles.contents.getValue(file), read(uri))

            // 시스템은 보내기 창에 붙은 주소와 권한을 받는 앱에 넘긴다.
            val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, chooser.flags and grants)
            for (intent in listOf(chooser, sent)) {
                assertEquals(1, intent.clipData!!.itemCount)
                assertEquals(uri, intent.clipData!!.getItemAt(0).uri)
                assertNull(intent.clipData!!.getItemAt(0).text)
                assertNull(intent.clipData!!.description.label)
            }
        }
    }

    // 4: 돌아온 뒤

    @Test
    fun `보내기 창을 닫고 돌아오면 아무 말 없이 그대로이고 다시 보낼 수 있다`() {
        app.addEntry("2027-01-15", "일기")
        app.clock.set("2027-03-01T09:00")
        inApp { scenario ->
            waitForText("30일 넘게 백업하지 않은 일기가 있어요")
            openBackup()
            scenario.backUp()
            waitForText(SEND)
            val last = app.settings.lastBackupAt()
            val rows = app.entryRows()
            val uris = (1..3).map {
                click(SEND)
                val uri = streamOf(scenario.started().single())
                app.clock.advance(Duration.ofHours(3))
                if (it == 1) scenario.hideAndShow() else scenario.pauseAndResume()
                compose.waitForIdle()
                assertTrue(exists(DONE) && exists(WARNING) && exists(SEND))
                assertFalse(compose.onAllNodes(hasText("보냈", substring = true)).fetchSemanticsNodes().isNotEmpty())
                assertEquals(last, app.settings.lastBackupAt())
                assertEquals(rows, app.entryRows())
                uri
            }
            assertEquals(1, uris.toSet().size)
            read(uris.first())
            scenario.pressBack()
            waitForHome()
            compose.waitForIdle()
            assertFalse(exists("30일 넘게 백업하지 않은 일기가 있어요"))
        }
    }

    // 6, 7: 안 될 때

    @Test
    fun `사본을 만들지 못하면 백업은 성공으로 알리고 버튼 대신 안내가 나온다`() {
        app.addEntry("2027-01-15", "일기")
        app.writeCopy = { _, _ -> throw IOException() }
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText(DONE)
            waitForText("마지막 백업: 2027년 1월 15일\n지금 일기 1개, 휴지통 0개")
            compose.onNodeWithText(NOT_READY).assertIsDisplayed()
            assertFalse(exists(SEND) || exists(WARNING))
            assertEquals(emptyList<File>(), root.listFiles().orEmpty().toList())
            // 자리가 생긴 뒤 다시 만들면 보낼 수 있다.
            app.writeCopy = File::writeBytes
            scenario.backUp()
            waitForText(SEND)
            assertFalse(exists(NOT_READY))
        }
    }

    @Test
    fun `사본이 지워졌으면 창을 열지 않고 알리며 화면은 잠기지 않는다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText(SEND)
            check(root.deleteRecursively())
            click(SEND)
            waitForNotice(GONE)
            assertEquals(emptyList<Intent>(), scenario.started())
            scenario.backUp()
            waitForText(SEND)
            click(SEND)
            read(streamOf(scenario.started().single()))
        }
    }

    @Test
    fun `보내기 창을 열 수 없으면 멈추지 않고 알리며 뒤로 갈 수 있다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText(SEND)
            shadowOf(app).checkActivities(true)
            click(SEND)
            waitForNotice("파일을 보낼 앱이 없어요.")
            shadowOf(app).checkActivities(false)
            scenario.pressBack()
            waitForHome()
        }
    }

    // 8: 잇달아 누르기

    @Test
    fun `버튼들을 잇달아 눌러도 먼저 누른 것 하나만 열린다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText(SEND)
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            for ((buttons, action) in listOf(
                listOf(SEND, SEND, SEND) to Intent.ACTION_CHOOSER,
                listOf(SEND, MAKE, IMPORT) to Intent.ACTION_CHOOSER,
                listOf(MAKE, SEND) to Intent.ACTION_CREATE_DOCUMENT,
                listOf(IMPORT, SEND) to Intent.ACTION_OPEN_DOCUMENT,
            )) {
                buttons.map { pressing(it) }.forEach { it() }
                assertEquals("$buttons", listOf(action), scenario.started().map { it.action })
                // 창이 뜨는 사이의 뒤로 가기는 막힌다.
                scenario.pressBack()
                compose.waitForIdle()
                assertTrue(exists(SEND))
                scenario.hideAndShow()
            }
        }
    }

    @Test
    fun `뒤로 가서 화면이 사라지는 동안에는 눌러도 보내기 창이 열리지 않는다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText(SEND)
            val press = pressing(SEND)
            frameByFrame {
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                framesUntil { compose.onAllNodes(hasText("일기 쓰기", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                press()
                nextFrame()
                assertEquals(emptyList<Intent>(), scenario.started())
            }
            waitForHome()
        }
    }

    // 10: 앱을 열 때의 정리

    @Test
    fun `앱 화면을 열 때 24시간이 지난 사본만 지우고 정리하지 못해도 앱이 열린다`() {
        app.addEntry("2027-01-15", "일기")
        fun copy() = app.copies.make("사본".toByteArray(), app.time.now())!!
        val old = copy()
        app.clock.advance(Duration.ofHours(23))
        val fresh = copy()
        inApp { compose.waitForIdle() }
        assertTrue(old.exists() && fresh.exists())
        app.clock.advance(Duration.ofHours(1))
        inApp { waitUntil { !old.parentFile!!.exists() } }
        assertEquals("사본", String(read(app.copies.uriOf(fresh)!!)))

        app.clock.advance(Duration.ofDays(2))
        check(root.setWritable(false))
        inApp { compose.waitForIdle() }
    }

    // 12: 시스템이 앱을 끝냄

    @Test
    fun `앱이 정리됐다 되살아나면 버튼은 없고 백업 화면과 앞서 넘긴 주소는 정상이다`() {
        app.addEntry("2027-01-15", "일기")
        lateinit var uri: Uri
        throughSystemKill(
            before = { activity ->
                openBackup()
                waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
                click(MAKE)
                compose.waitForIdle()
                activity.answer(file)
                click(SEND)
                compose.waitForIdle()
                uri = streamOf(activity.started().single())
            },
            // 메모리에만 있던 결과는 프로세스와 함께 사라진다.
            away = { app.backup.dismiss() },
        ) {
            waitForText("마지막 백업: 2027년 1월 15일\n지금 일기 1개, 휴지통 0개")
            assertNoButton("되살아남")
            assertEquals(BackupState.Idle, app.backup.state.value)
            assertArrayEquals(app.backupFiles.contents.getValue(file), read(uri))
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
        }
    }

    // 13, 모양

    @Test
    @Config(qualifiers = "w320dp-h480dp", fontScale = 2f)
    fun `좁은 화면에서 글자가 가장 커도 결과와 안내와 버튼을 모두 볼 수 있고 누를 수 있다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            for (fails in listOf(true, false)) {
                app.writeCopy = if (fails) ({ _, _ -> throw IOException() }) else File::writeBytes
                openBackup()
                compose.onNodeWithText(MAKE).performScrollTo()
                scenario.backUp()
                waitForText(DONE)
                for (text in if (fails) listOf(DONE, NOT_READY) else listOf(DONE, WARNING, SEND)) {
                    val node = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
                    assertFalse(text, compose.onNode(hasText(text), useUnmergedTree = true).layout().isCut())
                    assertTrue(text, node.getUnclippedBoundsInRoot().right.value <= 320)
                }
                if (!fails) {
                    compose.onNodeWithText(SEND).performClick()
                    assertEquals(Intent.ACTION_CHOOSER, scenario.started().single().action)
                    scenario.hideAndShow()
                }
                scenario.pressBack()
                waitForHome()
            }
        }
    }

    @Test
    @Config(qualifiers = "+notnight")
    fun `밝은 모드의 버튼은 복구하기와 같은 무채색 테두리 버튼이다`() = checkButton(Color(0xFFFFFFFF), Color(0xFF767676))

    @Test
    @Config(qualifiers = "+night")
    fun `어두운 모드의 버튼은 복구하기와 같은 무채색 테두리 버튼이다`() = checkButton(Color(0xFF121212), Color(0xFF8C8C8C))

    private fun checkButton(background: Color, border: Color) {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText(SEND)
            compose.waitForIdle()
            for (button in listOf(SEND, IMPORT)) {
                val pixels = compose.onNodeWithText(button).captureToImage().toPixelMap()
                assertEquals(button, emptyList<Int>(), pixels.rows { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) > 0.01f })
                assertEquals("$button 안쪽", background, pixels[40, pixels.height / 2])
                assertTrue("$button 테두리", (0 until pixels.height).any { pixels[pixels.width / 2, it] == border })
            }
            val (send, import) = listOf(SEND, IMPORT).map { compose.onNodeWithText(it).getUnclippedBoundsInRoot() }
            assertEquals(import.left, send.left)
            assertEquals(import.right, send.right)
        }
    }

    // 도구

    private fun ActivityScenario<MainActivity>.pauseAndResume() {
        moveToState(Lifecycle.State.STARTED)
        moveToState(Lifecycle.State.RESUMED)
    }

    /** 마지막으로 물어본 뒤에 연 다른 앱의 화면. */
    private fun ActivityScenario<MainActivity>.started(): List<Intent> {
        compose.waitForIdle()
        lateinit var intents: List<Intent>
        onActivity { intents = it.started() }
        return intents
    }

    private fun Activity.started(): List<Intent> = generateSequence { shadowOf(this).nextStartedActivity }.toList()

    private fun sentBy(chooser: Intent): Intent = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!

    private fun streamOf(chooser: Intent): Uri = IntentCompat.getParcelableExtra(sentBy(chooser), Intent.EXTRA_STREAM, Uri::class.java)!!

    private fun read(uri: Uri): ByteArray = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    private fun Activity.answer(uri: Uri) =
        shadowOf(this).receiveResult(started().last(), Activity.RESULT_OK, Intent().setData(uri))

    private fun ActivityScenario<MainActivity>.backUp() {
        waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
        compose.onNodeWithText(MAKE).performClick()
        compose.waitForIdle()
        onActivity { it.answer(file) }
    }

    /** 일기 하나가 든 파일로 복구를 시작한다. */
    private fun ActivityScenario<MainActivity>.import() {
        val out = ByteArrayOutputStream()
        BackupWriter(out, 1_800_016_200_000).apply {
            add(BackupEntry("00000000-0000-4000-8000-000000000001", LocalDate.of(2027, 1, 15), "파일의 일기", 1, 1, false))
        }.finish()
        app.backupFiles.contents[file] = out.toByteArray()
        compose.onNodeWithText(IMPORT).performClick()
        compose.waitForIdle()
        onActivity { it.answer(file) }
    }
}
