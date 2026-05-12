/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.pressHighlightDrawable
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter

class CandidateItemUi(
    override val ctx: Context,
    theme: Theme,
    /**
     * When true (horizontal suggestion bar): no proportional shrinking; parent scrolls horizontally.
     * When false (expanded grid etc.): scale to fit narrow cells.
     */
    private val fixedFontSize: Boolean = false,
) : Ui {

    private val mainScaleMode =
        if (fixedFontSize) AutoScaleTextView.Mode.None else AutoScaleTextView.Mode.Proportional
    private val glossScaleMode =
        if (fixedFontSize) AutoScaleTextView.Mode.None else AutoScaleTextView.Mode.Proportional

    val text = view(::AutoScaleTextView) {
        scaleMode = mainScaleMode
        textSize = 20f // sp
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = gravityCenter
        setTextColor(theme.candidateTextColor)
    }

    val gloss = view(::AutoScaleTextView) {
        scaleMode = glossScaleMode
        textSize = 11f // sp
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = gravityCenter
        setTextColor(theme.candidateCommentColor)
        visibility = View.GONE
    }

    private val column = verticalLayout {
        gravity = Gravity.CENTER
        add(text, lParams(wrapContent, wrapContent))
        add(gloss, lParams(wrapContent, wrapContent))
    }

    override val root = view(::CustomGestureView) {
        background = pressHighlightDrawable(theme.keyPressHighlightColor)

        /**
         * @see org.fcitx.fcitx5.android.input.BaseInputView.showCandidateLongPressUi
         */
        longPressFeedbackEnabled = false

        add(column, lParams(wrapContent, matchParent) {
            gravity = Gravity.CENTER
        })
    }

    fun setCandidate(mainText: String, glossText: String?) {
        text.text = mainText
        if (glossText.isNullOrBlank()) {
            gloss.visibility = View.GONE
            gloss.text = ""
        } else {
            gloss.visibility = View.VISIBLE
            gloss.text = glossText
        }
    }
}
