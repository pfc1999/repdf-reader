package com.repdf.core

fun textLine(
    text: String,
    x: Float,
    y: Float,
    width: Float,
    height: Float = 12f,
    fontSize: Float = 12f,
    bold: Boolean = false,
    elements: List<SourceElement> = emptyList(),
    runs: List<SourceRun> = emptyList(),
    referenceLineHeight: Float = 0f,
): SourceLine = SourceLine(
    text = text,
    bbox = RectF(x, y, x + width, y + height),
    baselineY = y + height * 0.8f,
    fontSize = fontSize,
    runs = runs,
    elements = elements,
    bold = bold,
    referenceLineHeight = referenceLineHeight,
)

fun nativeLine(text: String, x: Float, y: Float, width: Float, fontSize: Float = 12f, bold: Boolean = false): SourceLine {
    val style = TextStyle(fontName = "Test", fontSize = fontSize, bold = bold)
    return textLine(
        text = text, x = x, y = y, width = width, height = fontSize * 1.2f, fontSize = fontSize, bold = bold,
        runs = listOf(SourceRun(text, RectF(x, y, x + width, y + fontSize * 1.2f), style)),
    )
}

fun page(
    index: Int = 0,
    width: Float = 600f,
    height: Float = 800f,
    kind: PageKind = PageKind.SCANNED,
    lines: List<SourceLine>,
    objects: List<SourceObject> = emptyList(),
): PageContent = PageContent(index, width, height, kind, lines, objects)
