package com.localdiary.app.data

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.MalformedJsonException
import java.io.BufferedWriter
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PushbackInputStream
import java.io.Reader
import java.io.Writer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.DateTimeException
import java.time.LocalDate

// 백업 파일의 형식(설계 5장). 한 번 배포하면 바꾸기 어렵다. 바꿀 때는 FORMAT_VERSION을 올리고 예전 파일도 계속 읽는다.

private const val FORMAT_VERSION = 1

/** 복구가 받는 일기 하나의 길이. 입력 한도([MAX_ENTRY_LENGTH])의 글이 NFC로 가장 길어져도 들어간다. */
const val MAX_RESTORED_LENGTH = 300_000

/** 읽는 파일의 가장 큰 크기. 내용을 메모리에 담으므로 한도를 둔다. 한글 2천만 자쯤이라 일기로는 닿지 않는다. */
const val MAX_BACKUP_BYTES = 64L * 1024 * 1024

/** 이름이나 값 하나를 읽는 동안 받는 글자 수. 본문이 모두 `\uXXXX`로 적혀 있어도 들어간다. */
private const val MAX_TOKEN_CHARS = MAX_RESTORED_LENGTH * 6 + 10_000

/** 모르는 필드 안에서 따라 들어가는 깊이. */
private const val MAX_DEPTH = 100

/**
 * 받아들이는 시각. 1900년부터 9999년까지다.
 * 더 큰 `updatedAt`을 받으면 그 일기를 고칠 때 1을 더하다가 넘쳐서, 나중에 고친 글이 옛 글로 취급된다.
 */
private val TIMES = -2_208_988_800_000L..253_402_300_799_999L

/** 앱이 만드는 UUID의 모양. uid는 화면 경로에도 들어가므로 다른 모양을 받으면 그 일기를 열 때 앱이 멈춘다. */
private val UID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

private val INTEGER = Regex("-?(0|[1-9][0-9]*)")

private const val BYTE_ORDER_MARK = 0xFEFF

/** 백업 파일에 들어 있는 일기 하나. 본문은 파일에 적힌 그대로이고 아직 정리하지 않았다. */
data class BackupEntry(
    val uid: String,
    val date: LocalDate,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long,
    val trashed: Boolean,
)

/** 복구하지 못한 이유. 어느 경우에도 DB는 그대로다. */
sealed interface RestoreFailure {
    data object NotBackup : RestoreFailure
    data object Damaged : RestoreFailure
    data object NewerVersion : RestoreFailure

    /** [number]번째 일기에 문제가 있다. 1부터 센다. */
    data class BadEntry(val number: Int) : RestoreFailure
    data object TooLarge : RestoreFailure
    data object CannotOpen : RestoreFailure

    /** 파일은 괜찮지만 폰에 저장하지 못했다. */
    data object NotSaved : RestoreFailure
}

/** 메시지에 파일의 내용을 넣지 않는다. */
class BackupRejected(val reason: RestoreFailure) : Exception(reason.javaClass.simpleName)

/** 일기를 하나씩 받아 [out]에 백업 파일의 내용을 쓴다. 다 쓰면 [finish]를 부른다. */
class BackupWriter(out: OutputStream, exportedAt: Long) {
    // 바꿔 적을 수 없는 글자를 만나면 물음표로 바꾸지 말고 실패해야 한다.
    private val encoder = Charsets.UTF_8.newEncoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    private val json = JsonWriter(LoneSurrogateEscaper(BufferedWriter(OutputStreamWriter(out, encoder))))

    init {
        json.setIndent("  ")
        json.beginObject()
        json.name("formatVersion").value(FORMAT_VERSION.toLong())
        json.name("exportedAt").value(exportedAt)
        json.name("entries").beginArray()
    }

    fun add(entry: BackupEntry) {
        json.beginObject()
        json.name("uid").value(entry.uid)
        json.name("date").value(entry.date.toString())
        json.name("content").value(entry.content)
        json.name("createdAt").value(entry.createdAt)
        json.name("updatedAt").value(entry.updatedAt)
        if (entry.trashed) json.name("trashed").value(true)
        json.endObject()
    }

    fun finish() {
        json.endArray()
        json.endObject()
        json.close()
    }
}

/**
 * 짝이 없는 서로게이트(반쪽짜리 이모지)를 `\ud83d`처럼 적는다. UTF-8로는 적을 수 없는 글자다.
 * 이런 글자는 JSON의 문자열 안에만 있으므로 글자만 보고 바꿔도 된다.
 */
private class LoneSurrogateEscaper(private val out: Writer) : Writer() {
    private var high: Char? = null

    override fun write(c: Int) {
        val char = c.toChar()
        val waiting = high
        high = null
        if (waiting != null && char.isLowSurrogate()) {
            out.write(waiting.code)
            out.write(c)
            return
        }
        waiting?.let(::escape)
        when {
            char.isHighSurrogate() -> high = char
            char.isLowSurrogate() -> escape(char)
            else -> out.write(c)
        }
    }

    override fun write(chars: CharArray, offset: Int, length: Int) {
        for (i in offset until offset + length) write(chars[i].code)
    }

    private fun escape(char: Char) = out.write("\\u" + char.code.toString(16))

    override fun flush() = out.flush()

    override fun close() = out.close()
}

/**
 * 백업 파일을 끝까지 검사하면서 일기를 하나씩 [onEntry]에 넘기고 만든 시각을 돌려준다. 시각이 없거나 이상하면 `null`이다.
 * 문제가 있으면 [BackupRejected]를 던진다. 그 전에 넘긴 일기도 쓰면 안 된다.
 */
fun readBackup(input: InputStream, onEntry: (BackupEntry) -> Unit): Long? = BackupReader(input, onEntry).read()

private class BackupReader(input: InputStream, private val onEntry: (BackupEntry) -> Unit) {
    private val source = PushbackInputStream(Source(input), 3)
    private val chars = TokenLimit(
        // 기본 읽기 방식은 깨진 글자를 바꿔 버려서 일기가 상한 채 복구된다.
        InputStreamReader(
            source,
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT),
        ),
    )
    private val json = JsonReader(chars)

    private var versionKnown = false
    private var inEntries = false

    /** 지금 읽는 일기의 번호. 일기 밖이면 `null`이다. */
    private var number: Int? = null
    private var firstBad: Int? = null
    private val uids = HashSet<String>()

    fun read(): Long? = try {
        checkStart()
        readFile()
    } catch (e: TokenTooLong) {
        reject(number?.let(RestoreFailure::BadEntry) ?: brokenReason())
    } catch (e: EOFException) {
        reject(RestoreFailure.Damaged)
    } catch (e: CharacterCodingException) {
        reject(RestoreFailure.Damaged)
    } catch (e: MalformedJsonException) {
        // 문자열 중간에서 끊기면 EOFException이 아니라 이 오류가 난다.
        reject(if (chars.ended) RestoreFailure.Damaged else brokenReason())
    } catch (e: NumberFormatException) {
        // JsonReader는 `\u`뒤가 16진수가 아닐 때 이 오류를 낸다.
        reject(brokenReason())
    }

    /** JSON 문법이 틀렸을 때의 이유. 이 앱의 파일인 것을 알아본 뒤면 파일이 손상된 것이다. */
    private fun brokenReason() =
        if (versionKnown || inEntries) RestoreFailure.Damaged else RestoreFailure.NotBackup

    private fun reject(reason: RestoreFailure): Nothing = throw BackupRejected(reason)

    /** 사진이나 영상은 첫 글자에서 거부한다. 글자로 바꾸기 시작하면 깨진 백업과 구분하지 못한다. */
    private fun checkStart() {
        val head = ByteArray(3)
        var size = 0
        while (size < head.size) {
            val read = source.read(head, size, head.size - size)
            if (read < 0) break
            size += read
        }
        val marked = size == 3 && String(head, Charsets.UTF_8) == BYTE_ORDER_MARK.toChar().toString()
        if (!marked) source.unread(head, 0, size)
        while (true) {
            when (val byte = source.read()) {
                ' '.code, '\t'.code, '\r'.code, '\n'.code -> Unit
                '{'.code -> return source.unread(byte)
                -1 -> reject(RestoreFailure.Damaged)
                else -> reject(RestoreFailure.NotBackup)
            }
        }
    }

    private fun readFile(): Long? {
        var exportedAt: Long? = null
        val seen = HashSet<String>()
        json.beginObject()
        while (peek() != JsonToken.END_OBJECT) {
            val name = json.nextName()
            // 같은 이름이 두 번 있으면 어느 쪽이 맞는지 알 수 없다.
            if (name in FILE_FIELDS && !seen.add(name)) reject(RestoreFailure.Damaged)
            when (name) {
                "formatVersion" -> checkVersion()
                "exportedAt" -> exportedAt = readTime()
                "entries" -> readEntries()
                else -> skip()
            }
        }
        json.endObject()
        if (peek() != JsonToken.END_DOCUMENT) reject(RestoreFailure.Damaged)
        if (!versionKnown || !inEntries) reject(RestoreFailure.NotBackup)
        // 일기가 형식 번호보다 먼저 적힌 파일은 새 버전의 파일인지 확인한 뒤에야 일기를 탓할 수 있다.
        firstBad?.let { reject(RestoreFailure.BadEntry(it)) }
        return exportedAt
    }

    private fun checkVersion() {
        val version = readInteger()?.takeIf { it != "0" && !it.startsWith("-") } ?: reject(RestoreFailure.NotBackup)
        if (version != FORMAT_VERSION.toString()) reject(RestoreFailure.NewerVersion)
        versionKnown = true
    }

    private fun readEntries() {
        if (peek() != JsonToken.BEGIN_ARRAY) reject(RestoreFailure.NotBackup)
        inEntries = true
        json.beginArray()
        var count = 0
        while (true) {
            number = count + 1
            if (peek() == JsonToken.END_ARRAY) break
            val entry = readEntry()?.takeIf(::isValid)
            count++
            when {
                entry != null -> if (firstBad == null) onEntry(entry)
                versionKnown -> reject(RestoreFailure.BadEntry(count))
                firstBad == null -> firstBad = count
            }
        }
        number = null
        json.endArray()
    }

    /** 필드의 종류가 틀렸거나 빠졌으면 `null`이다. 그래도 그 일기의 끝까지는 읽는다. */
    private fun readEntry(): BackupEntry? {
        if (peek() != JsonToken.BEGIN_OBJECT) {
            skip()
            return null
        }
        var uid: String? = null
        var date: LocalDate? = null
        var content: String? = null
        var createdAt: Long? = null
        var updatedAt: Long? = null
        var trashed: Boolean? = false
        var repeated = false
        val seen = HashSet<String>()
        json.beginObject()
        while (peek() != JsonToken.END_OBJECT) {
            val name = json.nextName()
            if (name in ENTRY_FIELDS && !seen.add(name)) repeated = true
            when (name) {
                "uid" -> uid = readString()
                "date" -> date = readString()?.let(::toDate)
                "content" -> content = readString()
                "createdAt" -> createdAt = readTime()
                "updatedAt" -> updatedAt = readTime()
                "trashed" -> trashed = readBoolean()
                else -> skip()
            }
        }
        json.endObject()
        if (repeated) return null
        return BackupEntry(
            uid = uid ?: return null,
            date = date ?: return null,
            content = content ?: return null,
            createdAt = createdAt ?: return null,
            updatedAt = updatedAt ?: return null,
            trashed = trashed ?: return null,
        )
    }

    private fun isValid(entry: BackupEntry): Boolean {
        // 저장할 때는 정리한 본문이 들어가므로 정리한 뒤의 길이를 잰다.
        val content = normalizeDiaryText(entry.content)
        return UID.matches(entry.uid) && uids.add(entry.uid) &&
            content.isNotBlank() && content.length <= MAX_RESTORED_LENGTH && isStorable(content)
    }

    /**
     * SQLite는 짝이 없는 서로게이트를 만나면 바로 뒤의 글자까지 깨뜨린다. 맨 끝에 있을 때만 그대로 남는다.
     * 그래서 이 앱이 만든 백업에는 중간에 있을 수 없고, 다른 데서 고친 파일이면 깨진 글로 저장하지 말고 거부한다.
     */
    private fun isStorable(content: String): Boolean {
        var i = 0
        while (i < content.length - 1) {
            when {
                !content[i].isSurrogate() -> i++
                content[i].isHighSurrogate() && content[i + 1].isLowSurrogate() -> i += 2
                else -> return false
            }
        }
        return true
    }

    private fun toDate(text: String): LocalDate? = try {
        LocalDate.parse(text).takeIf { it in DIARY_DATES }
    } catch (e: DateTimeException) {
        null
    }

    // JsonReader는 숫자를 문자열로, 문자열을 숫자로 읽어 준다. 종류를 먼저 확인해야 잘못된 파일을 알아본다.

    private fun readString(): String? = if (peek() == JsonToken.STRING) json.nextString() else skipWrong()

    private fun readBoolean(): Boolean? = if (peek() == JsonToken.BOOLEAN) json.nextBoolean() else skipWrong()

    /** 정수를 적힌 그대로 읽는다. nextLong()은 아주 큰 수를 말없이 Long의 가장 큰 값으로 바꾼다. */
    private fun readInteger(): String? =
        if (peek() == JsonToken.NUMBER) json.nextString().takeIf(INTEGER::matches) else skipWrong()

    private fun readTime(): Long? = readInteger()?.toLongOrNull()?.takeIf { it in TIMES }

    private fun skipWrong(): Nothing? {
        skip()
        return null
    }

    private fun skip() {
        var depth = 0
        do {
            when (peek()) {
                JsonToken.BEGIN_OBJECT -> { json.beginObject(); depth++ }
                JsonToken.BEGIN_ARRAY -> { json.beginArray(); depth++ }
                JsonToken.END_OBJECT -> { json.endObject(); depth-- }
                JsonToken.END_ARRAY -> { json.endArray(); depth-- }
                JsonToken.NAME -> json.nextName()
                else -> json.skipValue()
            }
            if (depth > MAX_DEPTH) throw TokenTooLong()
        } while (depth > 0)
    }

    private fun peek(): JsonToken {
        chars.reset()
        return json.peek()
    }

    private companion object {
        val FILE_FIELDS = setOf("formatVersion", "exportedAt", "entries")
        val ENTRY_FIELDS = setOf("uid", "date", "content", "createdAt", "updatedAt", "trashed")
    }
}

/** 저장소 앱이 낸 오류. 파일이 손상된 것과 구분한다. */
private class Source(input: InputStream) : FilterInputStream(input) {
    private var total = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        while (true) {
            val read = read(one, 0, 1)
            if (read != 0) return if (read < 0) -1 else one[0].toInt() and 0xFF
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = try {
            super.read(buffer, offset, length)
        } catch (e: IOException) {
            throw BackupRejected(RestoreFailure.CannotOpen)
        }
        if (read > 0) total += read
        if (total > MAX_BACKUP_BYTES) throw BackupRejected(RestoreFailure.TooLarge)
        return read
    }
}

private class TokenTooLong : IOException()

/** JsonReader는 이름이나 값 하나를 끝까지 메모리에 담는다. 끝없이 긴 것이 오면 메모리가 모자라기 전에 멈춘다. */
private class TokenLimit(private val input: Reader) : Reader() {
    private var left = MAX_TOKEN_CHARS

    /** 파일의 끝을 넘어 더 읽으려고 했는지. */
    var ended = false
        private set

    override fun reset() {
        left = MAX_TOKEN_CHARS
    }

    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        if (left <= 0) throw TokenTooLong()
        return input.read(buffer, offset, length).also { if (it < 0) ended = true else left -= it }
    }

    override fun close() = input.close()
}
