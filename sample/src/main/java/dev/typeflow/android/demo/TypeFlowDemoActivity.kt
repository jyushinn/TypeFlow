package dev.typeflow.android.demo

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.typeflow.android.TypeFlowEditText
import dev.typeflow.android.TypeFlowTextView
import kotlin.math.roundToInt

class TypeFlowDemoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(24), dp(24), dp(24), dp(28))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(body)
            setOnApplyWindowInsetsListener { view, insets ->
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val systemBars = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                    )
                    val keyboard = insets.getInsets(WindowInsets.Type.ime())
                    view.setPadding(systemBars.left, systemBars.top, systemBars.right, maxOf(systemBars.bottom, keyboard.bottom))
                }
                insets
            }
        }

        val initialText = "连接Wi-Fi后重试。当前设备支持Android，剩余空间128GB。"
        val enabled = savedInstanceState?.getBoolean(SPACING_ENABLED, true) ?: true

        val preview = TypeFlowTextView(this).apply {
            textSize = 24f
            autoSpace = enabled
            text = initialText
        }
        editor = TypeFlowEditText(this).apply {
            textSize = 24f
            setSingleLine(false)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            autoSpace = enabled
            setText(savedInstanceState?.getString(EDITED_TEXT) ?: initialText)
            if (savedInstanceState != null) {
                val start = savedInstanceState.getInt(SELECTION_START, length()).coerceIn(0, length())
                val end = savedInstanceState.getInt(SELECTION_END, start).coerceIn(0, length())
                setSelection(start, end)
            }
        }
        val toggle = Switch(this).apply {
            text = "自动间距"
            isChecked = enabled
            setOnCheckedChangeListener { _, checked ->
                preview.autoSpace = checked
                editor.autoSpace = checked
            }
        }

        body.addRow(TextView(this).apply {
            text = "TypeFlow"
            textSize = 28f
        })
        body.addRow(toggle, 12)
        body.addRow(TextView(this).apply {
            text = "只读文字"
            textSize = 16f
        }, 16)
        body.addRow(preview, 6)
        body.addRow(TextView(this).apply {
            text = "输入框"
            textSize = 16f
        }, 20)
        body.addRow(editor, 6)
        if (android.os.Build.VERSION.SDK_INT < 33) {
            body.addRow(TextView(this).apply {
                text = "此设备可以编辑和复制原文。自动间距需要 Android API 33 或更高版本。"
            }, 12)
        }
        setContentView(scroll)
        body.requestFocus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(SPACING_ENABLED, editor.autoSpace)
        outState.putString(EDITED_TEXT, editor.text.toString())
        outState.putInt(SELECTION_START, editor.selectionStart)
        outState.putInt(SELECTION_END, editor.selectionEnd)
        super.onSaveInstanceState(outState)
    }

    private lateinit var editor: TypeFlowEditText

    private fun LinearLayout.addRow(view: android.view.View, topMargin: Int = 0) {
        addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            this.topMargin = dp(topMargin)
        })
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val SPACING_ENABLED = "spacingEnabled"
        const val EDITED_TEXT = "editedText"
        const val SELECTION_START = "selectionStart"
        const val SELECTION_END = "selectionEnd"
    }
}
