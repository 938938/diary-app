package com.localdiary.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings.System.TIME_12_24
import android.provider.Settings.System.putString
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.BackupEntry
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.BackupWriter
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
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
import java.io.FileNotFoundException
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val MAKE = "백업 파일 만들기"
private const val IMPORT = "백업 파일에서 복구하기"
private const val FAILED = "백업하지 못했어요. 방금 만든 파일은 쓰지 말고 다시 백업해 주세요."
private const val SAFE = "\n지금 있는 일기는 바뀌지 않았어요."
private const val QUESTION = "지금 있는 일기와 합칠까요? 백업한 뒤에 지운 일기는 다시 생겨요."
private const val NEVER = "이 폰에서 아직 백업하지 않았어요."

/** 백업·복구 화면(설계 1.5). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class BackupScreenTest : HomeScreenTest() {
    private val files get() = app.backupFiles
    private val file = Uri.parse("content://files/1")
    private val resume = CountDownLatch(1)

    @After
    fun letGo() {
        resume.countDown()
        app.repairSettingsWrites()
    }

    // 화면

    @Test
    fun `메뉴에서 열고 안내와 일기의 수가 보이며 뒤로 가면 메인이다`() {
        app.addEntry("2027-01-15", "산 일기 1")
        app.addEntry("2027-01-15", "산 일기 2")
        app.addEntry("2027-01-14", "지운 일기")
        check(await { app.store.moveToTrash(app.entryRows().last().uid) })
        inApp { scenario ->
            openBackup()
            waitForText("$NEVER\n지금 일기 2개, 휴지통 1개")
            for (text in listOf(
                "일기는 이 폰에만 저장됩니다.\n앱을 지우거나 폰을 잃어버리면 일기도 사라집니다.\n" +
                    "백업 파일을 만들어 폰이 아닌 곳에도 보관하세요.\n폰을 바꿀 때도 백업 파일로 옮겨야 합니다.",
                "백업 파일은 암호로 잠기지 않습니다.\n파일을 가진 사람은 누구나 일기를 읽을 수 있습니다.",
                "지금 있는 일기는 지우지 않고 합칩니다.",
            )) compose.onNodeWithText(text).assertIsDisplayed()
            scenario.pressBack()
            waitForHome()
            openBackup()
            compose.onNodeWithContentDescription("뒤로 가기").performClick()
            waitForHome()
            assertFalse(exists(MAKE))
        }
    }

    @Test
    fun `일기와 휴지통이 모두 비어 있으면 백업할 수 없고 복구는 할 수 있다`() = inApp { scenario ->
        openBackup()
        waitForText("$NEVER\n아직 백업할 일기가 없어요.")
        assertFalse(compose.onNodeWithText(MAKE).isEnabled())
        compose.onNodeWithText(MAKE).performClick()
        assertNull(scenario.picker())
        assertTrue(compose.onNodeWithText(IMPORT).isEnabled())
    }

    @Test
    fun `휴지통에만 일기가 있어도 백업할 수 있다`() {
        app.addEntry("2027-01-15", "지운 일기")
        check(await { app.store.moveToTrash(app.entryRows().single().uid) })
        inApp { scenario ->
            openBackup()
            waitForText("$NEVER\n지금 일기 0개, 휴지통 1개")
            scenario.backUp()
            waitForText("일기 0개와 휴지통 1개를 백업했어요.")
        }
    }

    @Test
    fun `일기를 읽지 못하면 비어 있다고 하지 않고 백업을 막는다`() {
        app.addEntry("2027-01-15", "일기")
        inApp {
            waitForText("일기")
            app.breakReads("entries")
            openBackup()
            waitForText("일기를 불러오지 못했어요.")
            assertFalse(compose.onNodeWithText(MAKE).isEnabled())
            app.repairReads("entries")
        }
    }

    // 백업

    @Test
    fun `백업하면 파일 이름을 채운 저장 창이 열리고 확인까지 끝난 뒤 개수와 날짜를 알린다`() {
        app.addEntry("2027-01-15", "일기 1")
        app.addEntry("2027-01-15", "일기 2")
        app.clock.set("2027-01-15T21:30")
        inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            compose.onNodeWithText(MAKE).performClick()
            val intent = scenario.picker()!!
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
            assertEquals("일기백업-20270115-2130.json", intent.getStringExtra(Intent.EXTRA_TITLE))
            assertEquals("application/json", intent.type)
            scenario.choose(intent, file)
            waitForText("일기 2개를 백업했어요.")
            waitForText("마지막 백업: 2027년 1월 15일\n지금 일기 2개, 휴지통 0개")
            assertEquals(listOf(1, 1), app.entryRows().map { it.backedUp })

            // 보고 나갔다 오면 결과는 없고 날짜만 남는다.
            scenario.pressBack()
            waitForHome()
            openBackup()
            waitForText("마지막 백업: 2027년 1월 15일\n지금 일기 2개, 휴지통 0개")
            assertFalse(exists("일기 2개를 백업했어요."))
        }
    }

    @Test
    fun `쓰다가 실패하거나 다시 읽은 내용이 다르면 실패를 알리고 성공 안내가 없다`() {
        app.addEntry("2027-01-15", "일기")
        for (fail in listOf<() -> Unit>(
            { files.write = { throw IOException() } },
            { files.read = { "다른 내용".toByteArray().inputStream() } },
        )) {
            files.reset()
            fail()
            inApp { scenario ->
                openBackup()
                scenario.backUp()
                waitForText(FAILED)
                assertFalse(anyText("백업했어요."))
                assertTrue(exists("$NEVER\n지금 일기 1개, 휴지통 0개"))
                scenario.pressBack()
                waitForHome()
            }
        }
    }

    @Test
    fun `되돌릴 수 없는 일기가 있으면 그 날짜를 알리고 휴지통에 있는지도 적는다`() {
        for ((trashDaysLeft, text) in listOf(
            null to "2026년 12월 20일 일기에 문제가 있어 백업하지 못했어요. 방금 만든 파일은 쓰지 마세요.",
            5 to "휴지통에 있는 2026년 12월 20일 일기에 문제가 있어 백업하지 못했어요. 방금 만든 파일은 쓰지 마세요.",
        )) {
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM entries")
            app.database.openHelper.writableDatabase.execSQL(
                "INSERT INTO entries VALUES (NULL, 'bad', '2026-12-20', '글', 1, 1, ?, 0)", arrayOf<Any?>(trashDaysLeft),
            )
            inApp { scenario ->
                openBackup()
                scenario.backUp()
                waitForText(text)
                assertFalse(exists(FAILED))
                scenario.pressBack()
                waitForHome()
            }
        }
    }

    @Test
    fun `이미 저장된 빈 일기만 있으면 백업할 수 없다고 적는다`() {
        app.database.openHelper.writableDatabase.execSQL("INSERT INTO entries VALUES (NULL, 'blank', '2027-01-15', '', 1, 1, NULL, 0)")
        inApp {
            openBackup()
            waitForText("$NEVER\n아직 백업할 일기가 없어요.")
            assertFalse(compose.onNodeWithText(MAKE).isEnabled())
        }
    }

    @Test
    fun `파일 창을 취소하면 아무것도 바뀌지 않고 안내도 없다`() {
        app.addEntry("2027-01-15", "일기")
        val before = app.entryRows()
        inApp { scenario ->
            openBackup()
            for (button in listOf(MAKE, IMPORT, MAKE)) {
                waitUntil { compose.onNodeWithText(button).isEnabled() }
                compose.onNodeWithText(button).performClick()
                scenario.choose(scenario.picker()!!, null)
                compose.waitForIdle()
                assertEquals(BackupState.Idle, app.backup.state.value)
                assertEquals(0, compose.onAllNodes(keyIsDefined(SemanticsProperties.LiveRegion)).fetchSemanticsNodes()
                    .count { it.children.isNotEmpty() })
            }
            assertEquals(before, app.entryRows())
            assertEquals(emptySet<Uri>(), files.contents.keys)
        }
    }

    @Test
    fun `버튼을 잇달아 눌러도 파일 창은 하나만 열린다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            val presses = listOf(pressing(MAKE), pressing(MAKE), pressing(IMPORT))
            presses.forEach { it() }
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, scenario.picker()!!.action)
            assertNull(scenario.picker())
        }
    }

    @Test
    fun `뒤로 가서 화면이 사라지는 동안에는 버튼을 눌러도 파일 창이 열리지 않는다`() {
        app.addEntry("2027-01-15", "일기")
        for (button in listOf(MAKE, IMPORT)) inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText(button).isEnabled() }
            frameByFrame {
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                framesUntil { exists(button) && anyText("일기 쓰기") }
                pressing(button)()
                nextFrame()
                assertNull(button, scenario.pickerNow())
            }
            waitForHome()
        }
    }

    @Test
    fun `파일 창이 열리는 사이에 뒤로 가도 화면에 남아 고른 파일로 이어서 한다`() {
        app.addEntry("2027-01-15", "일기")
        for (back in listOf<(ActivityScenario<MainActivity>) -> Unit>(
            { it.pressBack() },
            { compose.onNodeWithContentDescription("뒤로 가기").performClick() },
        )) inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            pressing(MAKE)()
            back(scenario)
            compose.waitForIdle()
            scenario.choose(scenario.picker()!!, file)
            waitForText("일기 1개를 백업했어요.")
            scenario.pressBack()
            waitForHome()
        }
    }

    @Test
    fun `화면이 나타나는 중에 눌러도 파일 창이 열리고 그 사이의 뒤로 가기는 막힌다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            frameByFrame {
                compose.onNodeWithContentDescription("메뉴").performClick()
                framesUntil { exists("백업·복구") }
                pressing("백업·복구")()
                framesUntil { exists(IMPORT) && anyText("일기 쓰기") }
                pressing(IMPORT)()
            }
            // 화면이 다 나타난 뒤에도 파일 창은 아직 뜨지 않았다.
            scenario.pressBack()
            putFile(entry(1, "가"))
            scenario.choose(scenario.picker()!!, file)
            waitForText("합치기")
        }
    }

    @Test
    fun `파일 창을 취소하거나 결과 없이 돌아와도 뒤로 갈 수 있다`() {
        app.addEntry("2027-01-15", "일기")
        for (cancels in listOf(true, false)) inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            compose.onNodeWithText(MAKE).performClick()
            val intent = scenario.picker()!!
            scenario.hideAndShow()
            if (cancels) scenario.choose(intent, null)
            scenario.pressBack()
            waitForHome()
            assertFalse(exists(MAKE))
        }
    }

    @Test
    fun `파일 창이 없는 폰이면 멈추지 않고 알린다`() {
        app.addEntry("2027-01-15", "일기")
        inApp {
            openBackup()
            shadowOf(app).checkActivities(true)
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            click(MAKE)
            waitForNotice("파일을 고르는 창을 열지 못했어요.")
            click(IMPORT)
            assertEquals(BackupState.Idle, app.backup.state.value)
        }
    }

    // 복구

    @Test
    fun `복구하면 만든 때와 개수를 묻고 합친 뒤 네 가지 개수를 보여주며 메인에도 바로 나온다`() {
        putFile(
            entry(1, "새 일기"),
            entry(2, "휴지통의 일기", trashed = true),
        )
        inApp { scenario ->
            openBackup()
            val intent = scenario.import()
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
            assertEquals("*/*", intent.type)
            waitForText("2027년 1월 15일 오후 9:30에 만든 백업이에요. 일기 1개와 휴지통 1개가 들어 있어요. $QUESTION")
            assertEquals("묻는 동안에는 바꾸지 않는다", emptyList<Row>(), app.entryRows())
            click("합치기")
            waitForText("새로 추가 2개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
            waitForText("$NEVER\n지금 일기 1개, 휴지통 1개")
            scenario.pressBack()
            waitForHome()
            waitForText("새 일기")
        }
    }

    @Test
    fun `네 가지 개수가 각각 제자리에 나온다`() {
        putFile(*(1..10).map { entry(it, "파일 $it", updatedAt = 5) }.toTypedArray())
        // 1: 되살림, 2~3: 바뀜, 4~6: 그대로, 7~10: 추가
        for (i in 1..6) {
            app.database.openHelper.writableDatabase.execSQL(
                "INSERT INTO entries VALUES (NULL, ?, '2027-01-15', '폰', 1, ?, ?, 0)",
                arrayOf<Any?>(id(i), if (i <= 3) 1 else 9, if (i == 1) 3 else null),
            )
        }
        inApp { scenario ->
            openBackup()
            scenario.import()
            click("합치기")
            waitForText("새로 추가 4개, 최신 내용으로 바뀜 2개, 휴지통에서 되살림 1개, 그대로 3개")
        }
    }

    @Test
    fun `휴대폰이 24시간제면 만든 때도 24시간제이고 시각이 없는 파일이면 개수만 묻는다`() {
        putString(app.contentResolver, TIME_12_24, "24")
        putFile(entry(1, "가"))
        inApp { scenario ->
            openBackup()
            scenario.import()
            waitForText("2027년 1월 15일 21:30에 만든 백업이에요. 일기 1개가 들어 있어요. $QUESTION")
            click("취소")
            files.contents[file] = String(files.contents.getValue(file)).replace(Regex(".*exportedAt.*\n"), "").toByteArray()
            scenario.import()
            waitForText("일기 1개가 들어 있어요. $QUESTION")
        }
    }

    @Test
    fun `묻는 창에서 취소하거나 뒤로 가면 아무것도 바뀌지 않는다`() {
        putFile(entry(1, "가"))
        inApp { scenario ->
            openBackup()
            for (close in listOf({ click("취소") }, { dialog().onBackPressed() }, { tapOutside(dialog()) })) {
                scenario.import()
                waitForText("합치기")
                compose.waitForIdle()
                close()
                waitUntil { !exists("합치기") }
                assertEquals(BackupState.Idle, app.backup.state.value)
                assertEquals(emptyList<Row>(), app.entryRows())
            }
            compose.onNodeWithText(IMPORT).assertIsDisplayed()
        }
    }

    @Test
    fun `거부하는 까닭마다 정해진 안내가 나오고 DB는 그대로다`() {
        app.addEntry("2027-01-15", "일기")
        val before = app.entryRows()
        putFile(entry(1, "가"), entry(2, "나"), entry(3, "다"))
        val good = String(files.contents.getValue(file))
        val notBackup = "이 앱의 백업 파일이 아니에요."
        val damaged = "파일이 손상되어 읽을 수 없어요."
        fun bad(number: Int) = "파일의 ${number}번째 일기에 문제가 있어 복구하지 않았어요."
        val cases = listOf(
            good.dropLast(30).toByteArray() to damaged,
            "안녕".toByteArray() to notBackup,
            """{"a":1}""".toByteArray() to notBackup,
            good.replace("\"formatVersion\": 1", "\"formatVersion\": 99").toByteArray() to
                "더 새로운 버전의 앱에서 만든 파일이에요. 앱을 업데이트해 주세요.",
            good.replace("\"content\": \"나\",", "").toByteArray() to bad(2),
            good.replaceFirst("2027-01-15", "2027-02-30").toByteArray() to bad(1),
            good.replace("\"다\"", "\" \"").toByteArray() to bad(3),
            good.replace(id(3), id(1)).toByteArray() to bad(3),
            good.replace("가", "\uFFFF").toByteArray().let { bytes ->
                bytes.copyOf().also { it[bytes.indexOfFirst { b -> b == 0xEF.toByte() }] = 0xFF.toByte() }
            } to damaged,
            null to "파일을 열 수 없어요. 파일이 폰에 내려받아져 있는지 확인해 주세요.",
        )
        inApp { scenario ->
            openBackup()
            for ((bytes, text) in cases) {
                files.reset()
                if (bytes == null) files.read = { throw FileNotFoundException() } else files.contents[file] = bytes
                scenario.import()
                waitForText(text + SAFE)
                assertFalse(exists("합치기"))
                assertFalse(anyText("새로 추가"))
                assertEquals(before, app.entryRows())
            }
            compose.onNodeWithText(MAKE).assertIsDisplayed()
        }
    }

    @Test
    fun `DB에 넣는 도중 오류가 나면 실패를 알리고 성공 안내가 없다`() {
        putFile(entry(1, "가"), entry(2, "실패할 글"))
        inApp { scenario ->
            app.breakEntryWrites(only = "실패할 글")
            openBackup()
            scenario.import()
            click("합치기")
            waitForText("복구하지 못했어요. 폰의 저장 공간을 확인해 주세요.$SAFE")
            assertFalse(anyText("새로 추가"))
            assertEquals(emptyList<Row>(), app.entryRows())
        }
    }

    // 진행 중

    @Test
    fun `진행 중에는 두 버튼과 뒤로 가기가 잠기고 끝나면 풀린다`() {
        app.addEntry("2027-01-15", "일기")
        holdWrites()
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText("백업하는 중이에요.")
            assertEquals(1, compose.onAllNodes(keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNodes().size)
            assertFalse(compose.onNodeWithText(MAKE).isEnabled())
            assertFalse(compose.onNodeWithText(IMPORT).isEnabled())
            assertFalse(compose.onNode(hasContentDescription("뒤로 가기")).isEnabled())
            scenario.pressBack()
            compose.waitForIdle()
            assertTrue(exists("백업하는 중이에요."))
            resume.countDown()
            waitForText("일기 1개를 백업했어요.")
            assertTrue(compose.onNodeWithText(MAKE).isEnabled())
            assertTrue(compose.onNodeWithText(IMPORT).isEnabled())
            scenario.pressBack()
            waitForHome()
        }
    }

    @Test
    fun `백업하는 중에 화면이 닫혀도 끝까지 가고 다시 열면 결과가 보인다`() {
        app.addEntry("2027-01-15", "일기")
        holdWrites()
        inApp { scenario ->
            openBackup()
            scenario.backUp()
            waitForText("백업하는 중이에요.")
        }
        inApp { scenario ->
            openBackup()
            waitForText("백업하는 중이에요.")
            scenario.recreate()
            waitForText("백업하는 중이에요.")
        }
        resume.countDown()
        await { app.store.inOrder {}.await() }
        waitUntil { app.backup.state.value is BackupState.BackedUp }
        inApp {
            openBackup()
            waitForText("일기 1개를 백업했어요.")
        }
    }

    @Test
    fun `복구하는 중에 화면이 닫혀도 끝까지 가고 다시 열면 결과가 보인다`() {
        putFile(entry(1, "가"))
        inApp { scenario ->
            openBackup()
            scenario.import()
            waitForText("합치기")
            val gate = CompletableDeferred<Unit>()
            app.store.inOrder { gate.await() }
            click("합치기")
            waitForText("복구하는 중이에요.")
            assertFalse(exists("합치기"))
            scenario.recreate()
            waitForText("복구하는 중이에요.")
            gate.complete(Unit)
        }
        waitUntil { app.backup.state.value is BackupState.Restored }
        inApp {
            openBackup()
            waitForText("새로 추가 1개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
        }
    }

    @Test
    fun `묻는 창은 화면이 다시 만들어져도 남아 있다`() {
        putFile(entry(1, "가"))
        inApp { scenario ->
            openBackup()
            scenario.import()
            waitForText("합치기")
            scenario.recreate()
            waitForText("합치기")
            click("합치기")
            waitForText("새로 추가 1개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
        }
    }

    // 시스템이 앱을 끝냈다가 되살림

    @Test
    fun `파일 창을 보는 사이에 시스템이 앱을 끝내도 고른 파일로 이어서 한다`() {
        putFile(entry(1, "가"))
        app.addEntry("2027-01-15", "일기")
        val target = Uri.parse("content://files/2")
        for ((button, chosen, result) in listOf(Triple(MAKE, target, "일기 1개를 백업했어요."), Triple(IMPORT, file, "합치기"))) {
            var request = 0
            throughSystemKill(
                before = { activity ->
                    openBackup()
                    waitUntil { compose.onNodeWithText(button).isEnabled() }
                    compose.onNodeWithText(button).performClick()
                    request = shadowOf(activity).nextStartedActivityForResult.requestCode
                },
                restoring = { activity ->
                    // 시스템은 화면이 다시 그려지기 전에 결과를 준다.
                    activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(chosen))
                },
            ) { waitForText(result) }
            app.backup.dismiss()
        }
        assertTrue(target in files.contents)
        assertEquals(1, app.entryRows().size)
    }

    // 모양

    @Test
    @Config(qualifiers = "+notnight")
    fun `밝은 모드의 색은 모두 무채색이다`() = checkColors(background = Color(0xFFFFFFFF), text = Color(0xFF1A1A1A), second = Color(0xFF595959))

    @Test
    @Config(qualifiers = "+night")
    fun `어두운 모드의 색은 모두 무채색이다`() = checkColors(background = Color(0xFF121212), text = Color(0xFFEDEDED), second = Color(0xFFB3B3B3))

    private fun checkColors(background: Color, text: Color, second: Color) {
        app.addEntry("2027-01-15", "일기")
        files.contents[file] = "백업이 아닌 파일".toByteArray()
        inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            scenario.import()
            waitForText("이 앱의 백업 파일이 아니에요.$SAFE")
            compose.waitForIdle()
            val pixels = compose.onNode(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).captureToImage().toPixelMap()
            assertEquals(background, pixels[0, 0])
            assertEquals(emptyList<Int>(), pixels.rows { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) > 0.01f })
            fun color(name: String) = compose.onNode(hasText(name), useUnmergedTree = true).color()
            assertEquals("채워진 버튼", background, color(MAKE))
            assertEquals("테두리 버튼", text, color(IMPORT))
            assertEquals(second, color("$NEVER\n지금 일기 1개, 휴지통 0개"))
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp", fontScale = 2f)
    fun `좁은 화면에서 글자가 가장 커도 모두 잘리지 않고 결과와 묻는 창의 버튼에 닿을 수 있다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            openBackup()
            waitForText("$NEVER\n지금 일기 1개, 휴지통 0개")
            for (text in listOf(MAKE, "$NEVER\n지금 일기 1개, 휴지통 0개", IMPORT, "지금 있는 일기는 지우지 않고 합칩니다.")) {
                val node = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
                assertFalse(text, compose.onNode(hasText(text), useUnmergedTree = true).layout().isCut())
                assertTrue(text, node.getUnclippedBoundsInRoot().right.value <= 320)
            }
            files.contents[file] = """{"formatVersion":1,"entries":[5]}""".toByteArray()
            compose.onNodeWithText(IMPORT).performScrollTo()
            scenario.import()
            val result = "파일의 1번째 일기에 문제가 있어 복구하지 않았어요.$SAFE"
            waitForText(result)
            compose.waitForIdle()
            // 화면 밖에 나타나면 아무 일도 없었던 것처럼 보인다.
            val bounds = compose.onNodeWithText(result).getUnclippedBoundsInRoot()
            assertTrue("$bounds", bounds.top.value >= 0 && bounds.bottom.value <= 480)

            putFile(entry(1, "가"))
            compose.onNodeWithText(IMPORT).performScrollTo()
            scenario.import()
            waitForText("합치기")
            for (button in listOf("합치기", "취소")) compose.onNodeWithText(button).assertIsDisplayed()
            val question = compose.onNode(hasText(QUESTION, substring = true) and hasAnyAncestor(isDialog()))
            assertTrue(SemanticsActions.ScrollBy in compose.onNode(
                keyIsDefined(SemanticsActions.ScrollBy) and hasAnyAncestor(isDialog()),
            ).fetchSemanticsNode().config)
            assertFalse(question.layout().isCut())
            click("합치기")
            waitForText("새로 추가 1개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
        }
    }

    // 도구

    private fun id(number: Int) = "00000000-0000-4000-8000-%012d".format(number)

    private fun entry(number: Int, content: String, updatedAt: Long = 1, trashed: Boolean = false) =
        BackupEntry(id(number), LocalDate.of(2027, 1, 15), content, 1, updatedAt, trashed)

    /** 2027년 1월 15일 오후 9시 30분에 만든 백업. */
    private fun putFile(vararg entries: BackupEntry) {
        val out = ByteArrayOutputStream()
        BackupWriter(out, 1_800_016_200_000).apply { entries.forEach(::add) }.finish()
        files.contents[file] = out.toByteArray()
    }

    /** 저장소 앱이 파일을 열어 주지 않고 시간을 끈다. */
    private fun holdWrites() {
        files.write = { uri ->
            check(resume.await(20, TimeUnit.SECONDS))
            files.defaultWrite(uri)
        }
    }

    private fun ActivityScenario<MainActivity>.picker(): Intent? {
        compose.waitForIdle()
        return pickerNow()
    }

    private fun ActivityScenario<MainActivity>.pickerNow(): Intent? {
        var intent: Intent? = null
        onActivity { intent = shadowOf(it).nextStartedActivityForResult?.intent }
        return intent
    }

    /** 파일 창에서 [uri]를 골랐다. `null`이면 취소했다. */
    private fun ActivityScenario<MainActivity>.choose(intent: Intent, uri: Uri?) = onActivity {
        val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        shadowOf(it).receiveResult(intent, result, uri?.let { chosen -> Intent().setData(chosen) })
    }

    private fun ActivityScenario<MainActivity>.backUp() {
        waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
        compose.onNodeWithText(MAKE).performClick()
        choose(picker()!!, file)
    }

    private fun ActivityScenario<MainActivity>.import(): Intent {
        waitUntil { compose.onNodeWithText(IMPORT).isEnabled() }
        compose.onNodeWithText(IMPORT).performClick()
        return picker()!!.also { choose(it, file) }
    }

    private fun anyText(part: String) =
        compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes().isNotEmpty()
}
