package dev.typeflow.android

import android.annotation.SuppressLint
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.InputType
import android.text.Layout
import android.util.AttributeSet
import android.widget.TextView

/** Supplies fallbacks for line breaking, hyphenation, and multiline input. */
internal fun applyNativeDefaults(view: TextView, attrs: AttributeSet?, defStyleAttr: Int, editing: Boolean): Boolean {
    val explicitStyle = when (defStyleAttr) {
        android.R.attr.textViewStyle, android.R.attr.editTextStyle -> 0
        else -> defStyleAttr
    }
    val attributes = view.context.obtainStyledAttributes(attrs, R.styleable.TypeFlowNativeDefaults, explicitStyle, 0)
    try {
        if (!attributes.hasValue(R.styleable.TypeFlowNativeDefaults_android_breakStrategy)) {
            setHighQualityBreakStrategy(view)
        }
        if (!attributes.hasValue(R.styleable.TypeFlowNativeDefaults_android_hyphenationFrequency)) {
            view.hyphenationFrequency = if (Build.VERSION.SDK_INT >= 33) {
                Layout.HYPHENATION_FREQUENCY_NORMAL_FAST
            } else {
                Layout.HYPHENATION_FREQUENCY_NORMAL
            }
        }
        if (editing &&
            !attributes.hasValue(R.styleable.TypeFlowNativeDefaults_android_inputType) &&
            !attributes.hasValue(R.styleable.TypeFlowNativeDefaults_android_singleLine)
        ) {
            view.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            view.setSingleLine(false)
        }
        return attributes.getBoolean(R.styleable.TypeFlowNativeDefaults_typeFlowAutoSpace, true)
    } finally {
        attributes.recycle()
    }
}

// The compiler inlines 1, which is also Layout.BREAK_STRATEGY_HIGH_QUALITY on API 26.
@SuppressLint("InlinedApi")
private fun setHighQualityBreakStrategy(view: TextView) {
    view.breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
}
