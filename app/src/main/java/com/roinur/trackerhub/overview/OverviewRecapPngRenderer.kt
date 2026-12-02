package com.roinur.trackerhub.overview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.io.File
import java.io.OutputStream

/**
 * Renders a crisp 1080×1350 shareable/saveable PNG Period Recap poster matching Overview 1.1.
 */
object OverviewRecapPngRenderer {

    private const val WIDTH = 1080
    private const val HEIGHT = 1350

    fun renderBitmap(
        summary: OverviewSummary,
        isSwedish: Boolean,
        showPercent: Boolean = true
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                intArrayOf(Color.parseColor("#181416"), Color.parseColor("#121013"), Color.parseColor("#181318")),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

        val pad = 68f

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B5AEB2")
            textSize = 26f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F5EFF2")
            textSize = 52f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val accentTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E9A8A1")
            textSize = 28f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#211C1F")
        }
        val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#382F34")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#322A2F")
            strokeWidth = 1.6f
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Header
        canvas.drawText("TRACKER HUB · RECAP", pad, 102f, accentTextPaint)
        canvas.drawText(ellipsize(summary.periodLabel, 30), pad, 168f, titlePaint)

        // Normalized stacked bar chart card
        val chartCardTop = 208f
        val chartCardH = 296f
        val chartRect = RectF(pad, chartCardTop, WIDTH - pad, chartCardTop + chartCardH)
        canvas.drawRoundRect(chartRect, 36f, 36f, cardPaint)
        canvas.drawRoundRect(chartRect, 36f, 36f, cardStroke)

        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F5EFF2")
            textSize = 30f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(
            if (isSwedish) "Samlad aktivitet" else "Combined activity",
            chartRect.left + 38f,
            chartRect.top + 56f,
            sectionPaint
        )
        val metaRight = Paint(labelPaint).apply { textAlign = Paint.Align.RIGHT; textSize = 24f }
        val metaText = if (isSwedish) {
            "${summary.activeSourcesCount} källor · ${summary.activeDaysInPeriod} aktiva dagar"
        } else {
            "${summary.activeSourcesCount} sources · ${summary.activeDaysInPeriod} active days"
        }
        canvas.drawText(metaText, chartRect.right - 38f, chartRect.top + 56f, metaRight)

        val bars = summary.chartBars
        if (bars.isNotEmpty()) {
            val chartLeft = chartRect.left + 38f
            val chartRight = chartRect.right - 38f
            val chartBottom = chartRect.bottom - 62f
            val chartH = 140f
            val chartW = chartRight - chartLeft
            fun segsOf(bar: OverviewChartBar): List<Pair<Long, Float>> =
                if (bar.coloredSegments.isNotEmpty()) {
                    bar.coloredSegments.map { it.accentArgb to it.weight }
                } else {
                    bar.relativeSegments.map { (src, w) -> src.accentArgb to w }
                }
            val gap = if (bars.size > 20) 5f else 12f
            val barW = ((chartW - gap * (bars.size - 1)) / bars.size).coerceAtLeast(6f)
            val maxTotal = bars.maxOf { bar -> segsOf(bar).sumOf { it.second.toDouble() } }
                .toFloat().coerceAtLeast(1f)
            val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2E282C") }
            val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val axisPaint = Paint(labelPaint).apply { textSize = 21f; textAlign = Paint.Align.CENTER }

            bars.forEachIndexed { idx, bar ->
                val x = chartLeft + idx * (barW + gap)
                val trackRadius = minOf(12f, barW / 2f)
                canvas.drawRoundRect(RectF(x, chartBottom - chartH, x + barW, chartBottom), trackRadius, trackRadius, trackPaint)
                val segs = segsOf(bar)
                val totalH = segs.sumOf { it.second.toDouble() }.toFloat() / maxTotal * chartH
                if (totalH > 0f) {
                    val radius = minOf(trackRadius, totalH / 2f)
                    val contour = Path().apply {
                        addRoundRect(RectF(x, chartBottom - totalH, x + barW, chartBottom), radius, radius, Path.Direction.CW)
                    }
                    val state = canvas.save()
                    canvas.clipPath(contour)
                    var bottom = chartBottom
                    segs.forEach { (accentArgb, weight) ->
                        val top = bottom - weight / maxTotal * chartH
                        segPaint.color = accentArgb.toInt()
                        canvas.drawRect(x, top, x + barW, bottom, segPaint)
                        bottom = top
                    }
                    canvas.restoreToCount(state)
                }
                if (bar.label.isNotEmpty()) {
                    canvas.drawText(bar.label, x + barW / 2f, chartBottom + 32f, axisPaint)
                }
            }
        }

        // Clean summary table card matching Overview 1.1
        val tableTop = chartRect.bottom + 28f
        val rows = summary.kpiTiles.filter { it.connected }.take(9)
        val rowHeight = 64f
        val tableHeight = (82f + rows.size * rowHeight).coerceAtMost(HEIGHT - tableTop - 165f)
        val tableRect = RectF(pad, tableTop, WIDTH - pad, tableTop + tableHeight)
        canvas.drawRoundRect(tableRect, 36f, 36f, cardPaint)
        canvas.drawRoundRect(tableRect, 36f, 36f, cardStroke)

        canvas.drawText(
            if (isSwedish) "Sammanställning" else "Summary",
            tableRect.left + 38f,
            tableRect.top + 54f,
            sectionPaint
        )

        val rowLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#ECE6EA")
            textSize = 27f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val rowValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 29f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val rowDeltaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#A59DA2")
            textSize = 24f
            textAlign = Paint.Align.RIGHT
        }

        var cursorY = tableRect.top + 108f
        rows.forEachIndexed { idx, tile ->
            if (cursorY > tableRect.bottom - 18f) return@forEachIndexed
            dotPaint.color = tile.accentArgb.toInt()
            canvas.drawCircle(tableRect.left + 44f, cursorY - 9f, 8f, dotPaint)
            val leftText = "${tile.source.label(isSwedish)} · ${tile.label}"
            canvas.drawText(ellipsize(leftText, 34), tableRect.left + 68f, cursorY, rowLabelPaint)

            val valStr = ellipsize(tile.value, 14)
            canvas.drawText(valStr, tableRect.right - 38f, cursorY, rowValuePaint)
            val delta = if (showPercent) tile.deltaLabel else tile.absoluteDeltaLabel
            if (!delta.isNullOrBlank()) {
                val valW = rowValuePaint.measureText(valStr)
                rowDeltaPaint.color = when {
                    delta.startsWith("+") -> Color.parseColor("#76C885")
                    delta.startsWith("−") || delta.startsWith("-") -> Color.parseColor("#E38D85")
                    else -> Color.parseColor("#A59DA2")
                }
                canvas.drawText(delta, tableRect.right - 38f - valW - 22f, cursorY, rowDeltaPaint)
            }
            if (idx < rows.lastIndex && cursorY + 20f < tableRect.bottom - 16f) {
                canvas.drawLine(tableRect.left + 38f, cursorY + 22f, tableRect.right - 38f, cursorY + 22f, dividerPaint)
            }
            cursorY += rowHeight
        }

        // Top insight pill if space permits
        val insightTop = tableRect.bottom + 24f
        val firstInsight = summary.insights.firstOrNull()
        if (firstInsight != null && insightTop + 86f < HEIGHT - 68f) {
            val insRect = RectF(pad, insightTop, WIDTH - pad, insightTop + 84f)
            canvas.drawRoundRect(insRect, 28f, 28f, cardPaint)
            canvas.drawRoundRect(insRect, 28f, 28f, cardStroke)
            dotPaint.color = firstInsight.accentArgb.toInt()
            canvas.drawCircle(insRect.left + 38f, insRect.centerY(), 8f, dotPaint)
            canvas.drawText(
                ellipsize(firstInsight.text, 56),
                insRect.left + 62f,
                insRect.centerY() + 9f,
                rowLabelPaint.apply { textSize = 24f }
            )
        }

        // Bottom watermark
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#756D72")
            textSize = 23f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("Tracker Hub · Local-first personal dashboard", WIDTH / 2f, HEIGHT - 40f, footerPaint)

        return bitmap
    }

    fun writePngToStream(
        summary: OverviewSummary,
        isSwedish: Boolean,
        output: OutputStream,
        showPercent: Boolean = true
    ) {
        val bmp = renderBitmap(summary, isSwedish, showPercent)
        try {
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.flush()
        } finally {
            bmp.recycle()
        }
    }

    fun writeTempSharePng(
        context: Context,
        summary: OverviewSummary,
        isSwedish: Boolean,
        showPercent: Boolean = true
    ): File {
        val dir = File(context.cacheDir, "tracker-apks").also { it.mkdirs() }
        val file = File.createTempFile("trackerhub-recap-", ".png", dir)
        file.outputStream().use { writePngToStream(summary, isSwedish, it, showPercent) }
        return file
    }

    private fun ellipsize(text: String, maxChars: Int): String {
        return if (text.length <= maxChars) text else text.take(maxChars - 1) + "…"
    }
}
