package dev.typeflow.android

import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.PasswordTransformationMethod
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import dev.typeflow.android.internal.AutospaceRules
import dev.typeflow.android.internal.countAutospaceEdgeGaps
import dev.typeflow.android.internal.countAutospaceSpans
import dev.typeflow.android.internal.spanWithAutospace
import dev.typeflow.android.test.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AutospaceRegressionTest {
    @Test
    fun xmlOverridesKeepSpacingAndNativeTextSettings() = onMainThread {
        val context = InstrumentationRegistry.getInstrumentation().context
        val fixture = LayoutInflater.from(context).inflate(R.layout.typeflow_native_defaults_test, null) as ViewGroup
        val display = fixture.getChildAt(0) as TypeFlowTextView
        val editor = fixture.getChildAt(1) as TypeFlowEditText

        assertFalse(display.autoSpace)
        assertEquals(Layout.BREAK_STRATEGY_SIMPLE, display.breakStrategy)
        assertEquals(Layout.HYPHENATION_FREQUENCY_NONE, display.hyphenationFrequency)
        assertFalse(editor.autoSpace)
        assertEquals(Layout.BREAK_STRATEGY_BALANCED, editor.breakStrategy)
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, editor.inputType)
        val defaultDisplay = TypeFlowTextView(context)
        val defaultEditor = TypeFlowEditText(context)
        assertTrue(defaultDisplay.autoSpace)
        assertTrue(defaultEditor.autoSpace)
        assertEquals(Layout.BREAK_STRATEGY_HIGH_QUALITY, defaultDisplay.breakStrategy)
        assertEquals(Layout.BREAK_STRATEGY_HIGH_QUALITY, defaultEditor.breakStrategy)
    }

    @Test
    fun punctuationDoesNotParticipateInAutospace() {
        assertEquals(listOf(2), AutospaceRules.boundaries("剩余128GB。"))
        assertEquals(listOf(2, 7), AutospaceRules.boundaries("连接Wi-Fi后重试"))
        assertEquals(emptyList<Int>(), AutospaceRules.boundaries("A「中文」B，C《书》D"))
    }

    @Test
    fun previewKeepsFourGapsAndTheExactSourceText() {
        val paint = TextPaint().apply { textSize = 48f }
        val spaced = spanWithAutospace(preview, paint, true)
        val expected = if (Build.VERSION.SDK_INT >= 33) 4 else 0

        assertEquals(expected, countAutospaceSpans(spaced))
        assertEquals(preview, spaced.toString())
        assertEquals(0, countAutospaceSpans(spanWithAutospace(preview, paint, false)))
    }

    @Test
    fun bindingStyledDisplayTextHonorsEditorSpacing() = onMainThread {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tint = ForegroundColorSpan(0xff2459ac.toInt())
        val display = TypeFlowTextView(context).apply {
            text = SpannableString(preview).apply {
                setSpan(tint, 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        layout(display, 1500)
        val displayText = display.text
        assertEquals(4, countAutospaceSpans(displayText))

        val editor = TypeFlowEditText(context).apply { autoSpace = false }
        editor.setText(displayText)
        layout(editor, 1500)
        assertEquals(0, countAutospaceSpans(editor.text))
        assertEquals(0, countAutospaceSpans(editor.layout.text))
        assertEquals(preview, editor.text.toString())
        assertEquals(0, editor.text.getSpanStart(tint))
        assertEquals(2, editor.text.getSpanEnd(tint))
        assertEquals(Spanned.SPAN_EXCLUSIVE_EXCLUSIVE, editor.text.getSpanFlags(tint))
        assertEquals(4, countAutospaceSpans(displayText))

        editor.autoSpace = true
        layout(editor, 1500)
        assertEquals(4, countAutospaceSpans(editor.layout.text))
        editor.autoSpace = false
        layout(editor, 1500)
        assertEquals(0, countAutospaceSpans(editor.layout.text))
    }

    @Test
    fun replacingTextWithStyledSubrangeKeepsAppSpansOnly() = onMainThread {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tint = ForegroundColorSpan(0xff2459ac.toInt())
        val display = TypeFlowTextView(context).apply {
            text = SpannableString("前连接Wi-Fi后重试尾").apply {
                setSpan(tint, 1, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        layout(display, 1500)
        assertEquals(2, countAutospaceSpans(display.text))
        val editor = TypeFlowEditText(context).apply {
            autoSpace = false
            setText("内容")
        }
        editor.text.replace(0, editor.length(), display.text, 1, display.length() - 1)
        assertEquals("连接Wi-Fi后重试", editor.text.toString())
        assertEquals(0, countAutospaceSpans(editor.text))
        assertEquals(0, editor.text.getSpanStart(tint))
        assertEquals(2, editor.text.getSpanEnd(tint))
        assertEquals(2, countAutospaceSpans(display.text))

        editor.autoSpace = true
        editor.transformationMethod = PasswordTransformationMethod.getInstance()
        editor.setText(display.text)
        layout(editor, 1500)
        assertEquals(0, countAutospaceSpans(editor.text))
    }

    @Test
    fun editorFiltersCannotRestoreImportedSpacing() = onMainThread {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tint = ForegroundColorSpan(0xff2459ac.toInt())
        val display = TypeFlowTextView(context).apply {
            text = SpannableString(preview).apply {
                setSpan(tint, 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        layout(display, 1500)
        val styledText = display.text
        assertEquals(4, countAutospaceSpans(styledText))

        val limited = TypeFlowEditText(context).apply {
            autoSpace = false
            filters = arrayOf(InputFilter.LengthFilter(10))
        }
        limited.text.append(styledText)
        assertEquals("连接Wi-Fi后重试", limited.text.toString())
        assertEquals(0, countAutospaceSpans(limited.text))
        assertEquals(0, limited.text.getSpanStart(tint))
        assertEquals(2, limited.text.getSpanEnd(tint))

        val custom = TypeFlowEditText(context).apply {
            autoSpace = false
            filters = arrayOf(InputFilter { _, _, _, _, _, _ -> styledText })
        }
        custom.text.append("paste")
        assertEquals(preview, custom.text.toString())
        assertEquals(0, countAutospaceSpans(custom.text))
        assertEquals(0, custom.text.getSpanStart(tint))
        assertEquals(2, custom.text.getSpanEnd(tint))
        assertEquals(4, countAutospaceSpans(styledText))
    }

    @Test
    fun narrowDisplayAndEditorKeepNativeLineEdges() = onMainThread {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val expected = if (Build.VERSION.SDK_INT >= 33) 4 else 0
        for (view in listOf(TypeFlowTextView(context), TypeFlowEditText(context))) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, 48f)
            view.setPadding(0, 0, 0, 0)
            view.text = preview
            layout(view, 1500)
            assertEquals(expected, countAutospaceSpans(view.layout.text))

            for (width in listOf(850, 672, 404, 320)) {
                layout(view, width)
                assertTrue("Expected wrapping at width ${width}px", view.lineCount > 1)
                assertEquals(0, countAutospaceEdgeGaps(view.layout))
                assertEquals(preview, view.text.toString())
                for (line in 0 until view.lineCount) {
                    val start = view.layout.getLineStart(line)
                    assertTrue("Punctuation started a line at ${width}px", preview[start] !in "。，")
                }
            }
        }
    }

    @Test
    fun replacingLatinTextThroughCompositionKeepsSourceAndCaret() = onMainThread {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val editor = TypeFlowEditText(context)
        editor.setText("连接Android网络。")
        layout(editor, 1200)
        val input = checkNotNull(editor.onCreateInputConnection(EditorInfo()))

        assertTrue(input.setSelection(2, 9))
        assertTrue(input.setComposingText("anzhuo", 1))
        assertTrue(input.commitText("安卓", 1))
        assertEquals("连接安卓网络。", editor.text.toString())
        assertEquals(4, editor.selectionStart)
        assertEquals(4, editor.selectionEnd)
    }

    private fun layout(view: TextView, width: Int) {
        view.layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, width, view.measuredHeight)
    }

    private fun onMainThread(test: () -> Unit) {
        var result = Result.success(Unit)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            result = runCatching(test)
        }
        result.getOrThrow()
    }

    private companion object {
        const val preview = "连接Wi-Fi后重试。当前设备支持Android，剩余空间128GB。"
    }
}
