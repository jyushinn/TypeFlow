package dev.typeflow.android.internal

import android.text.*
import android.util.LruCache
import android.view.inputmethod.BaseInputConnection
import dev.typeflow.android.TypeFlowEditText

/** Caches spacing validation per paragraph. Editor and IME spans are scoped to the live buffer. */
internal class NativeParagraphSpacing(private val view:TypeFlowEditText) {
    private data class Candidate(val text:Spanned?,val rejected:Boolean)
    private val cache=object:LruCache<String,Candidate>(65536) {
        override fun sizeOf(key:String,value:Candidate)=key.length.coerceAtLeast(1)
    }
    private var paint:TextPaint?=null
    private var settings:NativeSpacingSettings?=null
    private var width=0
    private var locale:java.util.Locale?=null
    private var source:NativeSpacingEditable?=null
    private var revision=-1L
    private var dirtyStart=0
    private var dirtyEnd=Int.MAX_VALUE
    private var checkStart=Int.MAX_VALUE
    private var checkEnd=0
    private data class Change(val start:Int,val before:Int,val count:Int)
    private data class LongCandidate(val text:NativeIndexedSpannable,var rejected:Boolean)
    private var longCandidate:LongCandidate?=null
    private var previousLongCandidate:LongCandidate?=null
    private var change:Change?=null
    private var pendingChanges=0
    var incrementalLength=0;private set
    private val suspended=NoCopySpan.Concrete()
    var changed=false;private set
    var reason="";private set
    var validationLength=0;private set
    var builds=0;private set
    private fun forgetLong() {longCandidate=null;previousLongCandidate=null}
    fun invalidate() {source=null;revision=-1;dirtyStart=0;dirtyEnd=Int.MAX_VALUE;checkStart=Int.MAX_VALUE;checkEnd=0;cache.evictAll();forgetLong();change=null;pendingChanges=0}
    fun textChanged(start:Int,before:Int,count:Int) {
        pendingChanges++;change=if(pendingChanges==1)Change(start,before,count) else null
        fun shifted(end:Int)=if(end==Int.MAX_VALUE)end else if(end>=start+before)end+count-before else if(end>start)start+count else end
        dirtyStart=minOf(dirtyStart,start);dirtyEnd=maxOf(shifted(dirtyEnd),start+count)
        if(checkStart!=Int.MAX_VALUE) {checkStart=minOf(checkStart,start);checkEnd=maxOf(shifted(checkEnd),start+count)}
    }
    private fun paragraphStart(e:CharSequence,at:Int)=TextUtils.lastIndexOf(e,'\n',(at-1).coerceAtMost(e.length-1))+1
    private fun paragraphEnd(e:CharSequence,at:Int)=TextUtils.indexOf(e,'\n',at.coerceIn(0,e.length)).let {if(it<0)e.length else it+1}
    fun refresh(initialWidth:Int=0):Boolean {
        changed=false;incrementalLength=0
        val e=view.text as? NativeSpacingEditable ?: return false
        if(!e.ownedHorizontalQueryProof)e.getSpans(0,e.length,Any::class.java)
        val current=nativeSpacingSettings(view)
        if(!view.autoSpace || !e.ownedHorizontalQueryProof || current.transformation!=null ||
            current.maxLines!=Int.MAX_VALUE || current.ellipsize!=null || current.wordStyle!=0 || current.strictness !in 0..3) {
            invalidate();return false
        }
        val availableWidth=if(initialWidth>0)initialWidth else view.layout?.width ?: return true
        if(width!=availableWidth || !sameSpacingPaint(paint,view.paint) || settings!=current || locale!=java.util.Locale.getDefault()) {
            cache.evictAll();forgetLong();width=availableWidth;paint=TextPaint(view.paint);settings=current;locale=java.util.Locale.getDefault();dirtyStart=0;dirtyEnd=Int.MAX_VALUE
        }
        if(source!==e) {source=e;forgetLong();dirtyStart=0;dirtyEnd=Int.MAX_VALUE}
        if(dirtyStart==Int.MAX_VALUE && revision!=e.typographyRevision) {dirtyStart=0;dirtyEnd=Int.MAX_VALUE}
        val composing=BaseInputConnection.getComposingSpanStart(e)
        val suspendedStart=e.getSpanStart(suspended)
        val composingFrom=composing
        val composingTo=if(composing>=0)BaseInputConnection.getComposingSpanEnd(e) else -1
        val suspendedEnd=e.getSpanEnd(suspended)
        if(composingFrom!=suspendedStart || composingTo!=suspendedEnd) {
            if(suspendedStart>=0) {dirtyStart=minOf(dirtyStart,suspendedStart);dirtyEnd=maxOf(dirtyEnd,suspendedEnd)}
            if(composingFrom>=0) {dirtyStart=minOf(dirtyStart,composingFrom);dirtyEnd=maxOf(dirtyEnd,composingTo)}
        }
        if(dirtyStart==Int.MAX_VALUE)return true
        val from=paragraphStart(e,minOf(dirtyStart,if(suspendedStart>=0)suspendedStart else e.length,if(composing>=0)composing else e.length).coerceAtLeast(0))
        val to=paragraphEnd(e,maxOf(dirtyEnd.coerceAtMost(e.length),if(suspendedStart>=0)e.getSpanEnd(suspended) else 0,if(composing>=0)BaseInputConnection.getComposingSpanEnd(e) else 0))
        if(composing>=0 || suspendedStart>=0 || from!=0 || to!=e.length || TextUtils.indexOf(e,'\n')>=0)forgetLong()
        if(composing<0 && suspendedStart<0 && from==0 && to==e.length && incremental(e))return true
        val obsolete=e.getSpans(from,to,AutospaceGlyphSpan::class.java).filter {e.getSpanStart(it)<to && e.getSpanEnd(it)>from}.toMutableSet()
        val positions=obsolete.associateBy {e.getSpanStart(it) to e.getSpanEnd(it)}
        val additions=mutableListOf<Triple<AutospaceGlyphSpan,Int,Int>>()
        var at=from;var rejected=false
        while(at<to) {
            val end=paragraphEnd(e,at);val raw=TextUtils.substring(e,at,end)
            val result=if(composing>=0 && at<composingTo && end>composingFrom)candidate(raw,(composingFrom-at).coerceAtLeast(0),(composingTo-at).coerceAtMost(raw.length))
                else cache.get(raw) ?: candidate(raw).also {if(raw.length<=65536)cache.put(raw,it)}
            rejected=rejected || result.rejected
            result.text?.let {text->text.getSpans(0,text.length,AutospaceGlyphSpan::class.java).forEach {span->
                val a=at+text.getSpanStart(span);val b=at+text.getSpanEnd(span)
                val old=positions[a to b]?.takeIf {it.left==span.left && it.right==span.right && it.fontRelative==span.fontRelative}
                if(old!=null)obsolete.remove(old) else additions+=Triple(AutospaceGlyphSpan(span.left,span.right,span.fontRelative),a,b)
            }}
            at=end
        }
        mutateNativeSpacing(e) {obsolete.forEach(e::removeSpan);additions.forEach {(span,a,b)->e.setSpan(span,a,b,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}}
        if(composing>=0)e.setSpan(suspended,composingFrom,composingTo,Spanned.SPAN_INCLUSIVE_INCLUSIVE) else e.removeSpan(suspended)
        changed=obsolete.isNotEmpty() || additions.isNotEmpty();reason=if(rejected)"paragraph-line-edge" else if(composing>=0)"paragraph-composing" else ""
        validationLength=to-from;revision=e.typographyRevision;dirtyStart=Int.MAX_VALUE;dirtyEnd=0;change=null;pendingChanges=0
        checkStart=minOf(checkStart,from);checkEnd=maxOf(checkEnd,to)
        return true
    }
    private fun candidate(raw:String,composingFrom:Int=-1,composingTo:Int=-1):Candidate {
        builds++
        val s=nativeAutospaceCandidate(raw,view.paint,true,nativeAutospaceDirection(view),settings!!.strictness,settings!!.wordStyle,composingFrom,composingTo)
        // Carry the existing opt-in query proof into this pure-text preflight candidate.
        (s as? NativeIndexedSpannable)?.cacheBatchTypeAbsence=source?.cacheBatchTypeAbsence==true
        if(countAutospaceSpans(s)==0) {if(raw.length>65536)forgetLong();return Candidate(s,false)}
        val builder=StaticLayout.Builder.obtain(s,0,s.length,view.paint,width.coerceAtLeast(1))
            .setIncludePad(view.includeFontPadding).setTextDirection(nativeAutospaceDirection(view)).setBreakStrategy(view.breakStrategy)
            .setHyphenationFrequency(view.hyphenationFrequency).setLineSpacing(view.lineSpacingExtra,view.lineSpacingMultiplier)
            .setJustificationMode(view.justificationMode)
        if(android.os.Build.VERSION.SDK_INT>=28)builder.setUseLineSpacingFromFallbacks(view.isFallbackLineSpacing)
        if(android.os.Build.VERSION.SDK_INT>=35)builder.setUseBoundsForWidth(view.useBoundsForWidth)
        if(android.os.Build.VERSION.SDK_INT>=33)builder.setLineBreakConfig(android.graphics.text.LineBreakConfig.Builder().setLineBreakStyle(view.lineBreakStyle).setLineBreakWordStyle(view.lineBreakWordStyle).build())
        val rejected=countAutospaceEdgeGaps(builder.build())>0
        // Keep two short snapshots for local edits and undo. Longer paragraphs use full validation.
        if(composingFrom<0 && raw.length in 65537..131072 && raw.length==source?.length && raw.indexOf('\n')<0) {
            previousLongCandidate=longCandidate;longCandidate=LongCandidate(NativeIndexedSpannable(s),rejected)
        } else if(raw.length>65536)forgetLong()
        return if(rejected)Candidate(null,true) else Candidate(s,false)
    }

    private fun incremental(e:NativeSpacingEditable):Boolean {
        val old=longCandidate ?: return false
        val edit=change ?: return false
        val actual=view.layout ?: return false
        if(android.os.Build.VERSION.SDK_INT!=36 || e.spacingMutationActive || e.length !in 65537..131072 || pendingChanges!=1 ||
            e.typographyRevision!=revision+1 || actual !is DynamicLayout || actual.text!==e ||
            edit.before+edit.count>64 || edit.start<0 || edit.start+edit.before>old.text.length ||
            old.text.length+edit.count-edit.before!=e.length || e.hasBusinessSpanWatchers())return false
        val from=(edit.start-2).coerceAtLeast(0)
        val oldEnd=(edit.start+edit.before+2).coerceAtMost(old.text.length)
        val end=(edit.start+edit.count+2).coerceAtMost(e.length)
        fun safe(text:CharSequence,to:Int)=((from-2).coerceAtLeast(0) until (to+2).coerceAtMost(text.length)).all {
            val c=text[it];c.code<128 || c.code in 0x4E00..0x9FA5 || c=='，' || c=='。'
        }
        if(!safe(old.text,oldEnd) || !safe(e,end))return false
        val raw=e.toString()
        val previous=previousLongCandidate?.takeIf {TextUtils.equals(it.text,raw)}
        if(old.rejected && previous==null)return false
        val next=previous ?: run {
            val patched=NativeIndexedSpannable(old.text)
            patched.getSpans(from,oldEnd,AutospaceGlyphSpan::class.java).filter {patched.getSpanStart(it)<oldEnd && patched.getSpanEnd(it)>from}.forEach(patched::removeSpan)
            patched.replace(edit.start,edit.start+edit.before,raw,edit.start,edit.start+edit.count)
            val gap=view.paint.measureText("水")/8f
            fun latin(at:Int)=at in raw.indices && raw[at].let {it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9'}
            for(at in from until end)if(raw[at].code in 0x4E00..0x9FA5) {
                val left=if(latin(at-1))gap else 0f;val right=if(latin(at+1))gap else 0f
                if(left+right>0)patched.setSpan(AutospaceGlyphSpan(left,right,fontRelative=true),at,at+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if(!nativeAutospaceCachedContext(raw,patched,view.paint,nativeAutospaceDirection(view),settings!!.strictness))return false
            LongCandidate(patched,false)
        }
        val all=old.rejected || next.rejected
        val a=if(all)0 else from;val b=if(all)e.length else end
        val obsolete=e.getSpans(a,b,AutospaceGlyphSpan::class.java).filter {e.getSpanStart(it)<b && e.getSpanEnd(it)>a}.toMutableSet()
        val positions=obsolete.associateBy {e.getSpanStart(it) to e.getSpanEnd(it)}
        val additions=mutableListOf<Triple<AutospaceGlyphSpan,Int,Int>>()
        if(!next.rejected)next.text.getSpans(a,b,AutospaceGlyphSpan::class.java).filter {next.text.getSpanStart(it)<b && next.text.getSpanEnd(it)>a}.forEach {
            val start=next.text.getSpanStart(it);val stop=next.text.getSpanEnd(it)
            val retained=positions[start to stop]?.takeIf {span->span.left==it.left && span.right==it.right && span.fontRelative==it.fontRelative}
            if(retained!=null)obsolete.remove(retained) else additions+=Triple(AutospaceGlyphSpan(it.left,it.right,it.fontRelative),start,stop)
        }
        mutateNativeSpacing(e) {obsolete.forEach(e::removeSpan);additions.forEach {(span,start,stop)->e.setSpan(span,start,stop,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}}
        changed=obsolete.isNotEmpty() || additions.isNotEmpty();reason=if(next.rejected)"paragraph-line-edge" else ""
        validationLength=e.length;incrementalLength=end-from;revision=e.typographyRevision;dirtyStart=Int.MAX_VALUE;dirtyEnd=0;change=null;pendingChanges=0
        previousLongCandidate=old;longCandidate=next;checkStart=0;checkEnd=e.length
        if(verify())changed=true
        return true
    }
    /** Check final native lines too; a mismatch rejects only the corresponding plain paragraph. */
    fun verify():Boolean {
        val e=source ?: return false;val actual=view.layout ?: return false
        if(checkStart==Int.MAX_VALUE)return false
        val from=checkStart.coerceIn(0,e.length);val to=checkEnd.coerceIn(from,e.length)
        val spans=e.getSpans(from,to,AutospaceGlyphSpan::class.java)
        val bad=mutableSetOf<Int>()
        spans.forEach {span->val a=e.getSpanStart(span);val b=e.getSpanEnd(span);val line=actual.getLineForOffset(a)
            if(a==actual.getLineStart(line) && span.left>0 || b==actual.getLineEnd(line) && span.right>0)bad+=paragraphStart(e,a)
        }
        if(bad.isNotEmpty()) {
            mutateNativeSpacing(e) {spans.filter {paragraphStart(e,e.getSpanStart(it)) in bad}.forEach(e::removeSpan)}
            // Actual-layout rejection during preedit is not a committed-text cache result.
            if(BaseInputConnection.getComposingSpanStart(e)<0)
                bad.forEach {a->val raw=TextUtils.substring(e,a,paragraphEnd(e,a));if(raw.length<=65536)cache.put(raw,Candidate(null,true))}
            reason="paragraph-line-edge";revision=e.typographyRevision
            longCandidate?.takeIf {TextUtils.equals(it.text,e)}?.rejected=true
        }
        checkStart=Int.MAX_VALUE;checkEnd=0
        return bad.isNotEmpty()
    }
}
