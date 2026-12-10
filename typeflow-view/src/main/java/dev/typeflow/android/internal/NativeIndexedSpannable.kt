package dev.typeflow.android.internal

import android.text.InputFilter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.SpanWatcher
import android.text.TextWatcher

/** Native interval tree still owns positions; avoid scanning it repeatedly for absent span types. */
internal open class NativeIndexedSpannable(source:CharSequence):SpannableStringBuilder(source) {
    internal var layoutStyleRevision=0L;private set
    private fun externalLayoutStyle(span:Any?)=
        span is android.text.style.MetricAffectingSpan && span !is AutospaceGlyphSpan ||
        span is android.text.style.ParagraphStyle && span !is dev.typeflow.android.NativeIndependentLineHeightSpan || nativeBreakOverride(span)
    protected open fun beforeCopiedBusinessHeight() {}
    private fun copiedLayoutStyle(source:Spanned,start:Int,end:Int) {
        val type=source.javaClass
        val native=type==android.text.SpannableString::class.java || type==android.text.SpannedString::class.java ||
            type==SpannableStringBuilder::class.java || type==NativeIndexedSpannable::class.java || source is NativeSpacingEditable || source is NativeSpanBatch
        // Unknown Spanned implementations keep their original native query/callback timing.
        if(!native) {layoutStyleRevision++;beforeCopiedBusinessHeight();return}
        val spans=source.getSpans(start,end,Any::class.java)
        if(spans.any(::externalLayoutStyle))layoutStyleRevision++
        if(spans.any {it is android.text.style.LineHeightSpan && it !is dev.typeflow.android.NativeTypographyLayoutSpan})beforeCopiedBusinessHeight()
    }
    internal var onlyOwnedHorizontal:Boolean=when(source) {
        is String->true
        is NativeSpanBatch->source.onlyOwnedHorizontal
        is NativeIndexedSpannable->(source.javaClass==NativeIndexedSpannable::class.java || source is NativeSpacingEditable) && source.onlyOwnedHorizontal
        else->false
    };private set
    private var declaredFilters:Array<InputFilter>?=null
    override fun getFilters():Array<InputFilter> = declaredFilters ?: super.getFilters()
    override fun setFilters(filters:Array<InputFilter>?) {
        if(filters==null) {super.setFilters(null);return}
        declaredFilters=filters
        super.setFilters(Array(filters.size) {index->InputFilter {source,start,end,dest,dstart,dend->
            val filtered=filters[index].filter(source,start,end,dest,dstart,dend)
            val result=if(this is NativeSpacingEditable && filtered is Spanned)withoutAutospaceSpans(filtered) else filtered
            if(result is Spanned) {onlyOwnedHorizontal=false;copiedLayoutStyle(result,0,result.length);onlyOwnedHorizontal=false}
            result
        }})
    }
    // This fast path requires the absence of caller-provided break overrides, including filtered spans.
    internal var cacheBatchTypeAbsence=false
    internal var traceSpanQueries=false
    internal val typeQueryCounts=HashMap<String,Long>()
    internal var batchAbsenceHits=0L
    private val presentTypes=HashMap<Class<*>,Boolean>()
    private val emptyArrays=HashMap<Class<*>,Array<*>>()
    @Suppress("UNCHECKED_CAST")
    private fun <T:Any> empty(type:Class<T>):Array<T> =
        emptyArrays.getOrPut(type){java.lang.reflect.Array.newInstance(type,0) as Array<*>} as Array<T>
    private var spanMutationDepth=0
    internal val ownedHorizontalQueryProof get()=onlyOwnedHorizontal && clearingDepth==0 && spanMutationDepth==0 &&
        (mutationDepth==0 || mutationDepth==1 && observerCopyComplete)
    internal val typographyStable get()=mutationDepth==0 && spanMutationDepth==0 && clearingDepth==0
    private var mutationDepth=0
    private var styledMutationDepth=0
    private var observerCopyComplete=false
    private var clearingDepth=0
    private var nativeIndexMayBeUnsorted=false
    private var nativeIndexEpoch=0L
    private var nativeQueryEnd:Int?=null
    private var queryBandBefore:Int?=null
    private var queryRevision=-1L
    private var queryEpoch=-1L
    internal var typographyRevision=0L;private set
    private fun trustedNativeIndex()=android.os.Build.VERSION.SDK_INT in 36..37 &&
        (javaClass==NativeIndexedSpannable::class.java || this is NativeSpacingEditable)
    private fun queryBound():Int?=if(trustedNativeIndex() && clearingDepth==0 && spanMutationDepth==0 &&
        (mutationDepth==0 || mutationDepth==1 && observerCopyComplete))nativeQueryEnd else null
    private fun typographyChanged(what:Any?) {
        if(externalLayoutStyle(what))layoutStyleRevision++
        if(what is android.text.style.MetricAffectingSpan && what !is AutospaceGlyphSpan ||
            what is android.text.style.ParagraphStyle && !nativeOwnedHeight(what) || nativeBreakOverride(what))onlyOwnedHorizontal=false
        if(what is android.text.style.MetricAffectingSpan || what is android.text.style.ParagraphStyle && !nativeOwnedHeight(what) || nativeBreakOverride(what))typographyRevision++
    }
    private val observers=HashMap<Class<*>,Array<Any>?>()
    private val wholeQueries=HashMap<Class<*>,Array<*>>()
    private fun ownedQueryType(type:Class<*>)=type==AutospaceGlyphSpan::class.java ||
        type==android.text.style.ReplacementSpan::class.java || type==android.text.style.MetricAffectingSpan::class.java
    private fun <T:Any> fullQuery(type:Class<T>):Array<T> {
        val cacheable=clearingDepth==0 && (mutationDepth==0 || mutationDepth==1 && observerCopyComplete) &&
            ownedQueryType(type)
        if(!cacheable)return super.getSpans(0,length,type)
        @Suppress("UNCHECKED_CAST")
        val cached=wholeQueries[type] as Array<T>?
        if(cached!=null)return cached
        val all=super.getSpans(0,length,type)
        if(all.all {it is AutospaceGlyphSpan})wholeQueries[type]=all
        return all
    }
    protected fun observerSpansCopied(source:CharSequence,start:Int,before:Int,count:Int) {
        if(source===this && mutationDepth==1) {
            observers.clear();wholeQueries.clear();observerCopyComplete=true;nativeQueryEnd=null
            // Native has copied filtered spans; inspect the destination before its layout watcher reflows.
            if(cacheBatchTypeAbsence && android.os.Build.VERSION.SDK_INT==36 && !onlyOwnedHorizontal)
                getSpans(0,length,Any::class.java)
            if(trustedNativeIndex() && spanMutationDepth==0 && clearingDepth==0 &&
                typographyRevision==queryRevision && nativeIndexEpoch==queryEpoch) {
                if(before>0)nativeIndexMayBeUnsorted=false
                else if(nativeIndexMayBeUnsorted)queryBandBefore?.let {
                    nativeQueryEnd=maxOf(start+count,it+if(start<=it)count else 0)
                }
            }
        }
    }
    private fun observerType(type:Class<*>)=type==SpanWatcher::class.java || type==TextWatcher::class.java ||
        SpanWatcher::class.java.isAssignableFrom(type) && TextWatcher::class.java.isAssignableFrom(type)
    private fun invalidateObservers(what:Any?) {
        if(what!=null) {
            observers.keys.removeAll {it.isInstance(what)}
            wholeQueries.keys.removeAll {it.isInstance(what)}
        }
    }
    private fun invalidateIndex() {presentTypes.clear()}
    override fun nextSpanTransition(start:Int,limit:Int,type:Class<*>?):Int {
        if(traceSpanQueries) {
            val key=(type?.name ?: "null")+if(mutationDepth>0)":batch" else ":stable"
            typeQueryCounts[key]=(typeQueryCounts[key] ?: 0L)+1
        }
        if(cacheBatchTypeAbsence && android.os.Build.VERSION.SDK_INT==36 && trustedNativeIndex() &&
            ownedHorizontalQueryProof && type?.name=="android.text.style.LineBreakConfigSpan" &&
            start>=0 && start<limit && limit<=length) {
            if(traceSpanQueries)batchAbsenceHits++
            return limit
        }
        if(nativeIndexMayBeUnsorted) {
            val bound=queryBound()?.takeIf {start in 0..limit && limit<=length}
            if(bound!=null && start>=bound)return super.nextSpanTransition(start,limit,type)
            var next=limit
            // Include starts exactly at the band edge before continuing with native strict transitions.
            val spans=if(bound!=null)super.getSpans(start,if(bound<length)bound+1 else bound,type ?: Any::class.java)
                else fullQuery(type ?: Any::class.java)
            spans.forEach {
                val a=super.getSpanStart(it);val b=super.getSpanEnd(it)
                if(a>start && a<next)next=a
                if(b>start && b<next)next=b
            }
            return if(bound!=null && next>bound)super.nextSpanTransition(bound,next,type) else next
        }
        if(type==null || mutationDepth>0)return super.nextSpanTransition(start,limit,type)
        if(start>=limit)return limit
        val present=presentTypes.getOrPut(type){super.nextSpanTransition(0,length,type)<length ||
            super.getSpans(0,0,type).isNotEmpty() || super.getSpans(length,length,type).isNotEmpty()}
        return if(present)super.nextSpanTransition(start,limit,type) else limit
    }
    override fun <T:Any> getSpans(start:Int,end:Int,type:Class<T>?):Array<T> {
        if(type!=null && observerType(type)) {
            val cacheable=clearingDepth==0 && mutationDepth<=1 && (styledMutationDepth==0 || observerCopyComplete)
            if(cacheable && !observers.containsKey(type)) {
                val found=super.getSpans(0,length,type)
                @Suppress("UNCHECKED_CAST")
                observers[type]=if(found.size<=8)found as Array<Any> else null
            }
            // Native pure insertions can leave tied MARK/POINT starts unsorted; narrow tree queries then miss watchers.
            val all=if(cacheable)observers[type] else null
            (all ?: super.getSpans(0,length,type)).let {all->
                // Positions stay native and can move inside replace before notifications are dispatched.
                fun matches(span:Any):Boolean {
                    val a=super.getSpanStart(span);val b=super.getSpanEnd(span)
                    return a>=0 && a<=end && b>=start && (a==b || start==end || a!=end && b!=start)
                }
                var count=0;for(span in all)if(matches(span))count++
                if(count==0)return empty(type)
                @Suppress("UNCHECKED_CAST")
                if(count==all.size)return all.copyOf() as Array<T>
                @Suppress("UNCHECKED_CAST")
                val result=java.lang.reflect.Array.newInstance(type,count) as Array<T>
                var at=0;for(span in all)if(matches(span))result[at++]=type.cast(span)
                return result
            }
        }
        if(type!=null && mutationDepth==0 && presentTypes[type]==false) {
            return empty(type)
        }
        if(type!=null && ownedQueryType(type) && start==0 && end==length && clearingDepth==0 &&
            (mutationDepth==0 || mutationDepth==1 && observerCopyComplete)) {
            // Only owned glyph types are cached; native selection removal bypasses public hooks.
            return fullQuery(type).copyOf()
        }
        if(type!=null && nativeIndexMayBeUnsorted && (start!=0 || end!=length)) {
            val bound=queryBound()?.takeIf {start in 0..end && end<=length}
            if(bound!=null && end>=bound)return super.getSpans(start,end,type)
            val candidates=if(bound!=null)super.getSpans(if(start==end)maxOf(0,start-1) else start,bound,type) else fullQuery(type)
            val found=candidates.filter {
                val a=super.getSpanStart(it);val b=super.getSpanEnd(it)
                a>=0 && a<=end && b>=start && (a==b || start==end || a!=end && b!=start)
            }
            @Suppress("UNCHECKED_CAST")
            val result=java.lang.reflect.Array.newInstance(type,found.size) as Array<T>
            found.forEachIndexed {i,span->result[i]=span}
            return result
        }
        val found=super.getSpans(start,end,type)
        if(type==Any::class.java && start==0 && end==length && !onlyOwnedHorizontal && trustedNativeIndex() &&
            clearingDepth==0 && spanMutationDepth==0 && (mutationDepth==0 || mutationDepth==1 && observerCopyComplete) &&
            found.none {it is android.text.style.MetricAffectingSpan && it !is AutospaceGlyphSpan ||
                it is android.text.style.ParagraphStyle && !nativeOwnedHeight(it) || nativeBreakOverride(it)}) {
            onlyOwnedHorizontal=true
        }
        return found
    }
    override fun setSpan(what:Any,start:Int,end:Int,flags:Int) {
        spanMutationDepth++
        nativeQueryEnd=null
        try {
            typographyChanged(what)
            val epoch=nativeIndexEpoch
            invalidateObservers(what)
            invalidateIndex()
            super.setSpan(what,start,end,flags)
            if(epoch==nativeIndexEpoch && (mutationDepth==0 || observerCopyComplete) &&
                !(start==end && (flags and Spanned.SPAN_POINT_MARK_MASK)==Spanned.SPAN_EXCLUSIVE_EXCLUSIVE))nativeIndexMayBeUnsorted=false
            invalidateIndex()
            invalidateObservers(what)
        } finally {nativeQueryEnd=null;spanMutationDepth--}
    }
    override fun removeSpan(what:Any?) {
        val previousBand=nativeQueryEnd;val epoch=nativeIndexEpoch;val revision=typographyRevision
        val existed=super.getSpanStart(what)>=0
        spanMutationDepth++
        nativeQueryEnd=null
        try {
            typographyChanged(what)
            invalidateObservers(what);invalidateIndex()
            super.removeSpan(what)
            if(existed && epoch==nativeIndexEpoch && (mutationDepth==0 || observerCopyComplete))nativeIndexMayBeUnsorted=false
            invalidateObservers(what);invalidateIndex()
        } finally {
            nativeQueryEnd=if(!existed && epoch==nativeIndexEpoch && revision==typographyRevision)previousBand else null
            spanMutationDepth--
        }
    }
    override fun clearSpans() {
        layoutStyleRevision++
        onlyOwnedHorizontal=false
        typographyRevision++
        clearingDepth++;observers.clear();wholeQueries.clear();nativeQueryEnd=null;invalidateIndex()
        try {super.clearSpans();nativeIndexMayBeUnsorted=false} finally {clearingDepth--;observers.clear();wholeQueries.clear();nativeQueryEnd=null;invalidateIndex()}
    }
    override fun replace(start:Int,end:Int,text:CharSequence,textStart:Int,textEnd:Int):SpannableStringBuilder {
        typographyRevision++
        // Native filters may return new observer spans through private setSpan.
        val styled=text is Spanned || filters.isNotEmpty()
        if(text is Spanned) {onlyOwnedHorizontal=false;copiedLayoutStyle(text,textStart,textEnd);onlyOwnedHorizontal=false}
        val previousBand=if(!nativeIndexMayBeUnsorted)0 else queryBound()
        observerCopyComplete=false;observers.clear();wholeQueries.clear()
        if(start==end && (textEnd>textStart || filters.isNotEmpty())) {nativeIndexMayBeUnsorted=true;nativeIndexEpoch++}
        if(mutationDepth==0) {queryBandBefore=previousBand;queryRevision=typographyRevision;queryEpoch=nativeIndexEpoch}
        nativeQueryEnd=null
        if(styled) {styledMutationDepth++;observers.clear()}
        mutationDepth++;invalidateIndex()
        var completed=false
        try {val result=super.replace(start,end,text,textStart,textEnd);completed=true;return result}
        finally {
            mutationDepth--;invalidateIndex()
            if(!completed || mutationDepth!=0 || typographyRevision!=queryRevision || nativeIndexEpoch!=queryEpoch)nativeQueryEnd=null
            observerCopyComplete=false;observers.clear();wholeQueries.clear()
            if(styled)styledMutationDepth--
        }
    }
}
