package dev.typeflow.android.internal

import android.graphics.Canvas
import android.graphics.Paint
import android.icu.lang.UCharacter
import android.icu.lang.UCharacterCategory
import android.icu.lang.UProperty
import android.icu.lang.UScript
import android.icu.text.BreakIterator
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ReplacementSpan
import java.util.Locale
import android.icu.text.Bidi as IcuBidi
import java.text.Bidi
import kotlin.math.ceil

/** Classifies spacing boundaries using the Unicode data in the device ICU. */
object AutospaceRules {
    fun graphemes(text: String): List<Int> {
        val it = BreakIterator.getCharacterInstance(Locale.ROOT)
        it.setText(text)
        val offsets = mutableListOf<Int>()
        var n = it.first()
        while (n != BreakIterator.DONE) { offsets += n; n = it.next() }
        return offsets
    }
    private fun kind(cp: Int): Int {
        if(cp<0x80)return if(cp in 0x41..0x5A || cp in 0x61..0x7A || cp in 0x30..0x39)2 else 0
        // The original basic Han range is stable; newer extensions still use device ICU.
        if(cp in 0x4E00..0x9FA5)return 1
        val type = UCharacter.getType(cp)
        // Shared East Asian punctuation may report a Han script extension.
        when (type.toByte()) {
            UCharacterCategory.DASH_PUNCTUATION,
            UCharacterCategory.START_PUNCTUATION,
            UCharacterCategory.END_PUNCTUATION,
            UCharacterCategory.CONNECTOR_PUNCTUATION,
            UCharacterCategory.OTHER_PUNCTUATION,
            UCharacterCategory.INITIAL_PUNCTUATION,
            UCharacterCategory.FINAL_PUNCTUATION -> return 0
        }
        if (UScript.hasScript(cp, UScript.HAN) || cp in 0x31C0..0x31EF || cp in 0x31F0..0x31FF ||
            cp in 0x3041..0x30FF) return 1
        val wide = UCharacter.getIntPropertyValue(cp, UProperty.EAST_ASIAN_WIDTH)
        if (wide == UCharacter.EastAsianWidth.FULLWIDTH || wide == UCharacter.EastAsianWidth.WIDE) return 0
        if (UCharacter.isLetter(cp) || type == UCharacter.DECIMAL_DIGIT_NUMBER.toInt()) return 2
        return 0
    }
    fun boundaries(text: String): List<Int> {
        // ASCII contains no East Asian class; keep all non-ASCII text on the full ICU path.
        if (text.all { it < '\u0080' }) return emptyList()
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val result = mutableListOf<Int>()
        var previous = kind(text.codePointAt(iterator.first()))
        var at = iterator.next()
        // Keep ICU's exact cluster boundaries without retaining one boxed offset per cluster.
        while (at != BreakIterator.DONE && at < text.length) {
            val current = kind(text.codePointAt(at))
            if ((previous == 1 && current == 2) || (previous == 2 && current == 1)) result += at
            previous = current
            at = iterator.next()
        }
        return result
    }
    fun boundaries(text:String,g:List<Int>):List<Int> {
        if(g.size<3)return emptyList()
        val result=mutableListOf<Int>()
        var previous=kind(text.codePointAt(g.first()))
        for(i in 1 until g.lastIndex) {
            val current=kind(text.codePointAt(g[i]))
            if((previous==1 && current==2) || (previous==2 && current==1))result+=g[i]
            previous=current
        }
        return result
    }
    fun supportsPlainLtr(text:String):Boolean = !Bidi.requiresBidi(text.toCharArray(),0,text.length) && text.codePoints().allMatch { cp ->
        cp != 9 && (cp<0x80 || cp in 0x4E00..0x9FA5 || when(UScript.getScript(cp)) {
            UScript.COMMON,UScript.INHERITED,UScript.LATIN,UScript.HAN,UScript.HIRAGANA,UScript.KATAKANA -> true
            else -> false
        })
    }
    internal fun isIdeograph(cp: Int) = kind(cp) == 1
}

/** Returns a copy of the spacing candidate. The widgets reuse the indexed buffer. */
@JvmOverloads
fun spanWithAutospace(source: CharSequence, paint: TextPaint, enabled: Boolean, textDirection:android.text.TextDirectionHeuristic=android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR,nativeLineBreakStyle:Int=0,nativeWordStyle:Int=0): SpannableString =
    SpannableString(nativeAutospaceCandidate(source,paint,enabled,textDirection,nativeLineBreakStyle,nativeWordStyle))

/** Atomic spans still require final native line-edge validation. */
internal fun nativeAutospaceCandidate(source: CharSequence, paint: TextPaint, enabled: Boolean, textDirection:android.text.TextDirectionHeuristic=android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR,nativeLineBreakStyle:Int=0,nativeWordStyle:Int=0,excludeFrom:Int=-1,excludeTo:Int=-1): SpannableStringBuilder {
    val batch=NativeSpanBatch(source)
    val original:CharSequence=if(countAutospaceSpans(source)>0)NativeIndexedSpannable(batch) else source
    if (!enabled || android.os.Build.VERSION.SDK_INT<33) return NativeIndexedSpannable(batch)
    val plain = source.toString()
    // These BMP characters have no combining clusters; avoid allocating one boxed offset per character.
    val simple=plain.all {c->c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c.code in 0x4E00..0x9FA5 || c in " \n\r.,，。"}
    val g = if(simple)null else AutospaceRules.graphemes(plain)
    val gaps = g?.let {AutospaceRules.boundaries(plain,it).toSet()}
    if(gaps!=null && gaps.isEmpty()) return NativeIndexedSpannable(batch)
    // Object replacement loses phrase context; unsupported automatic modes retain native text.
    if(nativeWordStyle!=0 || nativeLineBreakStyle !in 0..3)return NativeIndexedSpannable(batch)
    val businessRanges=if(original is Spanned)original.getSpans(0,original.length,ReplacementSpan::class.java).map {original.getSpanStart(it) to original.getSpanEnd(it)} else emptyList()
    val gap = paint.measureText("水") / 8f
    var definitelyLtr=true
    var simpleBreaks=true
    fun latin(at:Int):Boolean = at in plain.indices && plain[at].let {it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9'}
    for (i in 0 until (g?.lastIndex ?: plain.length)) {
        val a = g?.get(i) ?: i; val b = g?.get(i+1) ?: i+1
        val c=plain[a]
        if(b!=a+1 || !(c.code<128 || c.code in 0x4E00..0x9FA5 || c=='\u3002' || c=='\uFF0C'))definitelyLtr=false
        if(b!=a+1 || !(c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c.code in 0x4E00..0x9FA5 || c in " \n\r.,，。"))simpleBreaks=false
        if (!AutospaceRules.isIdeograph(plain.codePointAt(a))) continue
        if(businessRanges.any {a<it.second && b>it.first})continue
        // Keep preedit and its two boundaries native; a replacement there can also change bidi context.
        if(excludeFrom>=0 && a<=excludeTo && b>=excludeFrom)continue
        val left = if (if(simple)latin(a-1) else a in gaps!!) gap else 0f
        val right = if (if(simple)latin(b) else b in gaps!!) gap else 0f
        if (left + right > 0) batch.add(AutospaceGlyphSpan(left, right, fontRelative=true), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val result=NativeIndexedSpannable(batch)
    if(countAutospaceSpans(result)==0)return result
    val business=businessRanges.isNotEmpty()
    if((!simpleBreaks || business) && !nativeAutospaceKeepsBreaks(original,result,paint,nativeLineBreakStyle) ||
        (!definitelyLtr && Bidi.requiresBidi(plain.toCharArray(),0,plain.length) || textDirection!=android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR && textDirection!=android.text.TextDirectionHeuristics.LTR) && !nativeAutospaceKeepsDirection(original,result,textDirection)) {
        result.getSpans(0,result.length,AutospaceGlyphSpan::class.java).forEach(result::removeSpan)
    }
    return result
}

/** Cached glyphs still need whole-text break and bidi qualification after a local edit. */
internal fun nativeAutospaceCachedContext(source:String,spaced:Spanned,paint:TextPaint,direction:android.text.TextDirectionHeuristic,style:Int):Boolean {
    val simple=source.all {it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it.code in 0x4E00..0x9FA5 || it in " \n\r.,，。"}
    if(!simple && !nativeAutospaceKeepsBreaks(source,spaced,paint,style))return false
    return !(Bidi.requiresBidi(source.toCharArray(),0,source.length) ||
        direction!=android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR && direction!=android.text.TextDirectionHeuristics.LTR) ||
        nativeAutospaceKeepsDirection(source,spaced,direction)
}

private fun nativeReplacementText(text:CharSequence):String {
    // Match the object characters used by Android's MeasuredParagraph.
    val chars=text.toString().toCharArray()
    if(text is Spanned)text.getSpans(0,text.length,ReplacementSpan::class.java).forEach {span->
        java.util.Arrays.fill(chars,text.getSpanStart(span).coerceAtLeast(0),text.getSpanEnd(span).coerceAtMost(chars.size),'\uFFFC')
    }
    return String(chars)
}

private fun nativeAutospaceKeepsBreaks(source:CharSequence,spaced:Spanned,paint:TextPaint,style:Int):Boolean {
    val mode=when(style){1->"loose";2->"normal";3->"strict";else->null}
    val locale=if(mode==null)paint.textLocale else Locale.Builder().setLanguageTag(paint.textLocale.toLanguageTag()).setUnicodeLocaleKeyword("lb",mode).build()
    val original=BreakIterator.getLineInstance(locale).apply {setText(nativeReplacementText(source))}
    val changed=BreakIterator.getLineInstance(locale).apply {setText(nativeReplacementText(spaced))}
    val bounds=spaced.getSpans(0,spaced.length,AutospaceGlyphSpan::class.java).flatMap {listOf(spaced.getSpanStart(it),spaced.getSpanEnd(it))}.toSet()
    var at=changed.first()
    while(at!=BreakIterator.DONE) {
        if(at in bounds && !original.isBoundary(at))return false
        at=changed.next()
    }
    return true
}

private fun nativeAutospaceKeepsDirection(source:CharSequence,spaced:Spanned,direction:android.text.TextDirectionHeuristic):Boolean {
    if (Build.VERSION.SDK_INT < 29) return false
    val original=nativeReplacementText(source);val changed=nativeReplacementText(spaced)
    val positions=spaced.getSpans(0,spaced.length,AutospaceGlyphSpan::class.java).map(spaced::getSpanStart).sorted()
    var position=0
    var start=0
    while(start<original.length) {
        val end=original.indexOf('\n',start).let {if(it<0)original.length else it+1}
        val before=original.substring(start,end);val after=changed.substring(start,end)
        fun level(text:String):Byte = when(direction) {
            android.text.TextDirectionHeuristics.LTR -> 0
            android.text.TextDirectionHeuristics.RTL -> 1
            android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR -> 126
            android.text.TextDirectionHeuristics.FIRSTSTRONG_RTL -> 127
            else -> if(direction.isRtl(text,0,text.length))1 else 0
        }.toByte()
        val a=IcuBidi();val b=IcuBidi()
        a.setPara(before,level(before),null);b.setPara(after,level(after),null)
        if(a.paraLevel!=b.paraLevel || !a.levels.contentEquals(b.levels)) return false
        while(position<positions.size && positions[position]<end) {
            val at=positions[position++]
            if(at>=start && (a.getLevelAt(at-start).toInt() and 1)!=0)return false
        }
        start=end
    }
    return true
}

private data class NativeGlyphMetrics(val width:Float,val metrics:Paint.FontMetricsInt)
private class NativeGlyphCache {
    var paint:Paint?=null
    var gapWidth=0f
    val glyphs=android.util.LruCache<String,NativeGlyphMetrics>(64)
}
private val nativeGlyphCache=object:ThreadLocal<NativeGlyphCache>() {override fun initialValue()=NativeGlyphCache()}

private fun nativeCacheFor(paint:Paint):NativeGlyphCache? {
    if(android.os.Build.VERSION.SDK_INT<28 || paint.typeface==null ||
        (paint.javaClass!=Paint::class.java && paint.javaClass!=TextPaint::class.java))return null
    val cache=nativeGlyphCache.get()!!
    if(cache.paint==null || !cache.paint!!.equalsForTextMeasurement(paint)) {
        cache.glyphs.evictAll();cache.paint?.set(paint) ?: run {cache.paint=Paint(paint)}
        cache.gapWidth=paint.measureText("水")/8f
    }
    return cache
}

internal class AutospaceGlyphSpan(val left: Float, val right: Float,val fontRelative:Boolean=false): ReplacementSpan() {
    private fun copyMetrics(from:Paint.FontMetricsInt,to:Paint.FontMetricsInt) {
        to.top=from.top;to.ascent=from.ascent;to.descent=from.descent;to.bottom=from.bottom;to.leading=from.leading
    }
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val cache=if(end-start<=128)nativeCacheFor(paint) else null
        val key=if(cache!=null)android.text.TextUtils.substring(text,start,end) else null
        // Native metric spans have already supplied the effective font for this run.
        val gap=if(fontRelative)cache?.gapWidth ?: (paint.measureText("水")/8f) else 0f
        val extra=if(fontRelative)gap*((if(left>0)1 else 0)+(if(right>0)1 else 0)) else left+right
        val cached=key?.let {cache!!.glyphs.get(it)}
        if(cached!=null) {
            fm?.let {copyMetrics(cached.metrics,it)}
            return ceil(cached.width+extra).toInt()
        }
        val width=paint.measureText(text,start,end)
        val metrics=Paint.FontMetricsInt()
        if(android.os.Build.VERSION.SDK_INT>=33)paint.getFontMetricsInt(text,start,end-start,start,end-start,false,metrics)
        else paint.getFontMetricsInt(metrics)
        fm?.let {copyMetrics(metrics,it)}
        if(key!=null)cache!!.glyphs.put(key,NativeGlyphMetrics(width,metrics))
        return ceil(width+extra).toInt()
    }
    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val before=if(fontRelative && left>0)nativeCacheFor(paint)?.gapWidth ?: (paint.measureText("水")/8f) else left
        if (Build.VERSION.SDK_INT < 29) {
            canvas.drawText(text, start, end, x + before, y.toFloat(), paint)
            return
        }
        val styles=(text as? Spanned)?.getSpans(start,end,android.text.style.CharacterStyle::class.java)
            ?.filter {text.getSpanStart(it)<end && text.getSpanEnd(it)>start &&
                (it !is android.text.style.MetricAffectingSpan || it.underlying is android.text.style.TextAppearanceSpan)}.orEmpty()
        val native=paint as? TextPaint
        if(styles.isEmpty() && !paint.isUnderlineText && !paint.isStrikeThruText &&
            (native==null || native.bgColor==0 && native.underlineColor==0 && native.baselineShift==0)) {
            canvas.drawText(text,start,end,x+before,y.toFloat(),paint)
            return
        }
        // Android has already applied metric styles for this run. Only supported spans are drawn here.
        val drawing=TextPaint().apply {if(native!=null)set(native) else set(paint)}
        styles.forEach {
            val appearance=it.underlying as? android.text.style.TextAppearanceSpan
            if(appearance!=null) {
                val tint=TextPaint().apply {set(drawing)}
                appearance.updateDrawState(tint)
                drawing.color=tint.color;drawing.linkColor=tint.linkColor
                drawing.setShadowLayer(tint.shadowLayerRadius,tint.shadowLayerDx,tint.shadowLayerDy,tint.shadowLayerColor)
            } else it.updateDrawState(drawing)
        }
        val left=x+before
        val baseline=y+drawing.baselineShift.toFloat()
        val color=drawing.color
        val style=drawing.style
        val right=if(drawing.bgColor!=0 || drawing.isUnderlineText || drawing.isStrikeThruText || drawing.underlineColor!=0)
            x+getSize(paint,text,start,end,null) else x
        if(drawing.bgColor!=0) {
            drawing.color=drawing.bgColor;drawing.style=Paint.Style.FILL
            canvas.drawRect(x,top.toFloat(),right,bottom.toFloat(),drawing)
            drawing.color=color;drawing.style=style
        }
        val underline=drawing.isUnderlineText;val strike=drawing.isStrikeThruText
        drawing.isUnderlineText=false;drawing.isStrikeThruText=false
        canvas.drawText(text,start,end,left,baseline,drawing)
        drawing.style=Paint.Style.FILL;drawing.isAntiAlias=true
        fun stroke(color:Int,position:Float,thickness:Float) {
            drawing.color=color
            canvas.drawRect(x,baseline+position,right,baseline+position+thickness,drawing)
        }
        if(drawing.underlineColor!=0)stroke(drawing.underlineColor,drawing.underlinePosition,drawing.underlineThickness)
        if(underline)stroke(color,drawing.underlinePosition,drawing.getUnderlineThickness().coerceAtLeast(1f))
        if(strike)stroke(color,drawing.strikeThruPosition,drawing.strikeThruThickness.coerceAtLeast(1f))
    }
}

/** Counts retained spacing gaps at the edges of lines in the final Android layout. */
fun countAutospaceEdgeGaps(layout: Layout): Int = nativeAutospaceEdgeGaps(layout,0,layout.text.length)

internal fun nativeAutospaceEdgeGaps(layout:Layout,from:Int,to:Int):Int {
    val text=layout.text as? Spanned ?: return 0
    var count=0
    text.getSpans(from,to,AutospaceGlyphSpan::class.java).forEach { span ->
        val a=text.getSpanStart(span); val b=text.getSpanEnd(span)
        val line=layout.getLineForOffset(a)
        if(a==layout.getLineStart(line) && span.left>0) count++
        if(b==layout.getLineEnd(line) && span.right>0) count++
    }
    return count
}

/** Counts spacing spans created by TypeFlow. */
fun countAutospaceSpans(text:CharSequence):Int = (text as? Spanned)?.getSpans(0,text.length,AutospaceGlyphSpan::class.java)?.size ?: 0
