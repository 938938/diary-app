package com.localdiary.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate

private const val ID = "3f0c8a52-6d0e-4b7e-9a51-2f6f0c1d7e44"
private const val ID2 = "8b1d2c3e-0f4a-4c5b-8d6e-7f8091a2b3c4"

/** 백업 파일의 형식(설계 5장). 파일 하나를 읽고 쓰는 일만 본다. 안드로이드 8.0의 JSON 처리도 함께 확인한다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class BackupFormatTest {
    private val golden = javaClass.getResource("/backup/format-1.json")!!.readBytes()

    private val goldenEntries = listOf(
        BackupEntry(
            ID, LocalDate.of(2027, 1, 15), "아침에 눈이 왔다.\n출근길이 미끄러웠다.\n\n저녁에는 따뜻한 국을 끓여 먹었다.",
            1_800_014_400_000, 1_800_014_400_000, trashed = false,
        ),
        BackupEntry(
            ID2, LocalDate.of(1999, 12, 31),
            "  \"따옴표\" \\역슬래시\\ /빗금/\t탭 \uD83D\uDE00\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67 \u2028\u2029\u0000 끝\n\n",
            -1000, 1_800_014_400_001, trashed = false,
        ),
        BackupEntry(
            "c0ffee00-1111-4222-8333-444455556666", LocalDate.of(2027, 1, 16), "지운 일기",
            1_800_014_400_002, 1_800_014_400_003, trashed = true,
        ),
    )

    // 고정한 예제. 이 두 테스트가 실패하면 예제를 고치지 말고 형식 번호를 올려야 하는지 먼저 따진다.

    @Test
    fun `형식 1의 예제 파일을 읽을 수 있다`() {
        assertEquals(Read(1_800_016_200_000, goldenEntries), read(golden))
    }

    @Test
    fun `지금 쓰는 파일이 형식 1의 예제와 글자 하나까지 같다`() {
        assertEquals(String(golden), String(write(1_800_016_200_000, goldenEntries)))
    }

    // 왕복

    @Test
    fun `어떤 글자든 UTF-16 그대로 왕복한다`() {
        val texts = listOf(
            (0..0xFFFF).filter { !it.toChar().isSurrogate() }.joinToString("") { it.toChar().toString() },
            "이모지 \uD83D\uDE00 한글 각 조합형 \u1100\u1161\u11A8 줄\r\n바\r꿈",
            "\uFEFF앞의 표시",
            "끝이 반쪽 이모지 \uD83D",
            "끝이 반쪽 이모지 \uDE00",
            "\"", "\\", "\\n", "\\u0041", "</script>", " \n 가 \n ",
            "가".repeat(MAX_RESTORED_LENGTH),
            "\u0000".repeat(MAX_RESTORED_LENGTH),
        )
        for (text in texts) {
            val entry = goldenEntries[0].copy(content = text)
            assertEquals(text.take(20), text, read(write(0, listOf(entry))).entries.single().content)
        }
    }

    @Test
    fun `일기가 아주 많아도 순서와 내용이 같다`() {
        val entries = List(5_000) { goldenEntries[it % 3].copy(uid = id(it), content = "$it 번째\n일기") }
        assertEquals(entries, read(write(5, entries)).entries)
    }

    @Test
    fun `살아 있는 일기에는 trashed를 쓰지 않는다`() {
        assertEquals(1, Regex("trashed").findAll(String(write(0, goldenEntries))).count())
    }

    // 받아들이는 파일

    @Test
    fun `모르는 필드와 앞의 BOM과 순서가 바뀐 필드를 받아들인다`() {
        val extra = """"x":{"a":[1,{"b":null},"c",true]},"y":[[]],"z":null"""
        val text = """ {$extra,"entries":[{$extra,"trashed":false,"updatedAt":2,"createdAt":1,"content":"가","date":"2027-01-15","uid":"$ID"}],"exportedAt":3,"formatVersion":1} """
        val expected = Read(3, listOf(BackupEntry(ID, LocalDate.of(2027, 1, 15), "가", 1, 2, false)))
        assertEquals(expected, read(text.toByteArray()))
        assertEquals(expected, read(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()))
        // 저장소 앱이 한 바이트씩 줘도 같다.
        assertEquals(expected, read(Trickle(("\uFEFF$text").toByteArray())))
    }

    @Test
    fun `만든 시각이 없거나 이상해도 일기는 읽고 시각만 비운다`() {
        for (time in listOf("", """"exportedAt":"어제",""", """"exportedAt":1e99,""", """"exportedAt":9223372036854775807,""")) {
            val result = read("""{"formatVersion":1,$time"entries":[${entry()}]}""".toByteArray())
            assertNull(time, result.exportedAt)
            assertEquals(1, result.entries.size)
        }
    }

    @Test
    fun `날짜와 시각과 길이의 경계값을 받아들인다`() {
        accept(entry("date" to "\"1900-01-01\""))
        accept(entry("date" to "\"2100-12-31\""))
        accept(entry("date" to "\"2028-02-29\""))
        accept(entry("createdAt" to "-1", "updatedAt" to "0"))
        accept(entry("updatedAt" to "253402300799999"))
        accept(entry("content" to "\"${"\\uac00".repeat(MAX_RESTORED_LENGTH)}\""))
        // 정리하면 세 글자가 되는 글자. 10만 자를 쓴 일기가 30만 자로 저장된 경우다.
        accept(entry("content" to "\"${"\uFB2C".repeat(MAX_ENTRY_LENGTH)}\""))
    }

    // 거부하는 파일

    @Test
    fun `이 앱의 백업이 아닌 파일`() {
        val notBackup = listOf(
            "안녕하세요", "hello", "[]", "[1]", "\"a\"", "1", "{}", "{\"a\":1}", "{\\rtf1 hello}", "{'formatVersion':1}",
            """{"entries":[]}""", """{"entries":[${entry()}],"exportedAt":1}""",
            """{"formatVersion":1}""", """{"formatVersion":1,"exportedAt":1}""",
            """{"formatVersion":1,"entries":{}}""", """{"formatVersion":1,"entries":null}""",
            """{"formatVersion":1,"entries":"[]"}""",
            """{"formatVersion":"1","entries":[]}""", """{"formatVersion":1.0,"entries":[]}""",
            """{"formatVersion":0,"entries":[]}""", """{"formatVersion":-1,"entries":[]}""",
            """{"formatVersion":null,"entries":[]}""",
        )
        for (text in notBackup) assertRejected(text, RestoreFailure.NotBackup, text.toByteArray())
        val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(100)
        assertRejected("사진", RestoreFailure.NotBackup, photo)
        assertRejected("영상", RestoreFailure.NotBackup, byteArrayOf(0, 0, 0, 32) + "ftypmp42".toByteArray())
        assertRejected("UTF-16", RestoreFailure.NotBackup, String(golden).toByteArray(Charsets.UTF_16))
    }

    @Test
    fun `어디에서 끊겨도 손상된 파일로 거부한다`() {
        for (size in 0 until golden.size) assertRejected("$size", RestoreFailure.Damaged, golden.copyOf(size))
    }

    @Test
    fun `글자나 문법이 깨졌거나 뒤에 다른 것이 붙은 파일은 손상된 것이다`() {
        val inContent = String(golden).indexOf("아침").let { String(golden).take(it).toByteArray().size }
        // 마지막 것은 서로게이트를 UTF-8처럼 적은 것이다. 너그러운 읽기 방식은 받아들인다.
        for (bad in listOf(listOf(0xFF), listOf(0xC0), listOf(0x80), listOf(0xED, 0xA0, 0x80))) {
            val broken = golden.copyOf().also { bad.forEachIndexed { i, byte -> it[inContent + i] = byte.toByte() } }
            assertRejected("$bad", RestoreFailure.Damaged, broken)
        }
        for (tail in listOf("x", "{}", String(golden), "\u0000", "]}", ",")) {
            assertRejected("뒤에 $tail", RestoreFailure.Damaged, golden + tail.toByteArray())
        }
        for (text in listOf(
            """{"formatVersion":1,"entries":[${entry()},]}""",
            """{"formatVersion":1,"entries":[${entry()} ${entry(id = ID2)}]}""",
            """{"formatVersion":1,"entries":[],"entries":[${entry()}]}""",
            """{"formatVersion":1,"formatVersion":1,"entries":[]}""",
            """{"formatVersion":1,"entries":[${entry("content" to "\"\\u12G4\"")}]}""",
            """{"formatVersion":1,"entries":[${entry()}]""",
        )) assertRejected(text, RestoreFailure.Damaged, text.toByteArray())
    }

    @Test
    fun `새 버전의 파일은 일기가 어떤 모양이든 새 버전이라고 알린다`() {
        for (version in listOf("2", "99", "99999999999999999999999")) {
            for (text in listOf(
                """{"formatVersion":$version,"entries":"다른 모양"}""",
                """{"formatVersion":$version}""",
                """{"entries":[{"새":1},5],"formatVersion":$version}""",
            )) assertRejected(text, RestoreFailure.NewerVersion, text.toByteArray())
        }
    }

    @Test
    fun `문제가 있는 일기는 몇 번째인지 알린다`() {
        val bad = listOf("uid", "date", "content", "createdAt", "updatedAt").map { entry(it to null) } + listOf(
            "5", "null", "[]", "\"글\"", "{}",
            entry("uid" to "5"), entry("uid" to "\"\""), entry("uid" to "\"../trash\""), entry("uid" to "\"${ID.uppercase()}\""),
            entry("uid" to "\"$ID \""),
            entry("date" to "\"2027-02-30\""), entry("date" to "\"2027-1-5\""), entry("date" to "\"\""), entry("date" to "20270115"),
            entry("date" to "\"1899-12-31\""), entry("date" to "\"2101-01-01\""), entry("date" to "\"+999999999-01-01\""),
            entry("date" to "\"2027-01-15T00:00\""),
            entry("content" to "\"\""), entry("content" to "\" \\n\\t\\u3000\""), entry("content" to "5"), entry("content" to "null"),
            entry("content" to "[\"가\"]"),
            entry("content" to "\"${"가".repeat(MAX_RESTORED_LENGTH + 1)}\""),
            // 정리하면 한도를 넘는 글.
            entry("content" to "\"${"\uFB2C".repeat(MAX_ENTRY_LENGTH + 1)}\""),
            entry("content" to "\"${"가".repeat(3_000_000)}\""),
            // DB에 넣으면 뒤의 글자까지 깨지는 글.
            entry("content" to "\"반쪽 \\ud83d 이모지\""), entry("content" to "\"\\ude00 이모지\""),
            entry("content" to "\"\\ud83d\\ud83d\\ude00\""),
            entry("createdAt" to "\"1\""), entry("createdAt" to "1.5"), entry("createdAt" to "1e3"), entry("createdAt" to "true"),
            entry("updatedAt" to "9223372036854775807"), entry("updatedAt" to "9223372036854775808"),
            entry("updatedAt" to "-9223372036854775808"), entry("updatedAt" to "253402300800000"),
            entry("trashed" to "1"), entry("trashed" to "\"true\""), entry("trashed" to "null"),
            entry().dropLast(1) + ",\"content\":\"다른 글\"}",
        )
        for (text in bad) {
            val message = text.take(200)
            assertRejected(message, RestoreFailure.BadEntry(1), """{"formatVersion":1,"entries":[$text]}""".toByteArray())
            val second = """{"formatVersion":1,"entries":[${entry(id = ID2)},$text,${entry(id = id(7))}]}"""
            assertRejected(message, RestoreFailure.BadEntry(2), second.toByteArray())
            val versionLast = """{"entries":[${entry(id = ID2)},$text,5],"formatVersion":1}"""
            assertRejected(message, RestoreFailure.BadEntry(2), versionLast.toByteArray())
        }
    }

    @Test
    fun `같은 uid가 두 번 있으면 두 번째 것을 알린다`() {
        val text = """{"formatVersion":1,"entries":[${entry()},${entry(id = ID2)},${entry("content" to "\"다른 글\"")}]}"""
        assertRejected("중복", RestoreFailure.BadEntry(3), text.toByteArray())
    }

    // 아주 큰 파일. 테스트의 메모리는 1GB라 그대로 담으면 모자란다.

    @Test
    fun `끝없이 깊은 파일을 메모리가 모자라기 전에 거부한다`() {
        val deep = Endless("""{"formatVersion":1,"x":""", "[")
        assertRejected("깊은 중첩", RestoreFailure.Damaged, deep)
        assertTrue("${deep.served}", deep.served < 1_000_000)
        assertRejected("객체", RestoreFailure.NotBackup, Endless("", """{"a":"""))
        assertRejected("일기 안", RestoreFailure.BadEntry(1), Endless("""{"formatVersion":1,"entries":[""", """{"a":"""))
    }

    @Test
    fun `끝없이 긴 이름이나 값을 메모리가 모자라기 전에 거부한다`() {
        for ((start, expected) in listOf(
            """{"formatVersion":1,"entries":[{"content":"""" to RestoreFailure.BadEntry(1),
            """{"formatVersion":1,"""" to RestoreFailure.Damaged,
            """{"""" to RestoreFailure.NotBackup,
            """{"a":"""" to RestoreFailure.NotBackup,
            """{"a":""" to RestoreFailure.NotBackup,
        )) {
            val long = Endless(start, "12345678")
            assertRejected(start, expected, long)
            assertTrue("$start ${long.served}", long.served < 4_000_000)
        }
    }

    @Test
    fun `수백 MB의 파일은 한도에서 멈춘다`() {
        for (start in listOf("", """{"formatVersion":1,"x":[1""")) {
            val large = Endless(start, if (start.isEmpty()) "        " else ",1234567")
            assertRejected(start, RestoreFailure.TooLarge, large)
            assertTrue("${large.served}", large.served < MAX_BACKUP_BYTES + 100_000)
        }
    }

    @Test
    fun `읽는 도중 저장소 앱이 실패하면 손상된 것이 아니라 열 수 없는 것이다`() {
        for (size in listOf(0, 1, 30, golden.size - 1, golden.size)) {
            val failing = object : InputStream() {
                private val start = ByteArrayInputStream(golden, 0, size)
                override fun read(): Int = start.read().also { if (it < 0) throw java.io.EOFException("연결 끊김") }
            }
            assertRejected("$size", RestoreFailure.CannotOpen, failing)
        }
    }

    // 도구

    private data class Read(val exportedAt: Long?, val entries: List<BackupEntry>)

    private fun read(input: InputStream): Read {
        val entries = mutableListOf<BackupEntry>()
        return Read(readBackup(input) { entries += it }, entries)
    }

    private fun read(bytes: ByteArray) = read(bytes.inputStream())

    private fun write(exportedAt: Long, entries: List<BackupEntry>): ByteArray {
        val out = ByteArrayOutputStream()
        BackupWriter(out, exportedAt).apply { entries.forEach(::add) }.finish()
        return out.toByteArray()
    }

    /** 온전한 일기에서 [changes]만 바꾼 것. 값이 `null`이면 그 필드를 뺀다. */
    private fun entry(vararg changes: Pair<String, String?>, id: String = ID): String {
        val fields = linkedMapOf<String, String?>(
            "uid" to "\"$id\"", "date" to "\"2027-01-15\"", "content" to "\"가\"", "createdAt" to "1", "updatedAt" to "2",
        )
        fields += changes
        return fields.filterValues { it != null }.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
    }

    private fun id(number: Int) = "00000000-0000-4000-8000-%012d".format(number)

    private fun accept(entry: String) =
        assertEquals(1, read("""{"formatVersion":1,"entries":[$entry]}""".toByteArray()).entries.size)

    private fun assertRejected(message: String, reason: RestoreFailure, bytes: ByteArray) =
        assertRejected(message, reason, bytes.inputStream())

    private fun assertRejected(message: String, reason: RestoreFailure, input: InputStream) {
        val actual = try {
            read(input)
        } catch (e: BackupRejected) {
            e.reason
        } catch (e: IOException) {
            e
        }
        assertEquals(message, reason, actual)
    }

    private class Trickle(bytes: ByteArray) : InputStream() {
        private val all = bytes.inputStream()
        override fun read(): Int = all.read()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = all.read(buffer, offset, minOf(length, 1))
    }

    /** [start] 뒤에 [repeated]가 끝없이 이어진다. */
    private class Endless(start: String, repeated: String) : InputStream() {
        private val head = start.toByteArray()
        private val rest = repeated.toByteArray()
        var served = 0L
            private set

        override fun read(): Int {
            val at = served++
            return (if (at < head.size) head[at.toInt()] else rest[((at - head.size) % rest.size).toInt()]).toInt()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            for (i in 0 until length) buffer[offset + i] = read().toByte()
            return length
        }
    }
}
