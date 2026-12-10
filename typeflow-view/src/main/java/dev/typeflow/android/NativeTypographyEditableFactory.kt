package dev.typeflow.android

import android.text.Editable
import dev.typeflow.android.internal.NativeSpacingEditable

/** Marks TypeFlow spans so caller-provided spans retain their Android notifications. */
interface NativeTypographyLayoutSpan

/** Owned height whose line calculation ignores span bounds and vertical origin. */
interface NativeIndependentLineHeightSpan:NativeTypographyLayoutSpan,android.text.style.LineHeightSpan {
    val nativeMetricsRevision:Long
}

fun bindNativeIndependentHeight(text:Editable,span:NativeIndependentLineHeightSpan,fallback:(()->Unit)?=null,context:()->Boolean) {
    (text as? NativeSpacingEditable)?.bindIndependentHeight(span,context,fallback)
}

fun nativeLayoutStyleRevision(text:CharSequence):Long=(text as? dev.typeflow.android.internal.NativeIndexedSpannable)?.layoutStyleRevision ?: 0L

/** Stage a fresh independent root before the native interval index is built. */
fun stageNativeIndependentHeight(source:CharSequence,span:NativeIndependentLineHeightSpan):CharSequence {
    if(source is android.text.Spanned && source.getSpans(0,source.length,android.text.style.LineHeightSpan::class.java)
        .any {it.javaClass!=span.javaClass})return source
    val batch=dev.typeflow.android.internal.NativeSpanBatch(source,copySpans=false)
    batch.add(span,0,source.length,android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    if(source is android.text.Spanned)source.getSpans(0,source.length,Any::class.java).forEach {
        if(it !is android.text.NoCopySpan && it.javaClass!=span.javaClass)
            batch.add(it,source.getSpanStart(it),source.getSpanEnd(it),source.getSpanFlags(it))
    }
    return batch
}

/** Native Editable with coalesced notifications for owned typography metadata only. */
class NativeTypographyEditableFactory(private val spacingEnabled:()->Boolean):Editable.Factory() {
    override fun newEditable(source:CharSequence):Editable=NativeSpacingEditable(source,spacingEnabled)
}

fun mutateOwnedTypography(text:Editable,block:()->Unit) {
    if(text is NativeSpacingEditable)text.mutateSpacing(block) else block()
}

/** Stage owned paragraph metadata before Android builds the Editable interval index. */
fun stageNativeParagraphHeights(source:CharSequence,span:(Int,Int)->NativeTypographyLayoutSpan):CharSequence {
    val batch=dev.typeflow.android.internal.NativeSpanBatch(source)
    if(source is android.text.Spanned)source.getSpans(0,source.length,dev.typeflow.android.internal.AutospaceGlyphSpan::class.java).forEach {
        batch.add(it,source.getSpanStart(it),source.getSpanEnd(it),source.getSpanFlags(it))
    }
    var a=0
    do {
        var b=a;while(b<source.length && source[b]!='\n')b++
        if(b<source.length)b++
        batch.add(span(a,b),a,b,android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        a=b
    } while(a<source.length)
    // Interleave freshly owned metadata so native copies do not insertion-sort two long groups.
    if(source.javaClass==dev.typeflow.android.internal.NativeIndexedSpannable::class.java &&
        (source as dev.typeflow.android.internal.NativeIndexedSpannable).typographyRevision==0L && source.onlyOwnedHorizontal &&
        source.getSpans(0,source.length,Any::class.java).all {it is dev.typeflow.android.internal.AutospaceGlyphSpan})batch.orderByStart()
    return batch
}
