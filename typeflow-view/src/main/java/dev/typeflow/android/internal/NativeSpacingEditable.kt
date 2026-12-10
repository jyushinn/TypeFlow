/*
 * Copyright 2021 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and limitations.
 *
 * Modified for TypeFlow to coalesce its typography span notifications.
 */
package dev.typeflow.android.internal

import android.text.*
import java.util.IdentityHashMap
import dev.typeflow.android.NativeTypographyLayoutSpan
import dev.typeflow.android.NativeIndependentLineHeightSpan

internal fun nativeBreakOverride(span:Any?)=span?.javaClass?.name=="android.text.style.LineBreakConfigSpan"

internal fun nativeOwnedHeight(span:Any)=span is NativeTypographyLayoutSpan && span is android.text.style.LineHeightSpan &&
    span !is android.text.style.MetricAffectingSpan && span !is android.text.style.LeadingMarginSpan &&
    span !is android.text.style.TabStopSpan && span !is android.text.style.AlignmentSpan

/** Adapts AndroidX Emoji2 SpannableBuilder to coalesce TypeFlow span notifications. */
internal class NativeSpacingEditable(source:CharSequence,private val spacingEnabled:()->Boolean):NativeIndexedSpannable(source) {
    private val watchers=IdentityHashMap<Any,Watcher>()
    var localShiftRepaint=false
    private var batchDepth=0
    private var textDepth=0
    private var dirtyStart=Int.MAX_VALUE
    private var dirtyEnd=0
    private var repaintStart=Int.MAX_VALUE
    private var repaintEnd=0
    private var repaintSpan:AutospaceGlyphSpan?=null
    private var independentHeight:NativeIndependentLineHeightSpan?=null
    private var heightContext:(()->Boolean)?=null
    private var heightFallback:(()->Unit)?=null
    private var heightEpoch=0L
    private class HeightScope(val span:NativeIndependentLineHeightSpan,val epoch:Long) {
        val thread=Thread.currentThread()
    }
    private var heightScope:HeightScope?=null
    private var publicSpanDepth=0
    internal val spacingMutationActive get()=batchDepth>0
    // Native selection listeners ignore owned glyphs; unknown observers retain full reconciliation.
    internal fun hasBusinessSpanWatchers()=super.getSpans(0,length,SpanWatcher::class.java).any {
        it !is Watcher && it.javaClass.name!="android.widget.Editor\$SpanController" &&
            it.javaClass.name!="android.text.method.TextKeyListener"
    }
    private fun invalidateHeightScope() {heightEpoch++;heightScope=null}
    fun bindIndependentHeight(span:NativeIndependentLineHeightSpan,context:()->Boolean,fallback:(()->Unit)?) {
        invalidateHeightScope()
        if(independentHeight!==span && batchDepth>0) {dirtyStart=0;dirtyEnd=length}
        independentHeight=span;heightContext=context;heightFallback=fallback
    }
    private fun forgetHeight(span:Any?) {
        if(span===independentHeight) {independentHeight=null;heightContext=null;heightFallback=null}
    }
    override fun beforeCopiedBusinessHeight() {
        val fallback=heightFallback ?: return
        heightFallback=null
        mutateSpacing(fallback)
    }
    private fun pureIndependentHeight(span:NativeIndependentLineHeightSpan):Boolean {
        if(super.getSpanStart(span)!=0 || super.getSpanEnd(span)!=length)return false
        if(ownedHorizontalQueryProof)return super.getSpans(0,length,android.text.style.ParagraphStyle::class.java).all {it===span}
        return super.getSpans(0,length,Any::class.java).all {
            it===span || it is AutospaceGlyphSpan ||
                it !is android.text.style.MetricAffectingSpan && it !is android.text.style.ParagraphStyle && !nativeBreakOverride(it)
        }
    }
    private fun reflowIndependentHeight(block:()->Unit) {
        val span=independentHeight;val epoch=heightEpoch
        if(span==null || heightContext?.invoke()!=true || heightEpoch!=epoch || independentHeight!==span || !pureIndependentHeight(span)) {block();return}
        val previous=heightScope;var complete=false
        heightScope=HeightScope(span,epoch)
        try {block();complete=true} finally {
            if(!complete)invalidateHeightScope() else heightScope=if(heightEpoch==epoch)previous else null
        }
    }
    private fun target(type:Class<*>)=type.name=="android.text.DynamicLayout\$ChangeWatcher" || type.name=="android.widget.TextView\$ChangeWatcher"
    override fun setSpan(what:Any,start:Int,end:Int,flags:Int) {
        invalidateHeightScope()
        if(what is android.text.style.LineHeightSpan && what !is NativeTypographyLayoutSpan)beforeCopiedBusinessHeight()
        forgetHeight(what);publicSpanDepth++
        val actual=if(target(what.javaClass) && what is TextWatcher && what is SpanWatcher)
            watchers.getOrPut(what){Watcher(what)} else what
        try {super.setSpan(actual,start,end,flags)} finally {publicSpanDepth--}
    }
    override fun removeSpan(what:Any?) {
        invalidateHeightScope();forgetHeight(what);publicSpanDepth++
        try {super.removeSpan(watchers[what] ?: what);watchers.remove(what)} finally {publicSpanDepth--}
    }
    override fun clearSpans() {
        invalidateHeightScope();independentHeight=null;heightContext=null;heightFallback=null
        try {super.clearSpans()} finally {watchers.entries.removeAll {super.getSpanStart(it.value)<0}}
    }
    override fun setFilters(filters:Array<InputFilter>?) {invalidateHeightScope();super.setFilters(filters)}
    override fun getSpanStart(tag:Any?):Int=super.getSpanStart(watchers[tag] ?: tag)
    override fun getSpanEnd(tag:Any?):Int=super.getSpanEnd(watchers[tag] ?: tag)
    override fun getSpanFlags(tag:Any?):Int=super.getSpanFlags(watchers[tag] ?: tag)
    override fun <T:Any> getSpans(start:Int,end:Int,type:Class<T>?):Array<T> {
        val scope=heightScope
        if(type==android.text.style.WrapTogetherSpan::class.java && scope!=null && scope.thread===Thread.currentThread() && scope.epoch==heightEpoch) {
            @Suppress("UNCHECKED_CAST")
            val raw=super.getSpans(start,end,type) as Array<T>
            if(raw.none {it===scope.span})return raw
            @Suppress("UNCHECKED_CAST")
            val result=java.lang.reflect.Array.newInstance(type,raw.size-1) as Array<T>
            var index=0;raw.forEach {if(it!==scope.span)result[index++]=it}
            return result
        }
        if(type==null || !target(type))return super.getSpans(start,end,type)
        val raw=super.getSpans(start,end,type)
        val wrapped=super.getSpans(start,end,Watcher::class.java).filter {type.isInstance(it.original)}
        @Suppress("UNCHECKED_CAST")
        val result=java.lang.reflect.Array.newInstance(type,raw.size+wrapped.size) as Array<T>
        raw.copyInto(result);wrapped.forEachIndexed {i,w->result[raw.size+i]=type.cast(w.original)}
        return result
    }
    override fun nextSpanTransition(start:Int,limit:Int,type:Class<*>?):Int {
        var next=super.nextSpanTransition(start,limit,type)
        if(type!=null && target(type))super.getSpans(start,limit,Watcher::class.java).filter {type.isInstance(it.original)}.forEach {
            val a=super.getSpanStart(it);val b=super.getSpanEnd(it)
            if(a>start)next=minOf(next,a)
            if(b>start)next=minOf(next,b)
        }
        return next
    }
    fun mutateSpacing(block:()->Unit) {
        val watchedHeight=if(batchDepth==0)independentHeight else null
        val metricsBefore=watchedHeight?.nativeMetricsRevision
        batchDepth++
        try {block()} finally {
            batchDepth--
            if(batchDepth==0 && watchedHeight!=null &&
                (independentHeight!==watchedHeight || metricsBefore!=watchedHeight.nativeMetricsRevision)) {
                dirtyStart=0;dirtyEnd=length
            }
            if(batchDepth==0 && dirtyStart!=Int.MAX_VALUE) {
                val a=dirtyStart.coerceIn(0,length);val b=dirtyEnd.coerceIn(a,length)
                dirtyStart=Int.MAX_VALUE;dirtyEnd=0
                watchers.values.toList().filter {it.layoutWatcher}.forEach {watcher->reflowIndependentHeight {(watcher.original as TextWatcher).onTextChanged(this,a,b-a,b-a)}}
            }
            if(batchDepth==0 && repaintSpan!=null) {
                val span=repaintSpan!!;val a=repaintStart.coerceIn(0,length);val b=repaintEnd.coerceIn(a,length)
                repaintSpan=null;repaintStart=Int.MAX_VALUE;repaintEnd=0
                // Refresh native drawing/handles once; do not synthesize a source-text notification.
                watchers.values.toList().filter {!it.layoutWatcher}.forEach {(it.original as SpanWatcher).onSpanChanged(this,span,a,b,a,b)}
            }
        }
    }
    override fun replace(start:Int,end:Int,text:CharSequence,textStart:Int,textEnd:Int):SpannableStringBuilder {
        invalidateHeightScope()
        if(textDepth>0) {dirtyStart=0;dirtyEnd=Int.MAX_VALUE}
        val unspaced = withoutAutospaceSpans(text, textStart, textEnd)
        if(!spacingEnabled() && getSpans(0,length,NativeTypographyLayoutSpan::class.java).isEmpty())return super.replace(start,end,unspaced,textStart,textEnd)
        textDepth++
        try {mutateSpacing {super.replace(start,end,unspaced,textStart,textEnd)}} finally {textDepth--}
        return this
    }
    private fun suppress(what:Any,a:Int,b:Int,shiftOnly:Boolean=false):Boolean {
        if(batchDepth==0 || what !is AutospaceGlyphSpan && what !is NativeTypographyLayoutSpan)return false
        if(!spacingEnabled() && textDepth>0 && what is AutospaceGlyphSpan)return false
        // Native text reflow already moved this root; real metadata edits keep their dirty ranges.
        if(what===independentHeight && textDepth>0 && publicSpanDepth==0)return true
        if(!shiftOnly) {dirtyStart=minOf(dirtyStart,a);dirtyEnd=maxOf(dirtyEnd,b)}
        return true
    }
    private inner class Watcher(val original:Any):TextWatcher,SpanWatcher,NoCopySpan {
        val layoutWatcher=original.javaClass.name=="android.text.DynamicLayout\$ChangeWatcher"
        private fun suppressOwned(what:Any,a:Int,b:Int,shiftOnly:Boolean=false):Boolean {
            if(layoutWatcher)return suppress(what,a,b,shiftOnly)
            if(batchDepth==0 || what !is AutospaceGlyphSpan || !spacingEnabled() && textDepth>0)return false
            // Native text notifications cover edited glyphs; unchanged position shifts only move cached blocks.
            if(localShiftRepaint && android.os.Build.VERSION.SDK_INT==36 && shiftOnly && textDepth==1 && publicSpanDepth==0 && ownedHorizontalQueryProof)return true
            repaintSpan=what;repaintStart=minOf(repaintStart,a);repaintEnd=maxOf(repaintEnd,b)
            return true
        }
        override fun beforeTextChanged(s:CharSequence,start:Int,count:Int,after:Int) {
            if(layoutWatcher && textDepth>0 && independentHeight!=null && start>0 && s[start-1]=='\n' &&
                (start==s.length && after>0 || start+count==s.length && count>0 && after==0)) {
                // Appending after an empty last line also removes the preceding line's tail padding.
                var from=start-1;while(from>0 && s[from-1]!='\n')from--
                dirtyStart=minOf(dirtyStart,from);dirtyEnd=Int.MAX_VALUE
            }
            (original as TextWatcher).beforeTextChanged(s,start,count,after)
        }
        override fun onTextChanged(s:CharSequence,start:Int,before:Int,count:Int) {
            // Native change has copied filtered spans before this outer callback.
            observerSpansCopied(s,start,before,count)
            if(layoutWatcher && s===this@NativeSpacingEditable)reflowIndependentHeight {(original as TextWatcher).onTextChanged(s,start,before,count)}
            else (original as TextWatcher).onTextChanged(s,start,before,count)
        }
        override fun afterTextChanged(s:Editable)=(original as TextWatcher).afterTextChanged(s)
        override fun onSpanAdded(s:Spannable,what:Any,start:Int,end:Int) {if(!suppressOwned(what,start,end))(original as SpanWatcher).onSpanAdded(s,what,start,end)}
        override fun onSpanRemoved(s:Spannable,what:Any,start:Int,end:Int) {if(!suppressOwned(what,start,end))(original as SpanWatcher).onSpanRemoved(s,what,start,end)}
        override fun onSpanChanged(s:Spannable,what:Any,oldStart:Int,oldEnd:Int,start:Int,end:Int) {
            if(!suppressOwned(what,minOf(oldStart,start),maxOf(oldEnd,end),textDepth>0 && oldEnd-oldStart==end-start))
                (original as SpanWatcher).onSpanChanged(s,what,oldStart,oldEnd,start,end)
        }
    }
}

internal fun mutateNativeSpacing(text:Editable,block:()->Unit) {
    if(text is NativeSpacingEditable)text.mutateSpacing(block) else block()
}
