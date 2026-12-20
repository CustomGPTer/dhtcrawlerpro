// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.text.method.SingleLineTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton

/**
 * Pro 1.0.4: every password and passphrase box types as dots and only shows the text while the eye is pressed on.
 * The masking is applied last, because setSingleLine() after a password input type silently turns the masking off.
 */
object PasswordBox {
    /** Masks [field] and returns it inside a frame with an eye button at the end. Add the returned view, not the field. */
    fun wrap(field: EditText, tint: Int, centred: Boolean = false): View {
        val ctx = field.context
        val d = ctx.resources.displayMetrics.density
        val eye = (48 * d + .5f).toInt()
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        field.isSingleLine = true
        mask(field, true)
        val start = if (centred) field.paddingEnd + eye else field.paddingStart
        field.setPaddingRelative(start, field.paddingTop, field.paddingEnd + eye, field.paddingBottom)
        val button = ImageButton(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            imageTintList = ColorStateList.valueOf(tint)
            fun show(hidden: Boolean) {
                setImageResource(if (hidden) R.drawable.ic_eye else R.drawable.ic_eye_off)
                contentDescription = if (hidden) "Show password" else "Hide password"
            }
            show(true)
            setOnClickListener {
                val hidden = field.transformationMethod !is PasswordTransformationMethod
                mask(field, hidden)
                show(hidden)
            }
        }
        return FrameLayout(ctx).apply {
            addView(field, FrameLayout.LayoutParams(-1, -2))
            addView(button, FrameLayout.LayoutParams(eye, eye, Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }

    /** Hides (dots) or shows the text, keeping the cursor where it was. */
    fun mask(field: EditText, hidden: Boolean) {
        val a = field.selectionStart; val b = field.selectionEnd
        field.transformationMethod = if (hidden) PasswordTransformationMethod.getInstance() else SingleLineTransformationMethod.getInstance()
        if (a >= 0 && b >= 0) field.setSelection(a, b)
    }
}
