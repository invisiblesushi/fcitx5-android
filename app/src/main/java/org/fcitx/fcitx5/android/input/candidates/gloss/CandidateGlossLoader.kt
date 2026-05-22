/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.gloss

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder

/**
 * Resolves English bar glosses off the main thread and applies them to candidate rows.
 */
object CandidateGlossLoader {

    suspend fun glossesForCandidates(
        candidates: Array<String>,
        ime: InputMethodEntry? = ChineseEnglishGlossLookup.currentIme,
    ): Array<String?> {
        if (!ChineseEnglishGlossLookup.shouldLookup(ime)) {
            return Array(candidates.size) { null }
        }
        return withContext(Dispatchers.IO) {
            Array(candidates.size) { i ->
                ChineseEnglishGlossLookup.lookup(candidates[i], ime)
            }
        }
    }

    /**
     * Show [text] immediately, then fill gloss when ready (cancels if the holder is rebound).
     */
    fun bindGlossAsync(
        scope: CoroutineScope,
        holder: CandidateViewHolder,
        text: String,
        position: Int,
        ime: InputMethodEntry? = ChineseEnglishGlossLookup.currentIme,
    ) {
        holder.glossJob?.cancel()
        holder.ui.setCandidate(text, null)
        if (!ChineseEnglishGlossLookup.shouldLookup(ime)) return
        holder.glossJob = scope.launch {
            val gloss = withContext(Dispatchers.IO) {
                ChineseEnglishGlossLookup.lookup(text, ime)
            }
            if (holder.text == text && holder.bindingAdapterPosition == position) {
                holder.ui.setCandidate(text, gloss)
            }
        }
    }

    fun cancel(holder: CandidateViewHolder) {
        holder.glossJob?.cancel()
        holder.glossJob = null
    }
}
