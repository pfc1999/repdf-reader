package com.repdf.core.validation

import com.repdf.core.BlockType
import com.repdf.core.DocumentAnalyzer
import com.repdf.core.LayoutHint
import com.repdf.core.LayoutHintType
import com.repdf.core.PageContent
import com.repdf.core.PageKind
import com.repdf.core.RectF
import com.repdf.core.ReflowBlockType
import com.repdf.core.ReflowBuilder
import com.repdf.core.SourceElement
import com.repdf.core.SourceLine
import com.repdf.core.SourceObject
import com.repdf.core.SourceObjectKind
import java.io.File
import java.util.Base64
import kotlin.math.max

/**
 * Offline validation CLI. It runs the real :core analysis on page content
 * produced by an external OCR (tools/validation) so that reading order,
 * paragraph grouping, tables, formulas, captions and keep-together groups can
 * be checked against the actual sample PDFs without an Android device.
 *
 * Input: build/validation/valid_<sample>.tsv (see the scripts under tools/validation).
 */
fun main(args: Array<String>) {
    val dir = File(args.getOrNull(0) ?: "build/validation")
    val files = dir.listFiles { f -> f.name.startsWith("valid_") && f.name.endsWith(".tsv") }
        ?.sortedBy { it.name } ?: emptyList()
    if (files.isEmpty()) {
        println("No valid_*.tsv found in ${dir.absolutePath}")
        return
    }
    val report = StringBuilder()
    for (file in files) {
        val sample = file.name.removePrefix("valid_").removeSuffix(".tsv")
        val pages = parseTsv(file)
        val layout = DocumentAnalyzer.analyze(pages)
        val doc = ReflowBuilder.build(layout)

        report.appendLine("=".repeat(110))
        report.appendLine("SAMPLE $sample  pages=${pages.size}")
        for (p in pages) {
            report.appendLine(
                "  source p${p.pageIndex + 1}: ${p.kind} lines=${p.lines.size} objects=${p.objects.size} chars=${p.charCount}",
            )
        }
        for (pl in layout.pages) {
            report.appendLine(
                "--- page ${pl.pageIndex + 1} bodyFont=${"%.2f".format(pl.bodyFontSize)} blocks=${pl.blocks.size} excluded=${pl.excludedLines.size}",
            )
            for (b in pl.blocks) {
                val snippet = b.text.replace("\n", " ").take(46)
                report.appendLine(
                    "  #${b.order} ${b.type} level=${b.headingLevel ?: "-"} grp=${b.groupId ?: "-"} " +
                        "indent=${"%.2f".format(b.firstLineIndentEm)} hang=${"%.2f".format(b.hangingIndentEm)} " +
                        "sb=${"%.2f".format(b.spaceBeforeEm)} tokens=${b.tokens.size} " +
                        "bbox=(${"%.1f".format(b.bbox.left)},${"%.1f".format(b.bbox.top)}," +
                        "${"%.1f".format(b.bbox.right)},${"%.1f".format(b.bbox.bottom)}) \"$snippet\"",
                )
            }
            for (e in pl.excludedLines) {
                report.appendLine("  excluded[${e.reason}] \"${e.text}\"")
            }
        }
        report.appendLine("GROUPS (${layout.groups.size}):")
        for (g in layout.groups) {
            report.appendLine(
                "  group ${g.id} contiguous=${g.contiguous} blocks=${g.blockIds}",
            )
        }
        val counts = doc.blocks.groupingBy { it.kind }.eachCount()
        report.appendLine(
            "REFLOW items=${doc.items.size} blocks=${doc.blocks.size} " +
                "keepItems=${doc.items.count { it.keepTogether }} kinds=$counts",
        )
        val atomicCount = doc.blocks.count {
            it.kind == ReflowBlockType.FIGURE || it.kind == ReflowBlockType.TABLE || it.kind == ReflowBlockType.FORMULA
        }
        report.appendLine("  atomic crop blocks=$atomicCount")
        report.appendLine()
    }
    val text = report.toString()
    File(dir, "core_report.txt").writeText(text)
    print(text)
}

private fun parseTsv(file: File): List<PageContent> {
    val pages = ArrayList<PageContent>()
    var pageIndex = -1
    var pageWidth = 0f
    var pageHeight = 0f
    var objects = ArrayList<SourceObject>()
    var hints = ArrayList<LayoutHint>()
    val lines = ArrayList<SourceLine>()

    class Pending(
        val index: Int,
        val bbox: RectF,
        val fontSize: Float,
        val text: String,
        val elements: ArrayList<SourceElement>,
    )

    var pending: Pending? = null

    fun flushPending() {
        val p = pending ?: return
        lines.add(
            SourceLine(
                text = p.text,
                bbox = p.bbox,
                baselineY = p.bbox.bottom - p.bbox.height * 0.18f,
                fontSize = p.fontSize,
                elements = p.elements.sortedBy { it.bbox.left },
                sourceOrder = p.index,
            ),
        )
        pending = null
    }

    fun flushPage() {
        flushPending()
        if (pageIndex >= 0) {
            val ordered = lines.sortedBy { it.sourceOrder }
            pages.add(
                PageContent(
                    pageIndex = pageIndex,
                    width = pageWidth,
                    height = pageHeight,
                    kind = PageKind.SCANNED,
                    lines = ordered,
                    objects = objects,
                    charCount = ordered.sumOf { it.text.length },
                    layoutHints = hints,
                ),
            )
        }
        lines.clear()
        objects = ArrayList()
        hints = ArrayList()
    }

    for (raw in file.readLines()) {
        if (raw.isBlank()) continue
        val t = raw.split('\t')
        when (t[0]) {
            "PAGE" -> {
                flushPage()
                pageIndex = t[1].toInt()
                pageWidth = t[2].toFloat()
                pageHeight = t[3].toFloat()
            }

            "OBJ" -> objects.add(
                SourceObject(
                    bbox = RectF(t[2].toFloat(), t[3].toFloat(), t[4].toFloat(), t[5].toFloat()),
                    kind = if (t[1] == "VECTOR") SourceObjectKind.VECTOR else SourceObjectKind.IMAGE,
                ),
            )

            "HINT" -> {
                val classId = t[1].toInt()
                val type = LayoutHintType.entries.getOrNull(classId)
                if (type != null) {
                    hints.add(
                        LayoutHint(
                            type = type,
                            bbox = RectF(t[3].toFloat(), t[4].toFloat(), t[5].toFloat(), t[6].toFloat()),
                            score = t[2].toFloat(),
                        ),
                    )
                }
            }

            "LINE" -> {
                flushPending()
                pending = Pending(
                    index = t[1].toInt(),
                    bbox = RectF(t[2].toFloat(), t[3].toFloat(), t[4].toFloat(), t[5].toFloat()),
                    fontSize = max(1f, t[6].toFloat()),
                    text = decode(t[7]),
                    elements = ArrayList(),
                )
            }

            "ELEM" -> {
                val p = pending
                if (p != null && p.index == t[1].toInt()) {
                    p.elements.add(
                        SourceElement(
                            text = decode(t[6]),
                            bbox = RectF(t[2].toFloat(), t[3].toFloat(), t[4].toFloat(), t[5].toFloat()),
                        ),
                    )
                }
            }
        }
    }
    flushPage()
    return pages
}

private fun decode(value: String): String = String(Base64.getDecoder().decode(value), Charsets.UTF_8)
