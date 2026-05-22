/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.annotation.SuppressLint
import android.view.ViewGroup
import androidx.annotation.CallSuper
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.candidates.CandidateItemUi
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import splitties.dimensions.dp
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent
import splitties.views.setPaddingDp

open class HorizontalCandidateViewAdapter(val theme: Theme) :
    RecyclerView.Adapter<CandidateViewHolder>() {

    init {
        setHasStableIds(true)
    }

    var candidates: Array<String> = arrayOf()
        private set

    var glosses: Array<String?> = arrayOf()
        private set

    var total = -1
        private set

    @SuppressLint("NotifyDataSetChanged")
    fun updateCandidates(
        data: Array<String>,
        total: Int,
        glosses: Array<String?> = Array(data.size) { null },
    ) {
        require(glosses.size == data.size) {
            "glosses.size (${glosses.size}) must match candidates.size (${data.size})"
        }
        this.candidates = data
        this.glosses = glosses
        this.total = total
        notifyDataSetChanged()
    }

    /** Apply glosses resolved off the main thread; [candidates] must still match the current list. */
    @SuppressLint("NotifyDataSetChanged")
    fun updateGlosses(glosses: Array<String?>) {
        require(glosses.size == candidates.size) {
            "glosses.size (${glosses.size}) must match candidates.size (${candidates.size})"
        }
        this.glosses = glosses
        if (candidates.isNotEmpty()) {
            notifyItemRangeChanged(0, candidates.size)
        }
    }

    fun candidatesMatch(data: Array<String>): Boolean =
        candidates.size == data.size && candidates.contentEquals(data)

    override fun getItemCount() = candidates.size

    override fun getItemId(position: Int) = candidates.getOrNull(position).hashCode().toLong()

    @CallSuper
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CandidateViewHolder {
        val ui = CandidateItemUi(parent.context, theme, fixedFontSize = true)
        ui.root.apply {
            minimumWidth = dp(40)
            setPaddingDp(10, 0, 10, 0)
            layoutParams = RecyclerView.LayoutParams(wrapContent, matchParent)
        }
        return CandidateViewHolder(ui)
    }

    @CallSuper
    override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
        val text = candidates[position]
        holder.ui.setCandidate(text, glosses[position])
        holder.text = text
        holder.idx = position
    }

}
