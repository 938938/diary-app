package com.localdiary.app.data

import android.icu.lang.UCharacter
import android.icu.text.BreakIterator
import java.time.LocalDate
import java.util.Locale

/** 검색어의 최대 길이(정리한 뒤의 `String.length`). */
const val MAX_QUERY_LENGTH = 100

/** 찾은 글자 앞에 보여줄 글의 길이. 글자가 가장 크고 화면이 좁아도 찾은 글자가 세 줄 안에 보이도록, 검색어가 길면 더 줄인다. */
private fun before(query: String): Int = (24 - query.length).coerceIn(4, 12)

/** 찾은 글자 뒤에 보여줄 글의 길이. 영어로도 세 줄을 채울 만큼이다. */
private const val AFTER = 120

/** 한 글자를 이루는 문자가 이보다 많으면 비정상으로 보고 중간에서라도 자른다. */
private const val LONGEST_GRAPHEME = 64

/** 검색으로 찾은 일기. 수천 개일 수 있어 본문은 담지 않는다. 본문을 고치면 [updatedAt]이 달라진다. */
data class FoundEntry(val uid: String, val date: LocalDate, val updatedAt: Long)

/** 찾은 글자 주변의 글. [matches]는 [text]에서 찾은 글자의 자리다. */
data class Excerpt(val text: String, val matches: List<IntRange>)

/** 입력한 글자를 실제로 찾을 검색어로 바꾼다. 비어 있으면 찾지 않는다. */
fun searchQuery(input: CharSequence): String = normalizeDiaryText(input.toString()).trim()

/** `LIKE ... ESCAPE '\'`에 넣을 모양. `%`, `_`, `\`도 글자 그대로 찾는다. */
internal fun likePattern(query: String): String = "%" + query.replace(Regex("""[\\%_]""")) { "\\" + it.value } + "%"

/**
 * 처음 찾은 글자 주변의 글을 만든다. 줄바꿈과 이어진 빈칸은 빈칸 하나로 줄여, 빈 줄 때문에 찾은 글자가 밀려나지 않게 한다.
 *
 * 본문을 소문자로 바꾼 뒤 찾으면 길이가 바뀌는 글자 때문에 자리가 어긋나므로, 원래 글에서 한 글자씩 견준다.
 */
fun excerptOf(content: String, query: String): Excerpt {
    val finder = Finder(content, query)
    val first = finder.next(0)
    val anchor = first?.first ?: 0
    val anchorEnd = first?.let { it.last + 1 } ?: 0
    val start = finder.graphemes.atOrAfter(stepBack(content, anchor, before(query))).coerceAtMost(anchor)
    var end = finder.graphemes.atOrBefore(stepForward(content, anchorEnd)).coerceAtLeast(anchorEnd)

    val matches = mutableListOf<IntRange>()
    val text = StringBuilder()
    if (!content.substring(0, start).isBlank()) text.append('…')
    val head = text.length
    var copied = start
    var match = first
    while (match != null && match.first < end) {
        text.appendSquashed(content, copied, match.first, head)
        val from = text.length
        for (i in match) text.append(if (content[i].isWhitespace()) ' ' else content[i])
        matches += from..<text.length
        copied = match.last + 1
        // 찾은 글자를 반만 보여주지 않는다.
        end = maxOf(end, copied)
        match = finder.next(copied)
    }
    text.appendSquashed(content, copied, end, head)
    if (text.endsWith(' ') && matches.lastOrNull()?.last != text.lastIndex) text.setLength(text.lastIndex)
    if (!content.substring(end).isBlank()) text.append('…')
    return Excerpt(text.toString(), matches)
}

/** 이어진 빈칸을 하나로 세어 [from]에서 [count]만큼 앞으로 간 자리. */
private fun stepBack(content: String, from: Int, count: Int): Int {
    var at = from
    var steps = 0
    while (at > 0 && steps < count) {
        at--
        if (!(content[at].isWhitespace() && at + 1 < from && content[at + 1].isWhitespace())) steps++
    }
    return at
}

private fun stepForward(content: String, from: Int): Int {
    var at = from
    var steps = 0
    while (at < content.length && steps < AFTER) {
        if (!(content[at].isWhitespace() && at > from && content[at - 1].isWhitespace())) steps++
        at++
    }
    return at
}

/** 빈칸을 줄여 붙인다. 맨 앞의 빈칸은 뺀다. [head]는 생략했다고 앞에 붙인 표시의 길이다. */
private fun StringBuilder.appendSquashed(content: String, from: Int, to: Int, head: Int) {
    for (i in from until to) {
        if (!content[i].isWhitespace()) append(content[i]) else if (length > head && last() != ' ') append(' ')
    }
}

private class Finder(private val content: String, query: String) {
    val graphemes = Graphemes(content)
    private val wanted = query.codePoints().map(::fold).toArray()

    /** [from]부터 처음 찾은 글자의 자리. 이모지나 결합 문자의 일부만 찾았으면 그 글자 전체로 넓힌다. */
    fun next(from: Int): IntRange? {
        var at = from
        while (at < content.length) {
            val end = endOfMatch(at)
            if (end > at) return graphemes.atOrBefore(at).coerceAtLeast(from)..<graphemes.atOrAfter(end)
            at += Character.charCount(content.codePointAt(at))
        }
        return null
    }

    private fun endOfMatch(start: Int): Int {
        var at = start
        for (letter in wanted) {
            if (at >= content.length) return -1
            val found = content.codePointAt(at)
            if (fold(found) != letter) return -1
            at += Character.charCount(found)
        }
        return at
    }
}

/**
 * 대소문자를 없앤 글자. 안드로이드의 SQLite에서 `LIKE`가 영어 밖의 글자까지 구분하지 않을 때 쓰는 것과 같은 규칙이다.
 * 여기가 `LIKE`보다 좁으면 결과에는 있는데 강조할 곳을 찾지 못한다.
 */
private fun fold(letter: Int): Int = when (letter) {
    in 'A'.code..'Z'.code -> letter + ('a' - 'A')
    in 0..127, in 0xAC00..0xD7A3 -> letter
    else -> UCharacter.foldCase(letter, true)
}

/** 눈에 한 글자로 보이는 것의 경계. */
private class Graphemes(private val content: String) {
    private val breaks by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(content) } }

    fun atOrBefore(at: Int): Int {
        if (at <= 0 || at >= content.length || breaks.isBoundary(at)) return at
        return breaks.preceding(at).takeIf { it != BreakIterator.DONE && at - it <= LONGEST_GRAPHEME } ?: outsidePair(at, -1)
    }

    fun atOrAfter(at: Int): Int {
        if (at <= 0 || at >= content.length || breaks.isBoundary(at)) return at
        return breaks.following(at).takeIf { it != BreakIterator.DONE && it - at <= LONGEST_GRAPHEME } ?: outsidePair(at, 1)
    }

    private fun outsidePair(at: Int, step: Int) =
        if (content[at - 1].isHighSurrogate() && content[at].isLowSurrogate()) at + step else at
}
