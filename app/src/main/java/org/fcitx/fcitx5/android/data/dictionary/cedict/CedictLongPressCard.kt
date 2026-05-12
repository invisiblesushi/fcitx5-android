/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.dictionary.cedict

/**
 * Structured CC-CEDICT long-press “hover card” (pinyin headline, Han line, per-segment rows).
 */
data class CedictLongPressRow(
    val pinyin: String,
    val senses: List<String>,
)

data class CedictLongPressSegment(
    val word: String,
    val rows: List<CedictLongPressRow>,
)

data class CedictLongPressCard(
    val pinyinHeadline: String?,
    val hanLine: String,
    val segments: List<CedictLongPressSegment>,
) {
    fun toPlainText(): String = buildString {
        pinyinHeadline?.takeIf { it.isNotBlank() }?.let {
            append(it)
            append('\n')
        }
        append(hanLine)
        append("\n\n")
        segments.forEachIndexed { i, seg ->
            if (i > 0) append("\n\n")
            append(segmentPlainText(seg))
        }
    }.trim()

    private fun segmentPlainText(seg: CedictLongPressSegment): String = buildString {
        append(seg.word)
        append('\n')
        for (row in seg.rows) {
            if (row.pinyin.isNotBlank()) {
                append(row.pinyin)
                append('\n')
            }
            for (s in row.senses) {
                append("• ").append(s).append('\n')
            }
        }
    }.trimEnd()
}
