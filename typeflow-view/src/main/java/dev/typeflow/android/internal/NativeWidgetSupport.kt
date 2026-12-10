package dev.typeflow.android.internal

import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.view.View
import android.widget.TextView

internal fun nativeAutospaceDirection(view:TextView):TextDirectionHeuristic {
    if(android.os.Build.VERSION.SDK_INT>=29)return view.textDirectionHeuristic
    return when(view.textDirection) {
        View.TEXT_DIRECTION_LTR->TextDirectionHeuristics.LTR
        View.TEXT_DIRECTION_RTL->TextDirectionHeuristics.RTL
        View.TEXT_DIRECTION_ANY_RTL->TextDirectionHeuristics.ANYRTL_LTR
        View.TEXT_DIRECTION_LOCALE->TextDirectionHeuristics.LOCALE
        View.TEXT_DIRECTION_FIRST_STRONG_RTL->TextDirectionHeuristics.FIRSTSTRONG_RTL
        else->if(view.layoutDirection==View.LAYOUT_DIRECTION_RTL)TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR
    }
}

internal data class NativeSpacingSettings(val direction:Int,val layoutDirection:Int,val strategy:Int,val hyphens:Int,
    val strictness:Int,val wordStyle:Int,val maxLines:Int,val ellipsize:android.text.TextUtils.TruncateAt?,val extra:Float,val multiplier:Float,val transformation:android.text.method.TransformationMethod?,val boundsWidth:Boolean,val justification:Int)
internal fun nativeSpacingSettings(view:TextView)=NativeSpacingSettings(view.textDirection,view.layoutDirection,view.breakStrategy,view.hyphenationFrequency,
    if(android.os.Build.VERSION.SDK_INT>=33)view.lineBreakStyle else 0,if(android.os.Build.VERSION.SDK_INT>=33)view.lineBreakWordStyle else 0,
    view.maxLines,view.ellipsize,view.lineSpacingExtra,view.lineSpacingMultiplier,view.transformationMethod,
    if(android.os.Build.VERSION.SDK_INT>=35)view.useBoundsForWidth else false,view.justificationMode)
internal fun sameSpacingPaint(a:android.text.TextPaint?,b:android.text.TextPaint):Boolean {
    if(a==null)return false
    if(android.os.Build.VERSION.SDK_INT>=28)return a.equalsForTextMeasurement(b)
    return a.textSize==b.textSize && a.typeface==b.typeface && a.letterSpacing==b.letterSpacing &&
        a.textScaleX==b.textScaleX && a.textSkewX==b.textSkewX && a.textLocales==b.textLocales &&
        a.fontFeatureSettings==b.fontFeatureSettings && a.fontVariationSettings==b.fontVariationSettings && a.flags==b.flags
}
internal fun nativeTransformationAllowsSpacing(view:TextView):Boolean = view.transformationMethod==null || view.transformationMethod is android.text.method.SingleLineTransformationMethod
