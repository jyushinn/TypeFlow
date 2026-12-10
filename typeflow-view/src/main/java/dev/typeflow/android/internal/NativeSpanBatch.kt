package dev.typeflow.android.internal

import android.text.Spanned
import android.text.SpannableStringBuilder
import java.util.IdentityHashMap

internal fun withoutAutospaceSpans(source: CharSequence, start: Int = 0, end: Int = source.length): CharSequence =
    if (source is Spanned && source.getSpans(start, end, AutospaceGlyphSpan::class.java).isNotEmpty()) {
        NativeSpanBatch(source)
    } else {
        source
    }

/** Staging only: Android's builder constructor restores its interval index once for the whole batch. */
internal class NativeSpanBatch(private val source:CharSequence,copySpans:Boolean=true):Spanned,android.text.GetChars,CharSequence by source {
    private data class Entry(val span:Any,val start:Int,val end:Int,val flags:Int)
    internal var onlyOwnedHorizontal=true;private set
    private val entries=ArrayList<Entry>()
    private val positions=IdentityHashMap<Any,Entry>()
    init {
        if(copySpans && source is Spanned)source.getSpans(0,source.length,Any::class.java).forEach {
            if(it !is AutospaceGlyphSpan)add(it,source.getSpanStart(it),source.getSpanEnd(it),source.getSpanFlags(it))
        }
    }
    fun add(span:Any,start:Int,end:Int,flags:Int) {
        if(span is android.text.style.MetricAffectingSpan && span !is AutospaceGlyphSpan ||
            span is android.text.style.ParagraphStyle && !nativeOwnedHeight(span) || nativeBreakOverride(span))onlyOwnedHorizontal=false
        val entry=Entry(span,start,end,flags);entries.add(entry);positions[span]=entry
    }
    internal fun orderByStart() {
        if(entries.all {it.span !is android.text.NoCopySpan && (it.span is AutospaceGlyphSpan || nativeOwnedHeight(it.span))})entries.sortBy {it.start}
    }
    override fun getChars(start:Int,end:Int,dest:CharArray,offset:Int)=android.text.TextUtils.getChars(source,start,end,dest,offset)
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        SpannableStringBuilder(this, startIndex, endIndex)

    override fun toString():String=source.toString()
    override fun getSpanStart(tag:Any):Int=positions[tag]?.start ?: -1
    override fun getSpanEnd(tag:Any):Int=positions[tag]?.end ?: -1
    override fun getSpanFlags(tag:Any):Int=positions[tag]?.flags ?: 0
    override fun <T:Any?> getSpans(start:Int,end:Int,type:Class<T>):Array<T> {
        val matches=entries.filter {it.start<=end && it.end>=start &&
            (it.start==it.end || start==end || it.start!=end && it.end!=start) && type.isInstance(it.span)}
        @Suppress("UNCHECKED_CAST")
        val result=java.lang.reflect.Array.newInstance(type,matches.size) as Array<T>
        matches.forEachIndexed {i,e->result[i]=type.cast(e.span)}
        return result
    }
    override fun nextSpanTransition(start:Int,limit:Int,type:Class<*>?):Int {
        var next=limit
        entries.forEach {if(type==null || type.isInstance(it.span)) {
            if(it.start>start && it.start<next)next=it.start
            if(it.end>start && it.end<next)next=it.end
        }}
        return next
    }
}
