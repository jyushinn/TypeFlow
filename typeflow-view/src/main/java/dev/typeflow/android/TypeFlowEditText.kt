package dev.typeflow.android

import dev.typeflow.android.internal.*

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText

private val nativeBreakOverrideType:Class<*>? by lazy {
    try {Class.forName("android.text.style.LineBreakConfigSpan",false,TypeFlowEditText::class.java.classLoader)}
    catch(_:ClassNotFoundException) {null}
}

/**
 * Adds visual spacing to an Android editor while preserving the original editable text.
 * Spacing updates follow native input, selection, and line layout.
 */
open class TypeFlowEditText @JvmOverloads constructor(context:Context,attrs:android.util.AttributeSet?=null,defStyleAttr:Int=android.R.attr.editTextStyle):EditText(context,attrs,defStyleAttr) {
    /** Enables visual spacing on API 33 and later. Defaults to true. */
    var autoSpace=true
        set(value) { if(field==value)return
            field=value
            spacingValid=false;dirtyEvents=0;preparedBinding=null
            spacingProtectionReason=""
            if(value)refreshSpacing() else text?.let {e->e.removeSpan(suspendedParagraph);mutateNativeSpacing(e){e.getSpans(0,e.length,AutospaceGlyphSpan::class.java).forEach(e::removeSpan)}} }
    private val paragraphSpacing=NativeParagraphSpacing(this)
    // Optionally prepare spacing before the first layout at a known width.
    internal var prepareFirstLayoutEnabled=false
    /** Experimental control for validating spacing per paragraph. */
    var paragraphSpacingEnabled=false
        set(value) {if(field==value)return;field=value;paragraphSpacing.invalidate();preparedBinding=null;spacingValid=false;refreshSpacing()}
    val paragraphSpacingBuildCount get()=paragraphSpacing.builds
    /** Experimental control for repainting spans moved by native text reflow. */
    var localShiftRepaintEnabled=false
        set(value) {field=value;(text as? NativeSpacingEditable)?.localShiftRepaint=value}
    var onSourceChanged:((String)->Unit)?=null
    private var preparedHeightText:Editable?=null
    var prepareParagraphHeights:((CharSequence)->CharSequence)?=null
        set(value) {field=value;preparedHeightText=null}
    var prepareIndependentHeight:((CharSequence)->CharSequence)?=null
        set(value) {field=value;preparedHeightText=null}
    fun consumePreparedParagraphHeights(value:Editable):Boolean {
        if(preparedHeightText!==value)return false
        preparedHeightText=null;return true
    }
    private var inputMutationDepth=0
    private var dirtyStart=0
    private var dirtyEnd=0
    private var dirtyEvents=0
    private var spacingValid=false
    private var validatedWidth=0
    private val suspendedParagraph=android.text.NoCopySpan.Concrete()
    private var spacingPaint:android.text.TextPaint?=null
    private var spacingSettings:NativeSpacingSettings?=null
    private val rejectedLayouts=android.util.LruCache<String,Boolean>(4)
    private var rejectedWidth=0
    private var rejectedPaint:android.text.TextPaint?=null
    private var rejectedSettings:NativeSpacingSettings?=null
    private var rejectedDirection:android.text.TextDirectionHeuristic?=null
    private var rejectedLocale:java.util.Locale?=null
    private fun updateRejectedContext(width:Int,settings:NativeSpacingSettings) {
        val direction=nativeAutospaceDirection(this);val locale=java.util.Locale.getDefault()
        if(rejectedWidth!=width || !sameSpacingPaint(rejectedPaint,paint) || rejectedSettings!=settings || rejectedDirection!=direction || rejectedLocale!=locale) {
            rejectedLayouts.evictAll();rejectedWidth=width;rejectedPaint=android.text.TextPaint(paint)
            rejectedSettings=settings;rejectedDirection=direction;rejectedLocale=locale
        }
    }
    private data class PreparedBinding(val text:NativeSpacingEditable,val paint:android.text.TextPaint,val settings:NativeSpacingSettings,val revision:Long,val direction:android.text.TextDirectionHeuristic,val rtl:Boolean)
    private var preparedBinding:PreparedBinding?=null
    init {
        autoSpace=applyNativeDefaults(this,attrs,defStyleAttr,true)
        setEditableFactory(object:Editable.Factory() {
            override fun newEditable(source:CharSequence):Editable {
                // A display widget may supply already-spaced text. The editor owns its spacing.
                val unspaced = withoutAutospaceSpans(source)
                if(!autoSpace || paragraphSpacingEnabled) {
                    val prepared=prepareIndependentHeight?.invoke(unspaced) ?: if(unspaced is String)prepareParagraphHeights?.invoke(unspaced) else null
                    return NativeSpacingEditable(prepared ?: unspaced){autoSpace}.also {it.localShiftRepaint=localShiftRepaintEnabled;if(prepared!=null)preparedHeightText=it}
                }
                val direction=nativeAutospaceDirection(this@TypeFlowEditText)
                val knownRejected=source is String && rejectedLayouts.get(source)==true && layout?.width==rejectedWidth &&
                    sameSpacingPaint(rejectedPaint,paint) && rejectedSettings==nativeSpacingSettings(this@TypeFlowEditText) &&
                    rejectedDirection==direction && rejectedLocale==java.util.Locale.getDefault()
                // The native constructor indexes the full batch before editor watchers are attached.
                val prepared=if(!knownRejected && nativeTransformationAllowsSpacing(this@TypeFlowEditText))nativeAutospaceCandidate(unspaced,paint,true,direction,
                    if(android.os.Build.VERSION.SDK_INT>=33)lineBreakStyle else 0,if(android.os.Build.VERSION.SDK_INT>=33)lineBreakWordStyle else 0) else unspaced
                val heights=prepareIndependentHeight?.invoke(prepared) ?: if(source is String)prepareParagraphHeights?.invoke(prepared) else null
                val result=NativeSpacingEditable(heights ?: prepared){autoSpace}.also {it.localShiftRepaint=localShiftRepaintEnabled}
                if(heights!=null)preparedHeightText=result
                // Record prepared metrics for plain text. Styled text requires full validation.
                preparedBinding=if(source is String && countAutospaceSpans(result)>0)
                    PreparedBinding(result,android.text.TextPaint(paint),nativeSpacingSettings(this@TypeFlowEditText),result.typographyRevision,direction,direction.isRtl(source,0,source.length)) else null
                return result
            }
        })
        addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {
                if(preparedBinding?.text===s)preparedBinding=null
                if(preparedHeightText===s)preparedHeightText=null
            }
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {
                dirtyStart=start;dirtyEnd=start+count;dirtyEvents++
                if(paragraphSpacingEnabled)paragraphSpacing.textChanged(start,before,count)
            }
            override fun afterTextChanged(s:Editable?) {
                if(inputMutationDepth==0)refreshSpacing()
                onSourceChanged?.invoke(s.toString())
            }
        })
    }
    private inline fun changeInput(block:()->Boolean):Boolean {
        if(!autoSpace)return block()
        val outer=inputMutationDepth==0
        if(outer)beginBatchEdit()
        inputMutationDepth++
        try {return block()} finally {
            inputMutationDepth--
            // The watcher fires inside the native mutation; refresh once after composition settles.
            try {if(inputMutationDepth==0)refreshSpacing()} finally {if(outer)endBatchEdit()}
        }
    }
    private fun onlyOwnedHeights(e:Spanned)=e.getSpans(0,e.length,android.text.style.ParagraphStyle::class.java).all {
        it is NativeTypographyLayoutSpan && it is android.text.style.LineHeightSpan &&
            it !is android.text.style.LeadingMarginSpan && it !is android.text.style.TabStopSpan && it !is android.text.style.AlignmentSpan
    }
    private fun hasNativeBreakOverride(e:Spanned):Boolean {
        if(e is NativeSpacingEditable && e.ownedHorizontalQueryProof)return false
        if(e is NativeSpacingEditable || e.javaClass==NativeIndexedSpannable::class.java) {
            nativeBreakOverrideType?.let {return e.getSpans(0,e.length,it).isNotEmpty()}
        }
        return e.getSpans(0,e.length,Any::class.java).any(::nativeBreakOverride)
    }
    /** Rechecks visual spacing against the current text and Android layout settings. */
    private fun refreshSpacing() {
        spacingValidationLength=0
        if(!autoSpace)return
        if(paragraphSpacingEnabled && paragraphSpacing.refresh()) {
            dirtyEvents=0;spacingProtectionReason=paragraphSpacing.reason;spacingValidationLength=paragraphSpacing.validationLength;return
        }
        spacingProtectionReason=""
        val e=text ?: return
        val ownedProof=e is NativeSpacingEditable && e.ownedHorizontalQueryProof
        if(hasNativeBreakOverride(e)) {
            preparedBinding=null;dirtyEvents=0;spacingValid=false
            spacingProtectionReason="line-break-style"
            e.removeSpan(suspendedParagraph)
            mutateNativeSpacing(e){e.getSpans(0,e.length,AutospaceGlyphSpan::class.java).forEach(e::removeSpan)}
            return
        }
        val prepared=preparedBinding
        val actual=layout
        if(prepared?.text===e && prepared.revision==prepared.text.typographyRevision &&
            sameSpacingPaint(prepared.paint,paint) && prepared.settings==nativeSpacingSettings(this) &&
            prepared.direction==nativeAutospaceDirection(this) && prepared.rtl==prepared.direction.isRtl(e,0,e.length) &&
            transformationMethod==null && maxLines==Int.MAX_VALUE && ellipsize==null &&
            BaseInputConnection.getComposingSpanStart(e)<0 && actual?.text===e && actual.width>0 &&
            actual.getLineEnd(actual.lineCount-1)==e.length) {
            preparedBinding=null;dirtyEvents=0;spacingValid=false
            spacingPaint=android.text.TextPaint(paint);spacingSettings=nativeSpacingSettings(this)
            if(countAutospaceEdgeGaps(actual)>0) {
                spacingProtectionReason="line-edge"
                updateRejectedContext(actual.width,nativeSpacingSettings(this))
                if(e.length<=65536)rejectedLayouts.put(e.toString(),true)
                mutateNativeSpacing(e){e.getSpans(0,e.length,AutospaceGlyphSpan::class.java).forEach(e::removeSpan)}
            } else {spacingValid=true;validatedWidth=actual.width}
            return
        }
        val events=dirtyEvents;dirtyEvents=0
        val replacements by lazy(LazyThreadSafetyMode.NONE) {e.getSpans(0,e.length,ReplacementSpan::class.java)}
        val business=if(ownedProof)emptyList() else replacements.filter {it !is AutospaceGlyphSpan}
        val composingStart=BaseInputConnection.getComposingSpanStart(e)
        val composeSpacing=composingStart>=0 && business.isEmpty() &&
            (ownedProof || e.getSpans(0,e.length,android.text.style.MetricAffectingSpan::class.java).all {it is AutospaceGlyphSpan} && onlyOwnedHeights(e))
        val applySpacing=nativeTransformationAllowsSpacing(this) && (composingStart<0 || composeSpacing)
        if(!applySpacing && replacements.none {it is AutospaceGlyphSpan}) {
            spacingValid=false;e.removeSpan(suspendedParagraph);return
        }
        val suspendedStart=e.getSpanStart(suspendedParagraph)
        val suspendedEnd=e.getSpanEnd(suspendedParagraph)
        val plain=e.toString()
        val settings=nativeSpacingSettings(this)
        val width=layout?.width ?: 0
        updateRejectedContext(width,settings)
        // Exact text/width rejections only; owned heights do not change horizontal layout.
        val cacheable=applySpacing && composingStart<0 && plain.length<=65536 && business.isEmpty() &&
            (ownedProof || e.getSpans(0,e.length,android.text.style.MetricAffectingSpan::class.java).all {it is AutospaceGlyphSpan} &&
            onlyOwnedHeights(e))
        if(cacheable && rejectedLayouts.get(plain)==true) {
            spacingProtectionReason="line-edge";spacingValid=false
            e.removeSpan(suspendedParagraph)
            mutateNativeSpacing(e){replacements.filterIsInstance<AutospaceGlyphSpan>().forEach(e::removeSpan)}
            return
        }
        val sameContext=spacingValid && layout?.width==validatedWidth && sameSpacingPaint(spacingPaint,paint) && spacingSettings==nativeSpacingSettings(this)
        if(composingStart>=0 && !composeSpacing && nativeTransformationAllowsSpacing(this) && sameContext && events<=1 && business.isEmpty() &&
            (ownedProof || onlyOwnedHeights(e))) {
            // Keep IME composition native in the touched paragraphs; other validated paragraphs retain spacing.
            val start=minOf(composingStart,if(events==1)dirtyStart else composingStart,if(suspendedStart>=0)suspendedStart else composingStart)
            val end=maxOf(BaseInputConnection.getComposingSpanEnd(e),if(events==1)dirtyEnd else composingStart)
            val from=plain.lastIndexOf('\n',start-1)+1
            val to=maxOf(if(suspendedEnd>=0)suspendedEnd else 0,plain.indexOf('\n',end).let {if(it<0)plain.length else it+1})
            mutateNativeSpacing(e){replacements.filterIsInstance<AutospaceGlyphSpan>().filter {e.getSpanStart(it)<to && e.getSpanEnd(it)>from}.forEach(e::removeSpan)}
            e.setSpan(suspendedParagraph,from,to,Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            return
        }
        // Plain paragraphs have independent native bidi/break context; styled or clipped text uses full validation.
        val local=applySpacing && sameContext && (events==1 || suspendedStart>=0) &&
            transformationMethod==null && maxLines==Int.MAX_VALUE && ellipsize==null && business.isEmpty() &&
            (ownedProof || e.getSpans(0,e.length,android.text.style.MetricAffectingSpan::class.java).all {it is AutospaceGlyphSpan} &&
            onlyOwnedHeights(e))
        spacingValid=false
        spacingPaint=android.text.TextPaint(paint);spacingSettings=nativeSpacingSettings(this)
        val editStart=if(suspendedStart>=0)minOf(suspendedStart,if(events==1)dirtyStart else suspendedStart) else dirtyStart
        val from=if(local)plain.lastIndexOf('\n',(editStart-1).coerceAtMost(plain.lastIndex))+1 else 0
        val to=if(local)maxOf(if(suspendedEnd>=0)suspendedEnd else 0,
            if(events==1)plain.indexOf('\n',dirtyEnd.coerceAtMost(plain.length)).let {if(it<0)plain.length else it+1} else suspendedEnd) else plain.length
        val candidates=if(local && ownedProof)e.getSpans(from,to,AutospaceGlyphSpan::class.java).toList() else replacements.filterIsInstance<AutospaceGlyphSpan>()
        val obsolete=candidates.filter {
            !local || e.getSpanStart(it)<to && e.getSpanEnd(it)>from
        }.toMutableSet()
        e.removeSpan(suspendedParagraph)
        if(!applySpacing && obsolete.isEmpty())return
        // Do not install spans until native layout provides the actual wrap/scroll width.
        if(applySpacing && layout==null)return
        val positions=obsolete.associateBy {e.getSpanStart(it) to e.getSpanEnd(it)}
        // Each remove/add reflows DynamicLayout, so retain unchanged boundaries.
        val direction=if(android.os.Build.VERSION.SDK_INT>=29)textDirectionHeuristic
            else nativeAutospaceDirection(this)
        val source=if(business.isEmpty())plain.substring(from,to) else android.text.SpannableString(plain).apply {
            // Keep caller-provided replacement spans in the bidirectional check and exclude editor watchers.
            business.forEach {span->setSpan(span,e.getSpanStart(span),e.getSpanEnd(span),e.getSpanFlags(span))}
        }
        spacingValidationLength=source.length
        val s=nativeAutospaceCandidate(source,paint,applySpacing,direction,if(android.os.Build.VERSION.SDK_INT>=33)lineBreakStyle else 0,if(android.os.Build.VERSION.SDK_INT>=33)lineBreakWordStyle else 0,
            if(composeSpacing)composingStart-from else -1,if(composeSpacing)BaseInputConnection.getComposingSpanEnd(e)-from else -1)
        (s as? NativeIndexedSpannable)?.cacheBatchTypeAbsence=(e as? NativeSpacingEditable)?.cacheBatchTypeAbsence==true
        val count=countAutospaceSpans(s)
        // A rejected complex paragraph must still disable spacing for the whole document.
        if(local && count==0 && source.any {c-> !(c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c.code in 0x4E00..0x9FA5 || c in " \n\r.,，。")}) {
            refreshSpacing();return
        }
        var protect=""
        if(count>0 && layout!=null) {
            val transformed=transformationMethod?.getTransformation(s,this) ?: s
            val targetWidth=layout.width.coerceAtLeast(1)
            val builder=android.text.StaticLayout.Builder.obtain(transformed,0,transformed.length,paint,targetWidth)
                .setIncludePad(includeFontPadding).setTextDirection(direction).setBreakStrategy(breakStrategy)
                .setHyphenationFrequency(hyphenationFrequency).setLineSpacing(lineSpacingExtra,lineSpacingMultiplier)
                .setMaxLines(maxLines).setEllipsize(ellipsize).setEllipsizedWidth(targetWidth).setJustificationMode(justificationMode)
            if(android.os.Build.VERSION.SDK_INT>=28)builder.setUseLineSpacingFromFallbacks(isFallbackLineSpacing)
            if(android.os.Build.VERSION.SDK_INT>=35)builder.setUseBoundsForWidth(useBoundsForWidth)
            if(android.os.Build.VERSION.SDK_INT>=33)builder.setLineBreakConfig(android.graphics.text.LineBreakConfig.Builder().setLineBreakStyle(lineBreakStyle).setLineBreakWordStyle(lineBreakWordStyle).build())
            if(countAutospaceEdgeGaps(builder.build())>0)protect="line-edge"
        }
        if(protect.isNotEmpty()) {
            spacingProtectionReason=protect
            if(cacheable)rejectedLayouts.put(plain,true)
            mutateNativeSpacing(e){e.getSpans(0,e.length,AutospaceGlyphSpan::class.java).forEach(e::removeSpan)}
            return
        }
        val additions=mutableListOf<Triple<AutospaceGlyphSpan,Int,Int>>()
        s.getSpans(0,s.length,AutospaceGlyphSpan::class.java).forEach { span ->
            val start=from+s.getSpanStart(span); val end=from+s.getSpanEnd(span)
            if(business.isNotEmpty() && e.getSpans(start,end,ReplacementSpan::class.java).any { it !is AutospaceGlyphSpan }) return@forEach
            val retained=positions[start to end]?.takeIf {it.left==span.left && it.right==span.right}
            if(retained!=null) obsolete.remove(retained) else additions+=Triple(span,start,end)
        }
        mutateNativeSpacing(e) {
            obsolete.forEach(e::removeSpan)
            additions.forEach {(span,start,end)->e.setSpan(span,start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}
        }
        spacingValid=applySpacing && (local || count>0)
        validatedWidth=layout?.width ?: 0
    }
    override fun getAutofillValue():android.view.autofill.AutofillValue? {
        val e=text
        // Use the spacing-free Autofill snapshot on the validated Android runtime.
        if(android.os.Build.VERSION.SDK_INT!=36 || !autoSpace || e !is NativeSpacingEditable || !e.ownedHorizontalQueryProof)return super.getAutofillValue()
        if(super.getAutofillType()!=android.view.View.AUTOFILL_TYPE_TEXT)return null
        var end=minOf(e.length,100000)
        if(end<e.length && end>0 && Character.isHighSurrogate(e[end-1]) && Character.isLowSurrogate(e[end]))end--
        // Keep native text/style serialization without cloning private non-Parcelable spacing spans.
        val snapshot=NativeSpanBatch(android.text.TextUtils.substring(e,0,end),false)
        e.getSpans(0,end,Any::class.java).forEach {span->
            if(span !is AutospaceGlyphSpan && span !is android.text.NoCopySpan)
                snapshot.add(span,e.getSpanStart(span).coerceAtLeast(0),e.getSpanEnd(span).coerceAtMost(end),e.getSpanFlags(span))
        }
        return android.view.autofill.AutofillValue.forText(snapshot)
    }
    private var measuredWidthSpec:Int?=null
    var spacingProtectionReason="";private set
    /** UTF-16 units submitted to the last spacing validation; zero means no new candidate. */
    var spacingValidationLength=0;private set
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        if(paragraphSpacingEnabled && autoSpace) {
            if(prepareFirstLayoutEnabled && layout==null && android.view.View.MeasureSpec.getMode(widthMeasureSpec)==android.view.View.MeasureSpec.EXACTLY) {
                val contentWidth=android.view.View.MeasureSpec.getSize(widthMeasureSpec)-compoundPaddingLeft-compoundPaddingRight
                if(contentWidth>0)paragraphSpacing.refresh(contentWidth)
            }
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            if(paragraphSpacing.refresh()) {
                if(paragraphSpacing.changed)super.onMeasure(widthMeasureSpec,heightMeasureSpec)
                if(paragraphSpacing.verify())super.onMeasure(widthMeasureSpec,heightMeasureSpec)
                dirtyEvents=0;spacingProtectionReason=paragraphSpacing.reason;spacingValidationLength=paragraphSpacing.validationLength
                return
            }
        }
        val beforeWidth=layout?.width
        val changed=autoSpace && (!sameSpacingPaint(spacingPaint,paint) || spacingSettings!=nativeSpacingSettings(this) || measuredWidthSpec!=widthMeasureSpec)
        measuredWidthSpec=widthMeasureSpec
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        if(autoSpace && (changed || beforeWidth!=layout?.width || spacingProtectionReason=="line-break-style" || text?.let(::hasNativeBreakOverride)==true)) {
            dirtyEvents=0
            refreshSpacing()
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        }
        if(autoSpace && layout!=null && countAutospaceEdgeGaps(layout)>0) {
            spacingProtectionReason="line-edge"
            spacingValid=false
            text?.let {e->mutateNativeSpacing(e){e.getSpans(0,e.length,AutospaceGlyphSpan::class.java).forEach(e::removeSpan)}}
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        }
    }
    override fun onCreateInputConnection(outAttrs:EditorInfo):InputConnection? {
        val native=super.onCreateInputConnection(outAttrs) ?: return null
        if(!autoSpace || !nativeTransformationAllowsSpacing(this))return native
        var connection:InputConnection=object:InputConnectionWrapper(native,false) {
            override fun setComposingText(text:CharSequence?,newCursorPosition:Int):Boolean = changeInput {super.setComposingText(text,newCursorPosition)}
            override fun setComposingRegion(start:Int,end:Int):Boolean = changeInput {super.setComposingRegion(start,end)}
            override fun finishComposingText():Boolean = changeInput {super.finishComposingText()}
            override fun commitText(text:CharSequence?,newCursorPosition:Int):Boolean = changeInput {super.commitText(text,newCursorPosition)}
            override fun deleteSurroundingText(beforeLength:Int,afterLength:Int):Boolean = changeInput {super.deleteSurroundingText(beforeLength,afterLength)}
            override fun deleteSurroundingTextInCodePoints(beforeLength:Int,afterLength:Int):Boolean = changeInput {super.deleteSurroundingTextInCodePoints(beforeLength,afterLength)}
        }
        // Keep new SDK parameter types out of connections created on older Android versions.
        if(android.os.Build.VERSION.SDK_INT>=33)connection=object:InputConnectionWrapper(connection,false) {
            override fun setComposingText(text:CharSequence,newCursorPosition:Int,attributes:android.view.inputmethod.TextAttribute?):Boolean = changeInput {super.setComposingText(text,newCursorPosition,attributes)}
            override fun setComposingRegion(start:Int,end:Int,attributes:android.view.inputmethod.TextAttribute?):Boolean = changeInput {super.setComposingRegion(start,end,attributes)}
            override fun commitText(text:CharSequence,newCursorPosition:Int,attributes:android.view.inputmethod.TextAttribute?):Boolean = changeInput {super.commitText(text,newCursorPosition,attributes)}
        }
        if(android.os.Build.VERSION.SDK_INT>=34)connection=object:InputConnectionWrapper(connection,false) {
            override fun replaceText(start:Int,end:Int,text:CharSequence,newCursorPosition:Int,attributes:android.view.inputmethod.TextAttribute?):Boolean = changeInput {super.replaceText(start,end,text,newCursorPosition,attributes)}
        }
        return connection
    }
}
