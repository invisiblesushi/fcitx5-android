/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.gloss

import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.data.dictionary.cedict.CedictLongPressCard
import org.fcitx.fcitx5.android.data.dictionary.cedict.CeDict
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme

/**
 * Offline Chinese→English gloss for candidate rows (pinyin learner UI).
 *
 * **Edge cases (until JNI exposes structured candidate + comment):**
 * - [candidateText] may merge Han characters with Latin or punctuation; we trim and pass the string
 *   as-is to the dictionary layer, which may only index common forms.
 * - Multi-character candidates without a single headword are glossed via greedy longest-match
 *   segmentation over Han text (e.g. 我喜欢你 → 我 · … · 喜欢 · … · 你 · …).
 */
object ChineseEnglishGlossLookup {

    @Volatile
    var currentIme: InputMethodEntry? = null

    fun shouldLookup(ime: InputMethodEntry?): Boolean {
        if (!AppPrefs.getInstance().keyboard.showCandidateCeGloss.getValue()) return false
        if (ime == null) return false
        // Gloss dictionary is for the Pinyin family only (see settings toggle on Pinyin dict screen).
        return ime.uniqueName == "pinyin" || ime.uniqueName == "shuangpin"
    }

    fun lookup(candidateText: String, ime: InputMethodEntry? = currentIme): String? {
        if (!shouldLookup(ime)) return null
        val trimmed = candidateText.trim()
        if (trimmed.isEmpty()) return null
        return CeDict.lookupBarShort(trimmed)
    }

    /** Full CC-CEDICT-style explanation (long-press). */
    fun lookupDetailed(candidateText: String, ime: InputMethodEntry? = currentIme): String? {
        if (!shouldLookup(ime)) return null
        val trimmed = candidateText.trim()
        if (trimmed.isEmpty()) return null
        return CeDict.lookupBarDetailed(trimmed)
    }

    /** Pinyin headline + Han + per-word full CC-CEDICT gloss (long-press popup), plain text. */
    fun lookupLongPressCard(candidateText: String, ime: InputMethodEntry? = currentIme): String? {
        if (!shouldLookup(ime)) return null
        val trimmed = candidateText.trim()
        if (trimmed.isEmpty()) return null
        return CeDict.buildLongPressCard(trimmed)?.toPlainText()
    }

    /** Same as [lookupLongPressCard] but with theme colors (pinyin muted, Han bold, bullets body). */
    fun lookupLongPressCardStyled(
        candidateText: String,
        theme: Theme,
        ime: InputMethodEntry? = currentIme,
    ): CharSequence? {
        if (!shouldLookup(ime)) return null
        val trimmed = candidateText.trim()
        if (trimmed.isEmpty()) return null
        val card = CeDict.buildLongPressCard(trimmed) ?: return null
        return styleLongPressCard(theme, card)
    }

    /**
     * Compact “hover” card: pinyin line, Han, then each segment on one line (Han + full CC-CEDICT
     * senses joined). For the press-and-hold popup; use [lookupLongPressCardStyled] for the
     * scrollable pinned view.
     */
    fun lookupHoverSummaryStyled(
        candidateText: String,
        theme: Theme,
        ime: InputMethodEntry? = currentIme,
    ): CharSequence? {
        if (!shouldLookup(ime)) return null
        val trimmed = candidateText.trim()
        if (trimmed.isEmpty()) return null
        val card = CeDict.buildLongPressCard(trimmed) ?: return null
        return buildSpannedString {
            card.pinyinHeadline?.takeIf { it.isNotBlank() }?.let { head ->
                color(theme.candidateCommentColor) { append(head) }
                append('\n')
            }
            color(theme.candidateTextColor) { append(card.hanLine) }
            append("\n\n")
            card.segments.forEachIndexed { i, seg ->
                if (i > 0) append('\n')
                bold {
                    color(theme.candidateTextColor) { append(seg.word) }
                }
                append(' ')
                val senses = seg.rows.flatMap { it.senses }
                val body = if (senses.isEmpty()) "—" else senses.joinToString("; ")
                color(theme.popupTextColor) { append(body) }
            }
        }
    }

    private fun styleLongPressCard(theme: Theme, card: CedictLongPressCard): CharSequence =
        buildSpannedString {
            card.pinyinHeadline?.takeIf { it.isNotBlank() }?.let { head ->
                color(theme.candidateCommentColor) { append(head) }
                append('\n')
            }
            color(theme.candidateTextColor) { append(card.hanLine) }
            append("\n\n")
            card.segments.forEachIndexed { i, seg ->
                if (i > 0) append("\n\n")
                bold {
                    color(theme.candidateTextColor) { append(seg.word) }
                }
                append('\n')
                for (row in seg.rows) {
                    if (row.pinyin.isNotBlank()) {
                        color(theme.candidateCommentColor) { append(row.pinyin) }
                        append('\n')
                    }
                    for (sense in row.senses) {
                        color(theme.popupTextColor) {
                            append("• ")
                            append(sense)
                        }
                        append('\n')
                    }
                }
            }
        }
}
