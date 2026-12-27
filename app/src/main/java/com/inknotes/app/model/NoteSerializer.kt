package com.inknotes.app.model

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** JSON (de)serialisation. Stroke points are stored as base64 little-endian float32 for compactness. */
object NoteSerializer {
    private const val VERSION = 2

    fun toJson(doc: NoteDocument): String {
        val root = JSONObject()
        root.put("version", VERSION)
        root.put("id", doc.id)
        root.put("title", doc.title)
        root.put("createdAt", doc.createdAt)
        root.put("updatedAt", doc.updatedAt)
        root.put("background", doc.background.name)
        root.put("layout", doc.layout.name)
        root.put("paperColor", doc.paperColor)
        if (!doc.pageHeader.isDefault) root.put("pageHeader", headerToJson(doc.pageHeader))
        doc.pdf?.let { pdf ->
            val sizes = FloatArray(pdf.pageCount * 2)
            pdf.pages.forEachIndexed { i, p -> sizes[i * 2] = p.width; sizes[i * 2 + 1] = p.height }
            root.put("pdf", JSONObject().put("file", pdf.fileName).put("sizes", encodeFloats(sizes)))
        }
        if (doc.inkText.isNotEmpty()) root.put("inkText", doc.inkText).put("inkTextKey", doc.inkTextKey)
        if (doc.inkLinks.isNotEmpty()) {
            root.put("inkLinks", JSONArray().apply {
                for (l in doc.inkLinks) put(JSONObject().put("id", l.id).put("strokes", JSONArray(l.strokes)).put("link", l.link))
            })
        }
        if (doc.recordings.isNotEmpty()) {
            val recs = JSONArray()
            for (r in doc.recordings) {
                val o = JSONObject().put("id", r.id).put("file", r.fileName).put("start", r.startedAt).put("dur", r.durationMs)
                if (r.transcript.isNotEmpty()) o.put("transcript", Transcript.toJson(r.transcript))
                recs.put(o)
            }
            root.put("recordings", recs)
        }

        val images = JSONArray()
        for (img in doc.images) {
            val o = JSONObject()
                .put("id", img.id)
                .put("file", img.fileName)
                .put("x", img.x.toDouble())
                .put("y", img.y.toDouble())
                .put("w", img.width.toDouble())
                .put("h", img.height.toDouble())
                .put("pinned", img.pinned)
                .put("rot", img.rotation.toDouble())
                .put("z", img.z)
            img.crop?.let { c ->
                o.put("crop", JSONObject().put("shape", c.shape.name).put("pts", encodeFloats(c.points)))
            }
            images.put(o)
        }
        root.put("images", images)

        val texts = JSONArray()
        for (t in doc.texts) {
            texts.put(
                JSONObject()
                    .put("id", t.id)
                    .put("x", t.x.toDouble())
                    .put("y", t.y.toDouble())
                    .put("w", t.width.toDouble())
                    .put("text", t.text)
                    .put("color", t.color)
                    .put("size", t.size.toDouble())
                    .put("pinned", t.pinned)
                    .put("rot", t.rotation.toDouble())
                    .put("z", t.z)
                    .put("align", t.align.name)
                    .apply {
                        if (t.audio.isNotEmpty()) put("rec", JSONArray().apply {
                            for (m in t.audio) put(JSONObject().put("o", m.offset).put("r", m.recordingId).put("t", m.atMs))
                        })
                    }
                    .put("spans", JSONArray().apply {
                        for (sp in t.spans) {
                            put(JSONObject().put("s", sp.start).put("e", sp.end).put("k", sp.kind.name).put("v", sp.value))
                        }
                    })
            )
        }
        root.put("texts", texts)

        val shapes = JSONArray()
        for (sh in doc.shapes) {
            val st = sh.style
            shapes.put(
                JSONObject()
                    .put("id", sh.id)
                    .put("kind", sh.kind.name)
                    .put("x", sh.x.toDouble())
                    .put("y", sh.y.toDouble())
                    .put("w", sh.width.toDouble())
                    .put("h", sh.height.toDouble())
                    .put("pinned", sh.pinned)
                    .put("rot", sh.rotation.toDouble())
                    .put("z", sh.z)
                    .put("outline", st.outline)
                    .put("lineColor", st.outlineColor)
                    .put("lineWidth", st.outlineWidth.toDouble())
                    .put("lineStyle", st.lineStyle.name)
                    .put("fill", st.fillColor)
                    .apply { sh.audio?.let { put("rec", it.recordingId).put("recAt", it.atMs) } }
            )
        }
        root.put("shapes", shapes)

        val strokes = JSONArray()
        for (s in doc.strokes) {
            val o = JSONObject()
                .put("id", s.id)
                .put("tool", s.tool.name)
                .put("color", s.color)
                .put("width", s.width.toDouble())
                .put("pts", encodeFloats(s.points))
            if (s.anchorId != null) o.put("anchor", s.anchorId)
            s.audio?.let { o.put("rec", it.recordingId).put("recAt", it.atMs) }
            strokes.put(o)
        }
        root.put("strokes", strokes)
        return root.toString()
    }

    fun fromJson(json: String): NoteDocument {
        val root = JSONObject(json)
        val doc = NoteDocument(
            id = root.getString("id"),
            title = root.optString("title", ""),
            createdAt = root.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = root.optLong("updatedAt", System.currentTimeMillis()),
            background = runCatching { PageBackground.valueOf(root.optString("background")) }
                .getOrDefault(PageBackground.RULED),
            layout = runCatching { PageLayout.valueOf(root.optString("layout")) }
                .getOrDefault(PageLayout.INFINITE),
            paperColor = PaperColors.sanitize(root.optInt("paperColor", PaperColors.DEFAULT)),
        )
        root.optJSONObject("pageHeader")?.let { doc.pageHeader = headerFromJson(it) }
        root.optJSONObject("pdf")?.let { o ->
            val file = o.optString("file", "")
            val sizes = runCatching { decodeFloats(o.getString("sizes")) }.getOrNull()
            if (file.isNotEmpty() && !file.contains('/') && sizes != null && sizes.size >= 2) {
                doc.pdf = PdfBacking(file, (0 until sizes.size / 2).map { PdfPageSize(sizes[it * 2], sizes[it * 2 + 1]) })
            }
        }
        doc.inkText = root.optString("inkText", "")
        doc.inkTextKey = root.optString("inkTextKey", "")
        root.optJSONArray("inkLinks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ids = o.optJSONArray("strokes") ?: continue
                val link = o.optString("link", "")
                if (NoteLink.parse(link) == null) continue
                doc.inkLinks += InkLink(o.optString("id", newId()), (0 until ids.length()).map { ids.getString(it) }, link)
            }
        }
        root.optJSONArray("recordings")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val file = o.optString("file", "")
                if (file.isEmpty() || file.contains('/')) continue
                doc.recordings += Recording(
                    o.optString("id", file), file, o.optLong("start"), o.optLong("dur"),
                    Transcript.fromJson(o.optJSONArray("transcript")),
                )
            }
        }
        root.optJSONArray("images")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                doc.images += ImageItem(
                    id = o.getString("id"),
                    fileName = o.getString("file"),
                    x = o.getDouble("x").toFloat(),
                    y = o.getDouble("y").toFloat(),
                    width = o.getDouble("w").toFloat(),
                    height = o.getDouble("h").toFloat(),
                    pinned = o.optBoolean("pinned", false),
                    rotation = o.optDouble("rot", 0.0).toFloat(),
                    z = o.optInt("z", 0),
                    crop = readCrop(o.optJSONObject("crop")),
                )
            }
        }
        root.optJSONArray("texts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                doc.texts += TextItem(
                    id = o.getString("id"),
                    x = o.getDouble("x").toFloat(),
                    y = o.getDouble("y").toFloat(),
                    width = o.getDouble("w").toFloat(),
                    text = o.getString("text"),
                    color = o.getInt("color"),
                    size = o.getDouble("size").toFloat(),
                    spans = readSpans(o.optJSONArray("spans"), o.getString("text").length),
                    pinned = o.optBoolean("pinned", true),
                    rotation = o.optDouble("rot", 0.0).toFloat(),
                    z = o.optInt("z", 0),
                    align = TextAlign.parse(o.optString("align", "")),
                    audio = readTextMarks(o.optJSONArray("rec"), o.getString("text").length),
                )
            }
        }
        root.optJSONArray("shapes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                // Skip shapes from a newer version that this one doesn't know.
                val kind = runCatching { ShapeKind.valueOf(o.getString("kind")) }.getOrNull() ?: continue
                doc.shapes += ShapeItem(
                    id = o.getString("id"),
                    kind = kind,
                    x = o.getDouble("x").toFloat(),
                    y = o.getDouble("y").toFloat(),
                    width = o.getDouble("w").toFloat(),
                    height = o.getDouble("h").toFloat(),
                    style = ShapeStyle(
                        outline = o.optBoolean("outline", true),
                        outlineColor = o.optInt("lineColor", ShapeStyle().outlineColor),
                        outlineWidth = o.optDouble("lineWidth", 3.0).toFloat(),
                        lineStyle = runCatching { LineStyle.valueOf(o.getString("lineStyle")) }
                            .getOrDefault(LineStyle.SOLID),
                        fillColor = o.optInt("fill", ShapeStyle.NO_FILL),
                    ),
                    pinned = o.optBoolean("pinned", false),
                    rotation = o.optDouble("rot", 0.0).toFloat(),
                    z = o.optInt("z", 0),
                    audio = if (o.has("rec")) AudioMark(o.getString("rec"), o.optLong("recAt")) else null,
                )
            }
        }
        root.optJSONArray("strokes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val anchor = if (o.has("anchor")) o.getString("anchor") else null
                doc.strokes += Stroke(
                    id = o.getString("id"),
                    tool = runCatching { StrokeTool.valueOf(o.getString("tool")) }.getOrDefault(StrokeTool.PEN),
                    color = o.getInt("color"),
                    width = o.getDouble("width").toFloat(),
                    points = decodeFloats(o.getString("pts")),
                    anchorId = anchor,
                    audio = if (o.has("rec")) AudioMark(o.getString("rec"), o.optLong("recAt")) else null,
                )
            }
        }
        // Drop ink anchored to images that no longer exist.
        val imageIds = doc.images.map { it.id }.toSet()
        doc.strokes.removeAll { it.anchorId != null && it.anchorId !in imageIds }
        // Older files used a different coordinate scheme for ink on pictures.
        if (root.optInt("version", 1) < 2) {
            for (i in doc.strokes.indices) {
                val s = doc.strokes[i]
                val img = doc.image(s.anchorId) ?: continue
                doc.strokes[i] = Geometry.migrateAnchoredV1(s, img)
            }
        }
        return doc
    }

    /** A crop that can't be read is dropped (the whole picture shows) rather than failing the note. */
    private fun readCrop(o: JSONObject?): CropMask? {
        if (o == null) return null
        return runCatching {
            CropMask.fromStored(CropShape.valueOf(o.getString("shape")), decodeFloats(o.getString("pts")))
        }.getOrNull()
    }

    private fun readTextMarks(arr: JSONArray?, textLength: Int): List<TextAudioMark> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val off = o.optInt("o", -1)
            val rec = o.optString("r", "")
            if (off !in 0 until textLength || rec.isEmpty()) null else TextAudioMark(off, rec, o.optLong("t"))
        }.sortedBy { it.offset }
    }

    private fun readSpans(arr: JSONArray?, textLength: Int): List<TextSpan> {
        if (arr == null) return emptyList()
        val out = ArrayList<TextSpan>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val kind = runCatching { SpanKind.valueOf(o.getString("k")) }.getOrNull() ?: continue
            val start = o.optInt("s").coerceIn(0, textLength)
            val end = o.optInt("e").coerceIn(start, textLength)
            if (end > start) out += TextSpan(start, end, kind, o.optString("v", ""))
        }
        return out
    }

    private fun headerToJson(h: PageHeader): JSONObject = JSONObject()
        .put("topic", h.topic)
        .put("date", h.dateMillis)
        .put("showDate", h.showDate)
        .put("header", h.showHeader)
        .put("footer", h.showFooter)
        .put("footerText", h.footerText)
        .put("pageNumbers", h.pageNumbers)

    private fun headerFromJson(o: JSONObject): PageHeader {
        val d = PageHeader()
        return PageHeader(
            topic = o.optString("topic", d.topic),
            dateMillis = o.optLong("date", d.dateMillis).coerceAtLeast(0L),
            showDate = o.optBoolean("showDate", d.showDate),
            showHeader = o.optBoolean("header", d.showHeader),
            showFooter = o.optBoolean("footer", d.showFooter),
            footerText = o.optString("footerText", d.footerText),
            pageNumbers = o.optBoolean("pageNumbers", d.pageNumbers),
        )
    }

    /** The cheap-to-list part of a note: title, dates and the words search looks at. */
    fun metaJson(doc: NoteDocument): String = JSONObject()
        .put("id", doc.id)
        .put("title", doc.title)
        .put("createdAt", doc.createdAt)
        .put("updatedAt", doc.updatedAt)
        .put("text", NoteSearch.indexText(doc, doc.inkText))
        .toString()

    fun encodeFloats(values: FloatArray): String {
        val buf = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.asFloatBuffer().put(values)
        return Base64.getEncoder().encodeToString(buf.array())
    }

    fun decodeFloats(text: String): FloatArray {
        val bytes = Base64.getDecoder().decode(text)
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }
}
