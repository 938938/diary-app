package com.localdiary.app.data

import java.text.Normalizer

/** 일기 하나의 최대 길이(`String.length`). 더 길면 폰이 DB에서 다시 읽지 못할 수 있다. */
const val MAX_ENTRY_LENGTH = 100_000

/**
 * 본문 정리. 일기 저장, 복구, 검색어가 모두 이 함수를 쓴다.
 * 줄바꿈을 `\n`으로, 한글 조합형(NFD)을 완성형(NFC)으로 맞춘다. 앞뒤 공백과 빈 줄은 건드리지 않는다.
 */
fun normalizeDiaryText(text: String): String =
    Normalizer.normalize(text.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC)
