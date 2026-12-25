package com.keepplus.app.text

/** One pen line. [points] alternates x and y. */
data class PenStroke(val color: Int, val width: Int, val points: List<Int>)

/** A drawing, stored as plain SVG so other apps can show it and this one can edit it again. */
data class Drawing(val width: Int, val height: Int, val strokes: List<PenStroke>) {
    fun toSvg(): String = buildString {
        append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $width $height\">\n")
        append("<rect width=\"$width\" height=\"$height\" fill=\"#ffffff\"/>\n")
        append("<g fill=\"none\" stroke-linecap=\"round\" stroke-linejoin=\"round\">\n")
        for (s in strokes) {
            // Repeating the first point makes a single tap show up as a dot.
            val points = (s.points.take(2) + s.points).chunked(2).joinToString(" ") { "${it[0]},${it[1]}" }
            val color = (s.color and 0xFFFFFF).toString(16).padStart(6, '0')
            append("<polyline points=\"$points\" stroke=\"#$color\" stroke-width=\"${s.width}\"/>\n")
        }
        append("</g>\n</svg>\n")
    }

    companion object {
        /** Drawings are this many units wide, whatever the screen. */
        const val WIDTH = 1000
        private val VIEW = Regex("viewBox=\"0 0 (\\d{1,5}) (\\d{1,5})\"")
        private val LINE = Regex("<polyline points=\"([-0-9, ]*)\" stroke=\"#([0-9a-f]{6})\" stroke-width=\"(\\d{1,4})\"/>")

        /** Null if the SVG was not made by this app. */
        fun parse(svg: String): Drawing? {
            val (w, h) = VIEW.find(svg)?.destructured ?: return null
            if (w.toInt() == 0 || h.toInt() == 0 || "stroke-linecap=\"round\" stroke-linejoin=\"round\">" !in svg) return null
            return Drawing(w.toInt(), h.toInt(), LINE.findAll(svg).map { m ->
                val points = m.groupValues[1].split(' ', ',').mapNotNull { it.toIntOrNull() }.drop(2)
                PenStroke(0xFF000000.toInt() or m.groupValues[2].toInt(16), m.groupValues[3].toInt(), points.take(points.size / 2 * 2))
            }.filter { it.points.isNotEmpty() }.toList())
        }
    }
}
