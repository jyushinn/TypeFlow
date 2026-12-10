package dev.typeflow.android

import android.content.Context
import android.text.Selection
import android.text.Spannable
import android.text.TextPaint
import android.util.AttributeSet
import android.widget.TextView
import dev.typeflow.android.internal.*

/**
 * Adds visual spacing at eligible text boundaries while Android lays out the text.
 * Spacing uses spans and preserves the source characters.
 */
open class TypeFlowTextView @JvmOverloads constructor(context:Context,attrs:AttributeSet?=null,defStyleAttr:Int=android.R.attr.textViewStyle):TextView(context,attrs,defStyleAttr) {
    private var ready=false
    private var source:CharSequence?=null
    private var sourceType=BufferType.NORMAL
    private var measuredWidthSpec:Int?=null
    private var spacingPaint:TextPaint?=null
    private var spacingSettings:NativeSpacingSettings?=null
    private var spacingBuffer:NativeIndexedSpannable?=null
    private var spacingStyleRevision=-1L
    private var immutableDisplay:CharSequence?=null
    private object IndexedDisplay:android.text.method.TransformationMethod {
        override fun getTransformation(source:CharSequence,view:android.view.View):CharSequence =
            if(source is Spannable)source else (view as? TypeFlowTextView)?.immutableDisplay ?: source
        override fun onFocusChanged(view:android.view.View,source:CharSequence,focused:Boolean,direction:Int,previous:android.graphics.Rect?) {}
    }
    private var cachedSource:String?=null
    private var cachedStyled=false
    private var cachedText:CharSequence?=null
    private var cachedParams:Any?=null
    private var cachedProtectionReason=""
    private var rejectedWidth=0
    private data class EdgeValidation(val layout:android.text.Layout,val text:NativeIndexedSpannable,val revision:Long,
        val width:Int,val paint:TextPaint,val settings:NativeSpacingSettings,val locale:java.util.Locale)
    private var edgeValidation:EdgeValidation?=null
    val measuredAutospaceEdgeGaps:Int get()=layout?.let(::measuredEdgeGaps) ?: 0
    private fun measuredEdgeGaps(actual:android.text.Layout):Int {
        if(android.os.Build.VERSION.SDK_INT<33)return countAutospaceEdgeGaps(actual)
        val e=actual.text as? NativeIndexedSpannable
        if(e!=null && (!e.typographyStable || e is NativeSpacingEditable)) {edgeValidation=null;return countAutospaceEdgeGaps(actual)}
        val revision=e?.typographyRevision
        val settings=nativeSpacingSettings(this);val locale=java.util.Locale.getDefault()
        val previous=edgeValidation
        if(previous!=null && previous.layout===actual && previous.text===e && previous.revision==e.typographyRevision &&
            previous.width==actual.width && previous.paint.equalsForTextMeasurement(paint) && previous.settings==settings && previous.locale==locale)return 0
        edgeValidation=null
        val gaps=countAutospaceEdgeGaps(actual)
        // Only native layouts with immutable owned horizontal metrics can retain their edge check.
        if(gaps==0 && e!=null && e.typographyStable && e.typographyRevision==revision && paint.javaClass==TextPaint::class.java && actual.text===e && (transformationMethod==null || transformationMethod===IndexedDisplay) && ellipsize==null && maxLines==Int.MAX_VALUE &&
            e.onlyOwnedHorizontal) {
            edgeValidation=EdgeValidation(actual,e,e.typographyRevision,actual.width,TextPaint(paint),settings,locale)
        }
        return gaps
    }
    var spacingProtectionReason="";private set
    /** Enables visual spacing on API 33 and later. Defaults to true. */
    var autoSpace=true
        set(value) {
            if(field==value)return
            field=value
            if(!ready)return
            spacingProtectionReason=""
            showSource(true)
        }
    init {
        val attributes=context.obtainStyledAttributes(attrs,intArrayOf(android.R.attr.bufferType),defStyleAttr,0)
        try {sourceType=BufferType.values()[attributes.getInt(0,0).coerceIn(0,2)]} finally {attributes.recycle()}
        autoSpace=applyNativeDefaults(this,attrs,defStyleAttr,false)
        setSpannableFactory(object:Spannable.Factory() {
            override fun newSpannable(source:CharSequence):Spannable =
                if(autoSpace)NativeIndexedSpannable(source) else super.newSpannable(source)
        })
        if(transformationMethod==null)super.setTransformationMethod(IndexedDisplay)
        ready=true;setText(super.getText(),sourceType)
    }
    override fun setText(value:CharSequence?,type:BufferType?) {
        if(!ready) {super.setText(value,type);return}
        source=if(value is android.text.Spanned && countAutospaceSpans(value)>0)android.text.SpannableString(value).apply {
            getSpans(0,length,AutospaceGlyphSpan::class.java).forEach(::removeSpan)
            getSpans(0,length,android.text.NoCopySpan::class.java).forEach(::removeSpan)
        } else value
        sourceType=type ?: BufferType.NORMAL
        spacingProtectionReason=""
        showSource(false)
    }
    private fun captureDisplayedSource() {
        val current=text
        val plain=current.toString()
        val spans=(current as? android.text.Spanned)?.getSpans(0,current.length,Any::class.java)?.filter {
            it !is AutospaceGlyphSpan && it !== transformationMethod && it !is android.text.NoCopySpan
        }.orEmpty()
        source=if(spans.isEmpty())plain else {
            // Stage without observers, then freeze without dispatching SpanWatcher callbacks.
            val batch=NativeSpanBatch(plain)
            val styled=current as android.text.Spanned
            spans.forEach {batch.add(it,styled.getSpanStart(it),styled.getSpanEnd(it),styled.getSpanFlags(it))}
            android.text.SpannedString(batch)
        }
    }
    private fun showSource(keepSelection:Boolean) {
        edgeValidation=null
        // A refresh must retain styles added or removed after the original bind.
        if(keepSelection)captureDisplayedSource()
        val value=source ?: ""
        val a=selectionStart;val b=selectionEnd
        val allowed=autoSpace && (transformationMethod===IndexedDisplay || nativeTransformationAllowsSpacing(this))
        val cacheable=allowed && sourceType!=BufferType.EDITABLE && android.os.Build.VERSION.SDK_INT>=33 &&
            (value is String || value is android.text.Spanned && value !is android.text.Editable && value.length<=65536 &&
                value.getSpans(0,value.length,Any::class.java).all {span->
                    span.javaClass==android.text.style.ForegroundColorSpan::class.java ||
                        span.javaClass==android.text.style.BackgroundColorSpan::class.java ||
                        span.javaClass==android.text.style.LineHeightSpan.Standard::class.java ||
                        span is NativeTypographyLayoutSpan && span is android.text.style.LineHeightSpan &&
                        span !is android.text.style.MetricAffectingSpan && span !is android.text.style.LeadingMarginSpan &&
                        span !is android.text.style.TabStopSpan && span !is android.text.style.AlignmentSpan
                })
        val params=if(cacheable)textMetricsParams else null
        val plain=if(cacheable)value.toString() else null
        val candidate=if(cacheable && cachedSource==plain && cachedParams==params &&
            sameSpacingPaint(spacingPaint,paint) && spacingSettings==nativeSpacingSettings(this)) {
            spacingProtectionReason=cachedProtectionReason
            if(cachedProtectionReason.isNotEmpty())value
            else if(value is String && !cachedStyled)cachedText!!
            else {
                // Reuse only owned gaps; every bind carries the caller's current style objects and ranges.
                val batch=NativeSpanBatch(value)
                val previous=cachedText as android.text.Spanned
                previous.getSpans(0,previous.length,AutospaceGlyphSpan::class.java).forEach {
                    batch.add(it,previous.getSpanStart(it),previous.getSpanEnd(it),previous.getSpanFlags(it))
                }
                NativeIndexedSpannable(batch)
            }
        } else {
            val spaced=if(!allowed)value else nativeAutospaceCandidate(value,paint,true,nativeAutospaceDirection(this),
                if(android.os.Build.VERSION.SDK_INT>=33)lineBreakStyle else 0,if(android.os.Build.VERSION.SDK_INT>=33)lineBreakWordStyle else 0)
            cachedSource=null;cachedText=null;cachedParams=null;cachedProtectionReason=""
            if(cacheable && countAutospaceSpans(spaced)>0) {
                // Reuse boundary/span data only; native layout still owns measurement, breaks and caret geometry.
                spaced.also {cachedSource=plain;cachedStyled=value is android.text.Spanned;cachedText=it;cachedParams=params}
            } else spaced
        }
        // Keep native NORMAL/BoringLayout semantics; only the immutable display keeps our fast span index.
        immutableDisplay=if(sourceType==BufferType.NORMAL && movementMethod==null && transformationMethod===IndexedDisplay)candidate as? NativeIndexedSpannable else null
        super.setText(candidate,sourceType)
        // TextView can relayout immediately without requesting measurement; spacing must still be checked.
        if(countAutospaceSpans(candidate)>0)forceLayout()
        spacingPaint=if(autoSpace)TextPaint(paint) else null
        spacingSettings=if(autoSpace)nativeSpacingSettings(this) else null
        spacingBuffer=if(autoSpace)text as? NativeIndexedSpannable else null
        spacingStyleRevision=spacingBuffer?.layoutStyleRevision ?: -1L
        if(keepSelection && a>=0 && b>=0 && text is Spannable)Selection.setSelection(text as Spannable,a.coerceAtMost(length()),b.coerceAtMost(length()))
    }
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        if(autoSpace) {
            val current=text as? NativeIndexedSpannable
            // Caller-provided spans can change text metrics while the base Paint stays the same.
            val changed=!sameSpacingPaint(spacingPaint,paint) || spacingSettings!=nativeSpacingSettings(this) ||
                current!=null && (current!==spacingBuffer || current.layoutStyleRevision!=spacingStyleRevision)
            if(changed || spacingProtectionReason.isNotEmpty() && measuredWidthSpec!=null && measuredWidthSpec!=widthMeasureSpec) {
                if(measuredWidthSpec!=widthMeasureSpec) {cachedSource=null;cachedText=null;cachedParams=null;cachedProtectionReason=""}
                spacingProtectionReason="";showSource(true)
            }
        }
        measuredWidthSpec=widthMeasureSpec
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        if(autoSpace && cachedProtectionReason.isNotEmpty() && layout?.width!=rejectedWidth) {
            cachedSource=null;cachedText=null;cachedParams=null;cachedProtectionReason=""
            spacingProtectionReason="";showSource(true)
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        }
        if(autoSpace && layout!=null && measuredEdgeGaps(layout)>0) {
            spacingProtectionReason="line-edge"
            captureDisplayedSource()
            if(cachedSource==source?.toString() && cachedSource!=null) {cachedText=source;cachedProtectionReason=spacingProtectionReason;rejectedWidth=layout.width}
            val a=selectionStart;val b=selectionEnd
            immutableDisplay=null
            super.setText(source ?: "",sourceType)
            if(a>=0 && b>=0 && text is Spannable)Selection.setSelection(text as Spannable,a.coerceAtMost(length()),b.coerceAtMost(length()))
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        }
    }
}
