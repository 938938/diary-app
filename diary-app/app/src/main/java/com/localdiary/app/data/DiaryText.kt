package com.localdiary.app.data

import java.text.Normalizer

/** 일기 하나의 최대 길이(`String.length`). 더 길면 폰이 DB에서 다시 읽지 못할 수 있다. */
const val MAX_ENTRY_LENGTH = 100_000

/**
 * 본문 정리. 일기 저장, 복구, 검색어가 모두 이 함수를 쓴다.
 * 줄바꿈을 `\n`으로, 한글 조합형(NFD)을 완성형(NFC)으로 맞추고 [storableText]를 거친다. 앞뒤 공백과 빈 줄은 건드리지 않는다.
 */
fun normalizeDiaryText(text: String): String =
    Normalizer.normalize(storableText(text).replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC)

/**
 * SQLite가 그대로 저장하지 못하는 글자를 없앤다. 임시 글도 이것만은 거쳐야 한다.
 * - 맨 앞의 U+FEFF와 U+FFFE는 보이지 않는 표시다. 그대로 넣으면 SQLite가 버리거나 글 전체의 바이트 순서를 뒤집는다.
 * - 짝 없는 서로게이트는 반쪽이라 글자로서 뜻이 없고, 그대로 넣으면 바로 뒤의 글자까지 깨진다. U+FFFD(�)로 바꾼다.
 */
fun storableText(text: String): String {
    val start = text.indexOfFirst { !it.isLeadingMark() }
    if (start < 0) return ""
    val kept = if (start == 0) text else text.substring(start)
    if (kept.none(Char::isSurrogate)) return kept
    return buildString(kept.length) {
        var i = 0
        while (i < kept.length) {
            val char = kept[i]
            when {
                !char.isSurrogate() -> append(char)
                char.isHighSurrogate() && i + 1 < kept.length && kept[i + 1].isLowSurrogate() -> append(char).append(kept[++i])
                else -> append('\uFFFD')
            }
            i++
        }
    }
}

/** 일기로 저장할 내용이 있는지. [normalizeDiaryText]를 거친 글이 비어 있지 않은지와 같다. 글자를 입력할 때마다 부르므로 정리하지 않고 판정한다. */
fun hasDiaryText(text: CharSequence): Boolean {
    var started = false
    for (char in text) {
        if (!started && char.isLeadingMark()) continue
        started = true
        if (!char.isWhitespace()) return true
    }
    return false
}

/** 글이 있는 첫 줄. 한 줄만 보여줄 때 앞의 빈칸에 밀려 글이 안 보이지 않도록 앞뒤 공백은 뗀다. */
fun firstWrittenLine(text: String): String = text.lineSequence().firstOrNull(::hasDiaryText).orEmpty().trim()

private fun Char.isLeadingMark() = this == '\uFEFF' || this == '\uFFFE'
