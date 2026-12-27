"""Builds the InkNotes user manual PDF for the new features."""
import sys
from reportlab.lib.pagesizes import A4
from reportlab.lib.units import mm
from reportlab.lib import colors
from reportlab.lib.styles import ParagraphStyle
from reportlab.lib.enums import TA_CENTER
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import (BaseDocTemplate, PageTemplate, Frame, Paragraph, Spacer, Table,
                                TableStyle, PageBreak, KeepTogether, NextPageTemplate, Flowable)
from reportlab.platypus.tableofcontents import TableOfContents

FONT_DIR = "/usr/share/fonts/truetype/dejavu/"
LIB_DIR = "/usr/share/fonts/truetype/liberation/"
pdfmetrics.registerFont(TTFont("Sans", FONT_DIR + "DejaVuSans.ttf"))
pdfmetrics.registerFont(TTFont("Sans-Bold", FONT_DIR + "DejaVuSans-Bold.ttf"))
pdfmetrics.registerFont(TTFont("Sans-Oblique", LIB_DIR + "LiberationSans-Italic.ttf"))
pdfmetrics.registerFont(TTFont("Sans-BoldOblique", LIB_DIR + "LiberationSans-BoldItalic.ttf"))
pdfmetrics.registerFontFamily("Sans", normal="Sans", bold="Sans-Bold", italic="Sans-Oblique",
                              boldItalic="Sans-BoldOblique")

INK = colors.HexColor("#1F2430")
MUTED = colors.HexColor("#5B6170")
RULE = colors.HexColor("#D9DCE3")
FREE = colors.HexColor("#1E7A4F")
FREE_BG = colors.HexColor("#E8F5EE")
KEY = colors.HexColor("#6B3FA0")
KEY_BG = colors.HexColor("#F1EBF8")
NOTE_BG = colors.HexColor("#FFF7E0")
NOTE_LINE = colors.HexColor("#E3B341")

W, H = A4
MARGIN = 20 * mm

base = ParagraphStyle("base", fontName="Sans", fontSize=10, leading=14.5, textColor=INK)
S = {
    "body": base,
    "small": ParagraphStyle("small", parent=base, fontSize=8.5, leading=12, textColor=MUTED),
    "title": ParagraphStyle("title", parent=base, fontName="Sans-Bold", fontSize=30, leading=36),
    "subtitle": ParagraphStyle("subtitle", parent=base, fontSize=13, leading=18, textColor=MUTED),
    "part": ParagraphStyle("part", parent=base, fontName="Sans-Bold", fontSize=22, leading=28),
    "h1": ParagraphStyle("h1", parent=base, fontName="Sans-Bold", fontSize=15.5, leading=20,
                         spaceBefore=4, spaceAfter=4),
    "h2": ParagraphStyle("h2", parent=base, fontName="Sans-Bold", fontSize=10.5, leading=14,
                         spaceBefore=8, spaceAfter=2, keepWithNext=1),
    "bullet": ParagraphStyle("bullet", parent=base, leftIndent=14, bulletIndent=3, spaceAfter=1.5),
    "step": ParagraphStyle("step", parent=base, leftIndent=18, bulletIndent=0, spaceAfter=1.5),
    "cell": ParagraphStyle("cell", parent=base, fontSize=8.8, leading=12),
    "cellb": ParagraphStyle("cellb", parent=base, fontSize=8.8, leading=12, fontName="Sans-Bold"),
    "toc0": ParagraphStyle("toc0", parent=base, fontName="Sans-Bold", fontSize=11, leading=18, spaceBefore=6),
    "toc1": ParagraphStyle("toc1", parent=base, fontSize=10, leading=15, leftIndent=14),
}


class Doc(BaseDocTemplate):
    def __init__(self, path):
        super().__init__(path, pagesize=A4, leftMargin=MARGIN, rightMargin=MARGIN,
                         topMargin=MARGIN + 4 * mm, bottomMargin=MARGIN,
                         title="InkNotes User Manual", author="InkNotes",
                         subject="Guide to the new InkNotes features")
        frame = Frame(MARGIN, MARGIN, W - 2 * MARGIN, H - 2 * MARGIN - 4 * mm, id="f",
                      leftPadding=0, rightPadding=0, topPadding=0, bottomPadding=0)
        self.addPageTemplates([
            PageTemplate("cover", [frame], onPage=self.cover_page),
            PageTemplate("normal", [frame], onPage=self.normal_page),
        ])
        self.section = ""
        self.part_pages = {}
        self._next_parts = {}

    def handle_documentBegin(self):
        self.part_pages, self._next_parts = self._next_parts or self.part_pages, {}
        super().handle_documentBegin()

    def section_for(self, page):
        best = ""
        for pg in sorted(self.part_pages):
            if pg <= page:
                best = self.part_pages[pg]
        return best

    def afterFlowable(self, f):
        if isinstance(f, Paragraph) and getattr(f, "toc_level", None) is not None:
            text = f.toc_text
            key = "h%d" % id(f)
            self.canv.bookmarkPage(key)
            self.canv.addOutlineEntry(text, key, level=f.toc_level, closed=f.toc_level == 0)
            self.notify("TOCEntry", (f.toc_level, text, self.page, key))
            if f.toc_level == 0:
                self._next_parts[self.page] = text

    def cover_page(self, c, d):
        c.saveState()
        c.setFillColor(INK)
        c.rect(0, H - 95 * mm, W, 95 * mm, stroke=0, fill=1)
        c.setFillColor(FREE)
        c.rect(0, H - 98 * mm, W / 2, 3 * mm, stroke=0, fill=1)
        c.setFillColor(KEY)
        c.rect(W / 2, H - 98 * mm, W / 2, 3 * mm, stroke=0, fill=1)
        c.restoreState()

    def normal_page(self, c, d):
        c.saveState()
        c.setFont("Sans", 8)
        c.setFillColor(MUTED)
        c.drawString(MARGIN, H - MARGIN + 2 * mm, "InkNotes user manual")
        sec = self.section_for(d.page)
        if sec:
            c.drawRightString(W - MARGIN, H - MARGIN + 2 * mm, sec)
        c.setStrokeColor(RULE)
        c.setLineWidth(0.6)
        c.line(MARGIN, H - MARGIN, W - MARGIN, H - MARGIN)
        c.drawCentredString(W / 2, MARGIN - 9 * mm, str(d.page))
        c.restoreState()


def heading(text, level, style, toc_text=None):
    p = Paragraph(text, style)
    p.toc_level = level
    p.toc_text = toc_text or text
    return p


def P(text, style="body"):
    return Paragraph(text, S[style])


def bullets(items):
    return [Paragraph(t, S["bullet"], bulletText="•") for t in items]


def steps(items):
    return [Paragraph(t, S["step"], bulletText="%d." % (i + 1)) for i, t in enumerate(items)]


class Badge(Flowable):
    """A small coloured label."""

    def __init__(self, text, fg, bg):
        super().__init__()
        self.text, self.fg, self.bg = text, fg, bg
        self.w = pdfmetrics.stringWidth(text, "Sans-Bold", 7.5) + 10

    def wrap(self, aw, ah):
        return self.w, 13

    def draw(self):
        c = self.canv
        c.setFillColor(self.bg)
        c.setStrokeColor(self.fg)
        c.setLineWidth(0.7)
        c.roundRect(0, 0, self.w, 12, 3, stroke=1, fill=1)
        c.setFillColor(self.fg)
        c.setFont("Sans-Bold", 7.5)
        c.drawString(5, 3.3, self.text)


def box(flowables, bg, line, pad=8):
    t = Table([[flowables]], colWidths=[W - 2 * MARGIN])
    t.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, -1), bg),
        ("LINEBEFORE", (0, 0), (0, -1), 3, line),
        ("LEFTPADDING", (0, 0), (-1, -1), pad + 2),
        ("RIGHTPADDING", (0, 0), (-1, -1), pad),
        ("TOPPADDING", (0, 0), (-1, -1), pad - 2),
        ("BOTTOMPADDING", (0, 0), (-1, -1), pad),
    ]))
    return t


def note(text, title="Good to know"):
    return box([P("<b>%s</b>" % title), Spacer(1, 2), P(text)], NOTE_BG, NOTE_LINE)


def table(rows, widths, header=True, accent=INK):
    data = [[Paragraph(str(c), S["cellb"] if (header and r == 0) else S["cell"]) for c in row]
            for r, row in enumerate(rows)]
    t = Table(data, colWidths=widths, repeatRows=1 if header else 0)
    style = [
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("LINEBELOW", (0, 0), (-1, -1), 0.5, RULE),
        ("TOPPADDING", (0, 0), (-1, -1), 4),
        ("BOTTOMPADDING", (0, 0), (-1, -1), 5),
        ("LEFTPADDING", (0, 0), (-1, -1), 5),
        ("RIGHTPADDING", (0, 0), (-1, -1), 5),
    ]
    if header:
        style += [("LINEBELOW", (0, 0), (-1, 0), 1.2, accent)]
    t.setStyle(TableStyle(style))
    return t


def feature(num, title, group, where, what, how_to, how_it_works, extra=None, good=None):
    """One feature section: heading, badge, where to find it, what, steps, how it works, notes."""
    free = group == "free"
    badge = Badge("FREE · ON YOUR PHONE", FREE, FREE_BG)
    out = [KeepTogether([
        heading("%s&nbsp;&nbsp;%s" % (num, title), 1, S["h1"], "%s  %s" % (num, title)),
        badge, Spacer(1, 5),
        P("<font color='#5B6170'><b>Where:</b></font> " + where),
        Spacer(1, 4),
        P(what),
    ])]
    out += [P("How to use it", "h2")] + steps(how_to)
    if extra:
        out += extra
    out += [P("How it works", "h2")] + bullets(how_it_works)
    if good:
        out += [Spacer(1, 6), note(good)]
    out += [Spacer(1, 14)]
    return out


def feature_list(story, items):
    for it in items:
        story += feature(**it)


# ---------------------------------------------------------------------------------- content

FREE_FEATURES = [
    dict(num="A1", title="The bookshelf, notebooks, sections, tags and favourites", group="free",
         where="The app opens on the <b>Bookshelf</b>. The bar along the bottom has "
               "<b>Bookshelf · All notes · Recent · Favourites</b>; the round <b>+</b> button makes notes and notebooks.",
         what="Organise notes the way you organise paper: notebooks with coloured covers standing on a wooden "
              "bookshelf, sections inside notebooks, and tags that cut across all of them. Favourites and "
              "Recent give you one-tap access to what you use most.",
         how_to=[
             "The <b>Home</b> bookshelf has two parts. The upper shelves hold your <b>Notebooks</b> as "
             "hardcover books in their cover colours; the lower shelves hold <b>Loose notes</b>, the notes "
             "that are not in any notebook, as paper booklets with a small preview of the first page. A red "
             "ribbon with a gilt star, hanging down the cover, marks a favourite notebook or note. The author "
             "is printed on the cover in gilt (on a notebook) or in italics under the title (on a note). A brass "
             "padlock shows that a book is protected with a password (see A14).",
             "Each part starts sorted A–Z by name. Numbers sort the way you count (<i>Week 2</i> before "
             "<i>Week 10</i>), and capital letters and accents do not change the order.",
             "To change the order, tap the brass-edged tag under a part’s nameplate (for example "
             "<i>Title: A–Z</i>). A wooden panel opens with three ways to arrange the books, each in either "
             "direction: <b>Title</b> (A → Z or Z → A), <b>Last modified</b> (newest or oldest first) and "
             "<b>Date created</b> (newest or oldest first). The chosen plate shines brass. Notebooks and loose "
             "notes each keep their own order, and the app remembers it.",
             "Scroll the shelf up and down to see everything. When a part fills more than three shelves it "
             "shows two, with a <b>Show all</b> button below; tap it to unfold the rest and "
             "<b>Show fewer</b> to fold them away again.",
             "Tap a book to open it; long-press it for its menu. Tap an empty shelf to make your first "
             "notebook or note.",
             "Inside a notebook, the top bar takes the notebook’s cover colour and reads <b>Notebook</b> "
             "(or <b>Section of …</b>), so you always know where you are. Its ⋮ menu holds that notebook’s "
             "own options. Tap <b>Bookshelf</b> in the bottom bar to go straight back to the shelf; the back "
             "arrow goes up one level.",
             "Tap the round <b>+</b> button at the bottom right. It opens into <b>Note</b>, <b>Notebook</b> "
             "and <b>Import PDF or pictures</b> (inside a notebook, <b>Section</b> instead of Notebook). Tap "
             "outside, or the ×, to close it.",
             "Choose <b>Notebook</b>. A name is required (the OK button stays grey until you type one), for "
             "example <i>Biology</i>. You can also add an <b>Author</b>, and choose a cover colour. "
             "<b>Note</b> asks for the note’s name (and author) in the same way before the note opens; "
             "imported PDFs and pictures are offered their file name, which you can change.",
             "If the author’s name is longer than 16 letters, a third box appears: <b>Short name for the "
             "shelf</b>, for example <i>G. G. Márquez</i> for <i>Gabriel García Márquez</i>. It is required "
             "then; the shelf shows the short name, while printed books and PDFs show the full name.",
             "Open the notebook and use <b>+ → Section</b> to split it up (for example <i>Week 3</i>). "
             "<b>+ → Note</b> inside a notebook or section puts the note there.",
             "<b>All notes</b> lists every note. When you use tags, a row of tag filters appears at its top: "
             "<b>All</b>, then each <i>#tag</i>.",
             "Inside a notebook or section, the line at the top of the list (for example "
             "<i>Modified: newest first</i>) shows how its sections and notes are ordered; tap it to choose "
             "title A–Z or Z–A, last modified or date created, newest or oldest first. The same order is "
             "used for <b>All notes</b>, <b>Favourites</b> and tag lists.",
             "Long-press a note for <b>Name &amp; author…</b>, <b>Move to notebook…</b>, <b>Tags…</b>, "
             "<b>Add to favourites</b>, <b>Share or export…</b>, <b>Protect with password…</b>, "
             "<b>Move to hidden shelf</b> and <b>Delete</b>.",
             "In <b>Tags…</b> type tags separated by commas or #, for example <i>exam, chapter 3</i>.",
             "Tap the ☆ on any note to pin it to <b>Favourites</b>. <b>Recent</b> lists notes in the order "
             "you last opened them.",
             "Long-press a notebook or section for <b>Rename &amp; cover…</b> (name, author and colour), "
             "<b>Add to favourites</b>, <b>Share notebook…</b>, <b>Protect with password…</b>, "
             "<b>Move to hidden shelf</b> (notebooks) or <b>Delete</b>. Favourite notebooks are listed first "
             "in the <b>Favourites</b> tab.",
             "Every delete asks first, in a pop-up. Deleted notes and notebooks go to <b>Recently deleted</b> "
             "for 30 days, so you can bring them back (see A16).",
         ],
         how_it_works=[
             "Notebooks and sections are folders stored on your phone. A note belongs to at most one folder; "
             "tags are labels, so a note can carry any number of them.",
             "Deleting a notebook or section moves it, with its sections and notes, to Recently deleted; "
             "restoring it brings everything back in place.",
             "Tags are stored in lower case without duplicates, so <i>Exam</i> and <i>exam</i> are the same tag.",
             "A notebook counts as modified when any note in it, or in one of its sections, changes; an empty "
             "notebook counts from the day it was made. Equal dates fall back to A–Z.",
         ]),
    dict(num="A2", title="Search everything, including handwriting", group="free",
         where="The <b>Search</b> (magnifier) button on the home screen.",
         what="One search box finds notes by title, typed text, tags, handwriting the app has read, and the "
              "words spoken in transcribed recordings.",
         how_to=[
             "Tap <b>Search</b> and start typing. Results update as you type and show how many notes match.",
             "Type several words to narrow the results: a note must contain every word.",
             "Type <b>#tag</b> to filter by tag, for example <i>#exam photosynthesis</i> finds notes tagged "
             "<i>exam</i> that mention <i>photosynthesis</i>.",
         ],
         how_it_works=[
             "Typed text, titles and tags are searched directly. Matching ignores capitals and accents.",
             "Handwriting is read in the background: when you leave a note, or the editor pauses, the app "
             "converts that note’s ink to text with Google’s on-device handwriting model and saves it "
             "alongside the note. It only re-reads a note when its ink has changed.",
             "The handwriting model downloads once (about 20 MB), on Wi-Fi, the first time a note contains "
             "handwriting. After that, reading happens entirely on the phone.",
             "Recording transcripts (see A7) are included in search too, and so are the words printed or "
             "written in your pictures and imported PDFs (see A19).",
         ],
         good="A note you have just written may not be findable by its handwriting until you have left it once "
              "and the model has finished downloading. Recognition follows your phone’s language and falls "
              "back to English."),
    dict(num="A3", title="Backup to Google Drive (or anywhere)", group="free",
         where="Bookshelf: the <b>Backup</b> tile at the top → <b>Back up now…</b>, <b>Automatic backup</b>, "
               "<b>Restore from backup…</b>",
         what="Keep a complete copy of every notebook, note, picture, recording and flashcard in a single "
              "backup file, stored in Google Drive or any other location your phone can save to.",
         how_to=[
             "<b>Automatic backup…</b> → choose where to keep the file. To use Google Drive, pick "
             "<b>Drive</b> in the file picker that opens. From then on the backup is refreshed every day.",
             "Open <b>Automatic backup…</b> again to see the last backup time, any error, "
             "<b>Change file</b> or <b>Turn off</b>.",
             "<b>Back up now…</b> writes a one-off backup file wherever you choose.",
             "On a new phone (or after reinstalling), use <b>Restore from backup…</b> and pick the file.",
         ],
         how_it_works=[
             "The backup is one .zip file containing your notes, folders, pictures, PDFs, audio and the "
             "flashcard deck. It uses Android’s own file picker, so it works with Google Drive, other cloud "
             "drives, an SD card or a USB stick without a separate sign-in.",
             "Automatic backup runs once a day in the background (Android chooses the exact time, usually when "
             "the phone is idle and connected), and only rewrites the file if something changed.",
             "Restore never deletes anything. Notes you don’t have are added, older copies are updated to the "
             "newer version, and flashcard progress is merged.",
         ]),
    dict(num="A4", title="Import PDFs and pictures, and write on them", group="free",
         where="The <b>+</b> button → <b>Import PDF or pictures</b>",
         what="Bring lecture slides, worksheets, papers and photos into a note and annotate them with the pen, "
              "highlighter, text and shapes, just like any other page.",
         how_to=[
             "Tap <b>+ → Import PDF or pictures</b> and choose what to import:",
             "<b>PDF (write on its pages)</b>: pick a PDF. Each PDF page becomes a page of a new note, "
             "with room to write around and on top of it.",
             "<b>Pictures (one per page)</b>: pick one or more photos; each becomes its own page.",
             "<b>Word or PowerPoint file</b>: shows how to convert it. In Word, PowerPoint, Google Docs or "
             "Slides choose <i>Save as / Download → PDF</i>, then import the PDF.",
             "Write on the pages. Use <b>Share or export… → PDF</b> to get an annotated PDF back.",
         ],
         how_it_works=[
             "The original PDF is copied into the note and its pages are drawn as the page background, "
             "rendered sharply at your current zoom. Your ink sits on a layer above, so the PDF itself is never "
             "changed.",
             "Password-protected or damaged PDFs cannot be opened.",
         ]),
    dict(num="A5", title="Share and export", group="free",
         where="In a note: ⋮ → <b>Share or export…</b> (and <b>Save as PDF…</b>). For a whole notebook: "
               "long-press it → <b>Share notebook…</b>",
         what="Send a note or a whole notebook to anyone, in the format that suits them.",
         how_to=[
             "Choose <b>Share or export…</b> and pick a format:",
             "<b>PDF</b>: every page exactly as it looks, including PDF backgrounds, pictures and ink. You "
             "are then asked how the PDF should look (below).",
             "<b>Like a book</b>: page 1 is a <b>cover</b> in the notebook’s colour with the title and "
             "<i>by</i> author; then a <b>Contents</b> page listing every note (and section) in order with "
             "its page number; then each note starts on its own <b>title page</b> showing just its name, "
             "like a new chapter, followed by its pages. Sections get a title page too, and pages are "
             "numbered at the foot.",
             "<b>Plain</b>: just the note pages, with nothing added (no cover, contents or title pages).",
             "<b>Pictures (one per page)</b>: PNG images, good for messaging apps.",
             "<b>Markdown text</b>: typed text with headings, lists and checklists kept, for other notes apps.",
             "<b>Web page (opens in any browser)</b>: a single .html file with the pages and text inside. "
             "The person you send it to can open it on any phone or computer without InkNotes.",
             "Android’s share sheet opens: send it by email, chat, Drive, Bluetooth and so on.",
         ],
         how_it_works=[
             "A book follows the order you see in the notebook: its own notes first, then each section with "
             "its notes, using the sort order you chose (see A1). The contents runs over as many pages as it "
             "needs, and its page numbers count the cover and contents pages.",
             "A note or notebook with a password asks for it before it can be shared. Notes moved to the "
             "hidden shelf are left out of a notebook’s book.",
             "Everything is produced on the phone; nothing is uploaded by InkNotes itself.",
             "The web page is a self-contained file, not a hosted link. To get a link, upload the file to "
             "Drive (or similar) from the share sheet and share that link.",
         ]),
    dict(num="A6", title="Audio linked to your writing", group="free",
         where="In a note: the <b>microphone</b> button (<b>Record audio</b>) in the toolbar; ⋮ → "
               "<b>Recordings</b>",
         what="Record a lecture or meeting while you take notes. Later, tap any word you wrote and hear what "
              "was being said at that moment.",
         how_to=[
             "Tap the microphone. Allow microphone access the first time. A red bar shows "
             "<i>Recording — what you write is linked to this moment</i>.",
             "Write or type as normal. Recording continues if you switch apps or lock the screen (a notification "
             "lets you get back).",
             "Tap the button again (<b>Stop</b>) to finish. The recording is saved in the note.",
             "To listen, open ⋮ → <b>Recordings</b> and choose one, or press play in the player bar.",
             "While the player is open, <b>tap any handwriting or typed word</b> to jump to the moment it "
             "was written. Handwriting made later than the current playback position is shown faded, so you "
             "can watch your notes build up in time with the audio.",
             "Use the speed button to cycle 1× → 1.25× → 1.5× → 2× → 0.75×, and the slider to scrub.",
         ],
         how_it_works=[
             "Every pen stroke you make while recording is stamped with the time since the recording began. "
             "Tapping handwriting finds the nearest stamped stroke and starts playback 3 seconds before it, "
             "so you hear the lead-in.",
             "Typed text is stamped word by word: each word you type while recording remembers when you "
             "started it (words typed within 2 seconds of each other share a time). Tapping a typed word "
             "plays from just before it. Editing the text later, including autocorrect, keeps the times.",
             "Handwriting converted to typed text keeps its times line by line, and a shape made with "
             "Hold to snap keeps the time it was drawn.",
             "Text typed before this update, or while not recording, has no time: tapping it shows a hint.",
             "Audio is recorded on the phone as compressed .m4a. Only one note can record at a time.",
             "Deleting a recording removes the audio only; your writing stays.",
         ]),
    dict(num="A7", title="Transcribe recordings on the phone", group="free",
         where="In a note: ⋮ → <b>Recordings</b> → choose a recording → <b>Transcribe</b> / "
               "<b>Show transcript</b>",
         what="Turn a recording into text without sending the audio anywhere. Transcripts become searchable "
              "and can be copied as text.",
         how_to=[
             "Open <b>Recordings</b>, pick a recording and tap <b>Transcribe</b>.",
             "A progress window shows <i>Transcribing recording 1 of 1 on this phone…</i>. You can cancel.",
             "When it finishes, choose <b>Show transcript</b> to read it, with approximate time stamps.",
         ],
         how_it_works=[
             "The app decodes the audio and feeds it to Android’s <b>on-device</b> speech recogniser "
             "(Google speech services). The audio never leaves the phone.",
             "Requires <b>Android 13 or newer</b>. If the speech model for your language is still downloading, "
             "the app asks you to try again in a few minutes; if your language isn’t offered on-device, it "
             "tells you so.",
             "Time stamps are estimated from where each phrase falls in the audio, so treat them as approximate.",
         ]),
    dict(num="A8", title="Handwriting to text", group="free",
         where="In a note: <b>Lasso select</b> tool → draw a loop around writing → <b>Smart</b>",
         what="Convert handwriting into typed, editable text, or copy it to paste into another app.",
         how_to=[
             "Choose the <b>Lasso select</b> tool and draw a loop around the words.",
             "Tap <b>Smart</b> in the selection bar.",
             "<b>Convert to typed text</b> replaces the ink with a text box in the same place, at a matching "
             "size. Undo brings the ink back.",
             "<b>Copy as text</b> puts the words on the clipboard and shows what was read.",
         ],
         how_it_works=[
             "The selected strokes are grouped into lines and read by Google ML Kit’s digital-ink recogniser, "
             "which works from the pen’s movement (not a photo), so it copes well with joined-up writing.",
             "The model is a one-time download of about 20 MB. If it isn’t on the phone yet, the app downloads "
             "it the first time you use Smart (this needs a connection once). After that it works offline.",
         ]),
    dict(num="A9", title="Maths: solve, show working, graph and convert", group="free",
         where="Lasso a handwritten expression → <b>Smart</b> → <b>Solve maths</b>",
         what="Write a sum, an equation, a graph equation such as y = 2x + 5, or a unit conversion by hand "
              "and get the answer with the working shown.",
         how_to=[
             "Write the maths by hand, lasso it and choose <b>Smart → Solve maths</b>.",
             "The <b>Maths</b> window shows what was read. Fix it in the box if the recogniser got a symbol "
             "wrong; the answer updates as you type.",
             "Choose <b>Degrees</b> or <b>Radians</b> for trigonometry.",
             "<b>Write answer</b> adds the answer to the page next to your expression.",
             "<b>Graph</b> appears whenever there is something to draw: a function of x (<i>x² − 4</i>, "
             "<i>f(x) = 2x + 1</i>) or any equation in x and y (<i>y = 2x + 5</i>, <i>2x + 3y = 6</i>, "
             "<i>x² + y² = 25</i>). Tap it to add the graph to the page as a picture below your writing.",
         ],
         how_it_works=[
             "Arithmetic is simplified one step at a time, so you see the working (e.g. 12 × 4 + 3 → 48 + 3 → "
             "51). Answers are shown as fractions where exact, with the decimal alongside.",
             "Linear and quadratic equations are solved algebraically with each step shown "
             "(e.g. 2x + 3 = 11 → 2x = 8 → x = 4). Other equations are solved numerically.",
             "Equations in x and y are rearranged for y with the steps shown, wherever y is written "
             "(e.g. 2x + 3y = 6 → 3y = −2x + 6 → y = −(2/3)x + 2), then graphed. Equations that can’t be "
             "rearranged that way, like circles (x² + y² = 25) or xy = 1, are drawn as the curve where both "
             "sides are equal, on a square grid so circles look round, with the view zoomed to fit.",
             "Handwriting recognition sometimes reads the letter x as a times sign (2×+5). The app spots "
             "this: a × with nothing to multiply on one side is treated as x.",
             "Supported: + − × ÷, powers, brackets, √, π, e, factorial, sin cos tan and their inverses, "
             "log, ln, abs, exp.",
             "Conversions such as <i>5 km to miles</i> cover length, mass, volume, time, speed, area, "
             "temperature, data and energy.",
             "All calculation happens on the phone.",
         ]),
    dict(num="A10", title="Smart ink: neat shapes, tables and handwriting", group="free",
         where="Shape snapping: note ⋮ → <b>Settings…</b> → <b>Hold to snap shapes</b>. Clean-up: lasso → <b>Smart</b> → "
               "<b>Straighten into shapes &amp; tables</b> or <b>Tidy handwriting</b>",
         what="Draw roughly and let the app tidy up: wobbly lines become straight, boxes become rectangles, "
              "rough grids become tables, and uneven writing is levelled.",
         how_to=[
             "Turn on <b>Hold to snap shapes</b> (on by default). Draw a line, box, circle, triangle, diamond or "
             "arrow and <b>keep the pen still for a moment</b> at the end of the stroke. It snaps into a clean "
             "shape in your pen colour. Lift without pausing and the stroke stays freehand.",
             "For drawings you already made, lasso them and choose <b>Smart → Straighten into shapes &amp; "
             "tables</b>. Recognised shapes are replaced; crossing horizontal and vertical lines become a "
             "neat table grid.",
             "For handwriting, lasso it and choose <b>Smart → Tidy handwriting</b>. Each line is straightened "
             "onto a level baseline and word spacing is evened out, without changing your letters.",
             "Undo reverses any of these in one step.",
             "Snapped shapes are pinned to the page so you can write over them. To move, resize, restyle or "
             "delete one, tap its small round <b>pin badge</b> to unpin it: inside the top-right corner of a "
             "large shape, just outside a small one, and just past the end of a line or arrow.",
         ],
         how_it_works=[
             "Shape recognition compares the stroke with ideal lines, polygons and ellipses and only replaces "
             "it when the fit is close; otherwise you see <i>No shapes found in the selection</i>.",
             "Tidy handwriting moves and rotates whole words; it never redraws them.",
             "Runs entirely on the phone.",
         ]),
    dict(num="A11", title="Focus mode and Pomodoro timer", group="free",
         where="In a note: the <b>timer</b> button (<b>Focus mode</b>). On the bookshelf: the <b>Today</b> tile",
         what="Hide distractions and study in timed sessions with breaks (the Pomodoro technique).",
         how_to=[
             "In a note, tap the timer button. The system bars and note details are hidden and a small pill "
             "at the bottom shows the phase and time left, with pause/play and exit buttons.",
             "If no session is running, a focus session starts straight away (25 minutes unless you chose "
             "another rhythm).",
             "When focus time ends you get an alert (<i>Focus session done — take a 5-minute break</i>); when "
             "the break ends, <i>Break’s over</i>. Every 4th break is a long one.",
             "Control the timer from the notification (Pause, Resume, Skip, Stop), from the pill, or from "
             "the <b>Today</b> tile on the bookshelf.",
             "Choose the rhythm in <b>Today</b>: <b>25 / 5 min</b> (long break 15), <b>50 / 10 min</b> "
             "(long break 20, every 3rd), or <b>15 / 3 min</b> (long break 10).",
             "Leave focus mode with the exit button on the pill or the timer button. The timer keeps running "
             "until you stop it.",
         ],
         how_it_works=[
             "The timer is stored with its end time, so it stays correct if the app is closed, the phone "
             "restarts, or the app is updated. An alarm wakes the app exactly when a phase ends.",
             "On Android 13+ the app asks permission to show notifications. If exact alarms aren’t allowed, "
             "the alert may arrive up to a minute or so late.",
             "Today shows how many focus sessions you’ve completed so far today.",
         ]),
    dict(num="A12", title="Today: your review queue", group="free",
         where="Bookshelf: the <b>Today</b> tile at the top",
         what="One place that tells you what to study today: the focus timer, flashcards that are due, and "
              "notes that are worth re-reading.",
         how_to=[
             "Tap the <b>Today</b> tile. The top part is the focus timer (see A11).",
             "<b>Flashcards</b> shows how many cards are due; tap <b>Review</b> to go through them "
             "(see A15 for how reviewing works).",
             "<b>Look again</b> lists notes you wrote 1, 3, 7, 14, 30 or 60 days ago, e.g. "
             "<i>Cell biology — written 3 days ago</i>. Tap one to open it.",
             "Turn on <b>Remind me at 5 pm when there’s something to review</b> for a daily notification. "
             "Tapping it opens Today.",
         ],
         how_it_works=[
             "Re-reading at growing gaps (spaced repetition) helps notes move into long-term memory. "
             "A note is left out if you have already opened it today.",
             "The reminder is checked once a day around 5 pm and only notifies you if there is something due.",
         ],
         good="The whole Today screen works offline."),
    dict(num="A13", title="Dictation: type by speaking", group="free",
         where="In a note: the <b>microphone</b> button at the start of the text bar (shown with the "
               "<b>Text</b> tool or while typing in a text box)",
         what="Speak instead of typing. Your words appear in the text box at the cursor as you say them.",
         how_to=[
             "Tap into a text box (or select one), then tap the microphone in the text bar. With no text box "
             "open, a new one is started near the top of the screen.",
             "The first time, allow InkNotes to use the microphone.",
             "Speak normally. Words appear as they are recognised and are corrected as "
             "you go on; a pause ends a sentence and listening carries on for the next one.",
             "Tap the microphone again (it is highlighted while listening) to stop. Closing the text box or "
             "leaving the note also stops it.",
             "Say punctuation such as <i>comma</i> or <i>full stop</i> if your phone’s speech service "
             "supports it; spacing and capitals at the start of sentences are added for you.",
         ],
         how_it_works=[
             "Uses the phone’s own speech service (Google’s on most phones), in your phone’s language. "
             "Depending on the phone this happens on the device or through Google’s servers; InkNotes itself "
             "sends nothing.",
             "After about four silent pauses in a row it stops by itself, so the microphone is not left on.",
             "Dictation and audio recording can’t run at the same time, since both need the microphone.",
         ],
         good="If the button says speech typing isn’t available, install or enable the Google app / Speech "
              "Services, or use the microphone key on your keyboard (Gboard) instead."),
    dict(num="A14", title="Privacy: passwords, encryption, the hidden shelf and safe deleting", group="free",
         where="Long-press a book → <b>Protect with password…</b> / <b>Move to hidden shelf</b>. "
               "Bookshelf ⋮ → <b>Hidden shelf</b>",
         what="Keep private notebooks and notes behind a password of their own, and keep some of them off "
              "the bookshelf entirely, on a hidden shelf that only opens with its password. Everything "
              "protected this way is stored encrypted, so it can’t be read without the password even "
              "outside the app.",
         how_to=[
             "<b>Protect a notebook or note:</b> long-press it → <b>Protect with password…</b>, type a "
             "password (at least 4 characters) twice and tap <b>Set password</b>. Each notebook or note has "
             "its own password. On the shelf it gets a brass padlock and its first page is no longer shown.",
             "Opening, sharing, renaming or moving a protected item asks for its password. Once given, "
             "it stays open while you use the app and locks again when the app has been in the background "
             "for more than a minute.",
             "A protected notebook also guards everything inside it, including its sections and notes.",
             "To remove a password: long-press → <b>Remove password</b> (asks for it first). The note or "
             "notebook is stored unencrypted again.",
             "To change a password: long-press → <b>Change password…</b>, enter the current password, then "
             "the new one twice.",
             "<b>Hidden shelf:</b> long-press a notebook or loose note → <b>Move to hidden shelf</b>. The "
             "first time, choose the hidden shelf’s password. Hidden items disappear from the bookshelf, "
             "the lists, search and Today.",
             "To see them: Bookshelf ⋮ → <b>Hidden shelf</b> and enter its password. The shelf looks the same, "
             "with <i>Hidden notebooks</i> and <i>Hidden notes</i>. Long-press an item → <b>Return to the "
             "bookshelf</b> to bring it back. The back arrow, or <b>Bookshelf</b> in the bottom bar, leaves the hidden shelf.",
             "Moving something to the hidden shelf asks for the shelf’s password (once per visit), because "
             "hidden notes are encrypted with it.",
             "<b>Change the hidden shelf’s password:</b> open the hidden shelf, then ⋮ → <b>Change hidden "
             "shelf password…</b>. Enter the current password, then the new one twice.",
             "<b>Deleting:</b> every delete in the app asks for confirmation in a pop-up: notes, notebooks, "
             "sections, recordings, flashcards, and on the page the × on a picture, shape or text box, the "
             "lasso’s delete and the keyboard’s Delete key. A protected notebook or note always asks for its "
             "password before the confirmation, even if it is already open.",
         ],
         how_it_works=[
             "<b>Encryption.</b> Each protected note gets its own random key, and all its files (the page "
             "content, pictures, the imported PDF, recordings, its thumbnail and its flashcards) are "
             "encrypted with AES-256-GCM, which also detects any tampering. A note inside a protected "
             "notebook uses the notebook’s password; one with its own password uses that; a hidden note "
             "uses the hidden shelf’s password.",
             "The note’s key is itself locked with a key made from the password (PBKDF2-SHA256, 600,000 "
             "rounds, random salt), so it can only be unlocked by typing the password. Passwords are never "
             "stored, only a fingerprint to check them. The many rounds make guessing slow for an attacker, "
             "and also mean an unlock takes a moment on the phone: the button shows <i>Unlocking…</i> "
             "meanwhile.",
             "Passwords set in earlier versions used 60,000 rounds. They still work, and are upgraded to "
             "600,000 automatically the first time the right password is typed; nothing else changes.",
             "Changing a password only re-locks each note’s small key, so it is quick; the files themselves "
             "aren’t rewritten. Removing the password decrypts the files.",
             "Backups (and Android’s own backup) contain the encrypted files, so a backup file can’t be read "
             "without the password either. Restored notes open with the password they had when the backup "
             "was made.",
             "Android’s own backup (to your Google account, and phone-to-phone transfer) includes your notes, "
             "folders, study progress and settings, but not the picture clipboard, the automatic-backup "
             "file choice or a running focus timer. Android only makes the cloud copy when it can encrypt it "
             "with your screen lock.",
             "Titles, dates and author names are not encrypted, so the shelf can show them; nothing else is.",
             "While a protected note is open, a decrypted copy of its PDF or a recording exists only as long "
             "as it takes to open it; a recording is stored in the clear while it is being made and is "
             "encrypted as soon as it stops.",
             "Notes protected before this version are encrypted the first time their password is entered.",
             "Protected and hidden pages, the hidden shelf and the inside of a protected notebook are kept "
             "out of Android’s recent-apps preview and screenshots (a screenshot comes out blank), and "
             "protected notes stay out of the Today queue.",
             "Search finds a protected note by its title only, never by its contents.",
         ],
         good="A forgotten password cannot be recovered or reset, for a book or for the hidden shelf, and "
              "because the notes are encrypted, nobody (including the app) can open them without it. Choose "
              "ones you will remember."),
    dict(num="A15", title="Review flashcards with spaced repetition", group="free",
         where="In a note: ⋮ → <b>Review flashcards (n)</b>. Everywhere: bookshelf ⋮ → <b>Review flashcards</b>, "
               "or <b>Today</b>. These appear only while you have flashcards.",
         what="Flashcards you made with earlier versions of InkNotes stay with their notes. The app shows each "
              "card again at the right moment to fix it in memory.",
         how_to=[
             "Tap <b>Review flashcards</b>. Read the question, try to recall the answer, then tap "
             "<b>Show answer</b>.",
             "Rate yourself honestly. Each button shows when you’ll see the card next:",
         ],
         how_it_works=[
             "Reviewing uses the SM-2 spaced-repetition algorithm and runs completely on the phone, offline "
             "and free. Each card remembers how easy you find it, and the gap grows each time you get it right.",
             "Cards are saved with your notes, included in backups, encrypted with protected notes, and removed "
             "if you delete their note. Use <b>Delete card</b> during review to drop a card you don’t want.",
             "This version has no way to make new flashcards: they were made by the AI study tools, which have "
             "been removed.",
         ],
         extra=[Spacer(1, 6), table([
             ["Button", "Meaning", "Next review"],
             ["Again", "I didn’t remember", "In 10 minutes, and the card restarts from the beginning"],
             ["Hard", "I remembered with difficulty", "A little later than last time (at least 1 day)"],
             ["Good", "I remembered", "1 day, then 3 days, then the gap keeps multiplying"],
             ["Easy", "Too easy", "4 days at first, then much longer gaps"],
         ], [22 * mm, 48 * mm, W - 2 * MARGIN - 70 * mm], accent=FREE)]),
    dict(num="A16", title="Recently deleted: get deleted things back", group="free",
         where="Bookshelf ⋮ → <b>Recently deleted</b>.",
         what="Deleting a note or a notebook no longer removes it straight away. It waits in Recently deleted "
              "for 30 days, so a mistake can be undone.",
         how_to=[
             "Delete a note or a notebook as before (long-press → <b>Delete</b>, or ⋮ → <b>Delete note</b> in a "
             "note). The pop-up says it moves to Recently deleted. Right after, an <b>Undo</b> button appears "
             "at the bottom of the screen for a few seconds.",
             "Later, open Bookshelf ⋮ → <b>Recently deleted</b>. Each item shows what it is, where it was and "
             "how many days are left.",
             "Tap an item, or <b>Restore</b>, to put it back exactly where it was, with its tags, favourite "
             "mark, author and password.",
             "To remove something for good now: its ⋮ → <b>Delete forever</b>. To clear everything: ⋮ at the "
             "top → <b>Empty Recently deleted</b>. Protected items ask for their password first.",
         ],
         how_it_works=[
             "A deleted notebook takes its sections and notes with it, and restoring it brings them all back. "
             "A note you deleted on its own before stays in Recently deleted when its notebook comes back.",
             "Nothing is moved or decrypted: protected notes stay encrypted the whole time, and things from "
             "the hidden shelf are only listed while the hidden shelf is open.",
             "After 30 days, items are deleted for good the next time you open the app.",
             "Items in Recently deleted don’t appear on the shelf, in lists, search, Today or flashcard review.",
         ]),
    dict(num="A17", title="Unlock with your fingerprint or face", group="free",
         where="Offered right after you type a password. Turn it on or off: Bookshelf ⋮ → <b>Fingerprint unlock</b>.",
         what="Open protected notebooks, notes and the hidden shelf with a touch instead of typing the password. "
              "The password always keeps working.",
         how_to=[
             "Open a protected notebook or note and type its password as usual. The app asks "
             "<i>Unlock with fingerprint next time?</i> Tap <b>Use fingerprint</b> and touch the sensor (or "
             "look at the phone).",
             "From then on, opening it shows the fingerprint prompt. Tap <b>Use password</b> on the prompt if "
             "you prefer to type it.",
             "<b>Not now</b> isn’t asked again for that password. Each password is set up separately.",
             "Deleting a protected item also accepts your fingerprint. Removing or changing a password "
             "always needs the password typed.",
             "To stop using it everywhere, untick Bookshelf ⋮ → <b>Fingerprint unlock</b>. Ticking it again "
             "lets the app offer it again.",
         ],
         how_it_works=[
             "Your fingerprint or face never reaches the app: Android checks it. The key that opens the notes is "
             "sealed by a key in the phone’s secure hardware (Android Keystore) that only works right after "
             "a successful check, so it is as safe as the phone’s own lock.",
             "It skips the slow password stretching, so unlocking is instant.",
             "If you add a new fingerprint or face to the phone, Android cancels the hardware key on purpose. "
             "The app then asks for the password once and offers to set fingerprint unlock up again.",
             "The sealed keys are never backed up or copied to another phone. Changing or removing a password "
             "forgets its fingerprint unlock.",
             "Needs a phone with a strong (Class 3) fingerprint or face sensor. The menu item is hidden on "
             "phones without one.",
         ]),
    dict(num="A18", title="Save to InkNotes from other apps", group="free",
         where="Any app’s <b>Share</b> button → <b>InkNotes</b>.",
         what="Send a PDF from your email, photos from the gallery or text from a web page straight into a new note.",
         how_to=[
             "In the other app, tap <b>Share</b> and choose <b>InkNotes</b>.",
             "A small window opens over that app. Check the note’s name (taken from the file name, the "
             "subject or the first line of the text) and add an author if you like.",
             "Tap <b>Notebook</b> to choose where it goes (or leave it at <i>None</i> for a loose note). A "
             "protected notebook asks for its password first.",
             "Leave <b>Open the note after saving</b> ticked to go straight to it, or untick it to stay in "
             "the app you were using. Tap <b>Save</b>.",
         ],
         how_it_works=[
             "A PDF becomes a note with one sheet per page to write on, as with Import. Pictures become one "
             "note with a picture per sheet. Text becomes a note with one text box you can edit.",
             "The file is copied into InkNotes, so the note keeps working if the original is deleted.",
             "Notebooks on the hidden shelf are only offered while the hidden shelf is open.",
         ]),
    dict(num="A19", title="Search inside PDFs and pictures", group="free",
         where="Automatic. Use <b>Search</b> as usual.",
         what="Search finds words printed or handwritten in your imported PDFs, scanned pages and photos (a "
              "whiteboard, a slide), not only in typed text and your own ink.",
         how_to=[
             "Import a PDF or pictures, share them into InkNotes, or insert a picture into a note.",
             "Give the app a moment: the pages are read in the background.",
             "Search for a word on the page. The result shows the line it was found in.",
         ],
         how_it_works=[
             "Reading uses Google ML Kit text recognition on the phone, provided by Google Play services. "
             "Pictures and pages are never sent anywhere.",
             "It runs when the battery isn’t low, a page at a time, and picks up where it left off. A long "
             "book can take a few minutes the first time. Only new pictures and pages are read later.",
             "Password-protected and hidden notes are not read, because their contents are never searchable "
             "from the shelf.",
             "Deleting a picture from a note also removes its words from search. Recognition is best for "
             "printed Latin-alphabet text; neat handwriting in photos often works too.",
         ]),
    dict(num="A20", title="Two notes side by side", group="free",
         where="In a note: ⋮ → <b>Open another note beside…</b>. On a tablet: long-press a note → "
               "<b>Open in a window beside</b>.",
         what="Read a lecture PDF on one side and write your notes on the other, or compare two notes.",
         how_to=[
             "Open the first note, then ⋮ → <b>Open another note beside…</b> and pick the second note. The "
             "most recently used notes are at the top.",
             "Android splits the screen and opens it next to the first. Drag the bar between them to change "
             "their sizes.",
             "Each side is a full editor with its own tools. Close one with its back arrow.",
         ],
         how_it_works=[
             "It uses Android’s split screen, so it works best on tablets and foldables. On a phone the note "
             "may open full screen instead; switch between them with the recent-apps button.",
             "A note can be open in one window at a time, so two copies never overwrite each other.",
             "A protected note asks for its password in its own window.",
         ]),
    dict(num="A21", title="Faster pen", group="free",
         where="Automatic. The extra low-latency mode: in a note, ⋮ → <b>Settings…</b> → "
               "<b>Low-latency pen (test)</b> (Android 10 and newer).",
         what="The line follows the pen more closely, so writing feels more like paper.",
         how_to=[
             "Nothing to do for the basic improvements: they are always on.",
             "To try the low-latency mode, open ⋮ → <b>Settings…</b> in any note and turn on "
             "<b>Low-latency pen (test)</b>. Write a few lines to compare.",
             "If lines flicker or look wrong on your device, turn it off again.",
         ],
         how_it_works=[
             "Always on: pen movements are handled the moment they arrive instead of once per screen refresh, "
             "and with a stylus the app draws a short predicted stretch just ahead of the nib "
             "(androidx.input motion prediction). The prediction is shown only, never saved.",
             "Low-latency mode: the stroke being written is drawn straight into the picture the screen is "
             "showing (front-buffered rendering, from Google’s androidx.graphics library), skipping one to "
             "three frames of waiting. It uses the app’s own pens, so the line doesn’t change when you lift "
             "the pen.",
             "The highlighter, and shapes you hold to snap, are always drawn the normal way.",
         ],
         good="The low-latency mode depends on the phone’s graphics hardware and hasn’t been tested on every "
              "device yet, which is why it is off to start with."),
    dict(num="A22", title="Links between notes", group="free",
         where="While typing in a text box: the <b>Link</b> button (chain) on the text bar, or type <b>[[</b>. "
               "For handwriting: Lasso → <b>Smart</b> → <b>Link…</b>. In a note: ⋮ → <b>Linked from…</b>, "
               "<b>Copy link to this page</b> and <b>Paste link here</b>.",
         what="Point from one note to a notebook, a section, another note, or an exact place in a note (some words, "
              "some handwriting or a page), and jump there with a tap. Every note can also list the notes that "
              "link to it.",
         how_to=[
             "<b>Link some words.</b> Open a text box, select the words (for example <i>see the cell diagram</i>) "
             "and tap <b>Link</b> on the text bar → <b>Link to a note or notebook…</b>. Search, then tap what it "
             "should open. The words turn blue and underlined.",
             "<b>Insert a link by name.</b> With nothing selected, <b>Link → Link to a note or notebook…</b> "
             "inserts the chosen name as the link. Faster still: type <b>[[</b> and the start of a name, for "
             "example <i>[[lec</i>, and tap a suggestion.",
             "<b>Link to an exact place.</b> Go to the place first. Select words in a text box and tap "
             "<b>Link → Copy link to these words</b>; or lasso handwriting and tap <b>Smart → Copy link to this "
             "handwriting</b>; or use ⋮ → <b>Copy link to this page</b> (<i>this spot</i> on the infinite canvas). "
             "Then, in the other note, select words and tap <b>Link → Paste link</b>, or use ⋮ → <b>Paste link "
             "here</b> for a new box that shows where it goes (for example <i>Lecture 3 › “cell wall”</i>).",
             "<b>Make handwriting a link.</b> Lasso it, then <b>Smart → Link…</b> and pick the target. A small "
             "blue chain badge appears at its top-right corner.",
             "<b>Open a link.</b> With the move (hand) or select tool, tap it. With the pen, tap the chain badge "
             "of linked handwriting (a tap on text with the pen still writes). If <b>Draw with stylus only</b> "
             "is on, a finger tap opens links. A link to a place scrolls there and lights it up for a moment.",
             "<b>Go back</b> with the back arrow: you return to the note the link was in. Following a link to a "
             "note you came from goes back to it.",
             "<b>Change or remove a link:</b> press and hold it for <b>Open</b>, <b>Open beside</b> (split "
             "screen), <b>Change link…</b>, <b>Remove link</b> and <b>Copy link</b>. While typing, put the cursor "
             "in the link and use the Link button.",
             "<b>Linked from…</b> (in ⋮) lists the notes that link to this one. Tap one to open it at the link.",
         ],
         how_it_works=[
             "A link remembers <i>what</i> it points to, not its name or position, so renaming, moving to another "
             "notebook, sorting and restoring a backup never break it.",
             "Names inserted by the app (with <b>[[</b>, or with nothing selected) follow renames: the next time "
             "the note is opened they show the new name. Words you selected and linked yourself never change.",
             "A link to words also remembers the words, so it still finds them after the text box moves or is "
             "edited; if they are gone it opens at that text box. A link to handwriting finds the ink wherever "
             "it was moved.",
             "If the target is in <b>Recently deleted</b>, the link offers to restore it. If it was deleted for "
             "good, the link turns grey and says so.",
             "In a PDF of a notebook (Share notebook → PDF book) or of several notes, links between notes in the "
             "same file are clickable and jump to the right page; links to anything else stay as blue text.",
         ],
         extra=[P("Locked and hidden documents", "h2")] + bullets([
             "<b>A link never skips a lock.</b> Opening a protected notebook or note through a link asks for its "
             "password (or fingerprint) exactly as from the shelf; ones already unlocked in this visit open "
             "straight away.",
             "<b>No private words are copied.</b> A link to a place inside a protected or hidden note stores only "
             "which text box or page, never the words there.",
             "<b>The hidden shelf stays secret.</b> Hidden notebooks and notes are offered as link targets only "
             "while the hidden shelf is open, and a link to one always reads <b>Private link</b>, with a padlock; opening it "
             "asks for the hidden shelf’s password before anything is shown. If you link words you typed "
             "yourself to a hidden note, the app reminds you that those words can be read by anyone who can open "
             "the note.",
             "<b>Links inside a protected note are encrypted</b> with the rest of the note.",
             "<b>Linked from</b> never reveals a locked note: links in protected notes count only while they are "
             "unlocked, and links in hidden notes only while the hidden shelf is open.",
             "Removing a password, or bringing something back from the hidden shelf, turns its <i>Private link</i> "
             "labels back into its name; protected targets show a padlock before their name.",
         ]),
         good="Links work inside InkNotes. Copied links stay in the app (they aren’t put on the phone’s clipboard), "
              "so they can’t be pasted into other apps."),
]



def build(path):
    doc = Doc(path)
    story = []
    cw = W - 2 * MARGIN

    # ---------------------------------------------------------------- cover
    story += [Spacer(1, 28 * mm),
              Paragraph("<font color='white'>InkNotes</font>", S["title"]),
              Spacer(1, 4),
              Paragraph("<font color='#C9CEDA'>User manual · New features</font>",
                        ParagraphStyle("cs", parent=S["subtitle"], fontSize=16, leading=22)),
              Spacer(1, 52 * mm)]
    story += [P("This manual introduces every new feature in InkNotes, explains how to use it step by step, "
                "and describes what happens behind the scenes.", "subtitle"), Spacer(1, 10)]
    groups = box([Badge("ALL FEATURES · FREE", FREE, FREE_BG), Spacer(1, 6),
                  P("<b>Everything runs in the app, without an account or API key</b>"), Spacer(1, 3),
                  P("Notebooks, search, backup, PDF import, sharing, audio, transcription, handwriting to text, "
                    "maths, smart ink, focus mode, the review queue, dictation, privacy, flashcard review, "
                    "Recently deleted, fingerprint unlock, saving from other apps, search inside PDFs and pictures, "
                    "two notes side by side, a faster pen and links between notes. 22 features.", "small")], FREE_BG, FREE)
    story += [groups, Spacer(1, 30 * mm),
              P("Edition: December 2026. Applies to the InkNotes debug build from the "
                "<i>claude/android-notes-media-canvas-x026m5</i> branch.", "small"),
              NextPageTemplate("normal"), PageBreak()]

    # ---------------------------------------------------------------- contents
    story += [P("Contents", "h1"), Spacer(1, 6)]
    toc = TableOfContents()
    toc.levelStyles = [S["toc0"], S["toc1"]]
    toc.dotsMinLevel = 0
    story += [toc, PageBreak()]

    # ---------------------------------------------------------------- overview
    story += [heading("Before you start", 0, S["part"]), Spacer(1, 8),
              P("Every InkNotes feature is built into the app and costs nothing to use. You don’t need an "
                "account or an API key. Most features work completely offline; a few need a connection once to "
                "download a model. The table below shows every feature at a glance."), Spacer(1, 10)]
    rows = [["", "Feature", "Where to find it", "Internet?"]]
    overview_free = [
        ("A1", "Bookshelf, notebooks, tags, favourites", "Bookshelf, + button, bottom bar", "No"),
        ("A2", "Search, including handwriting", "Top bar → Search", "Once (model)"),
        ("A3", "Backup to Google Drive", "Bookshelf → Backup tile", "For Drive"),
        ("A4", "Import PDFs and pictures", "+ → Import PDF or pictures", "No"),
        ("A5", "Share and export", "Note ⋮ → Share or export…", "No"),
        ("A6", "Audio linked to writing", "Note → microphone", "No"),
        ("A7", "Transcribe recordings", "Note ⋮ → Recordings", "No *"),
        ("A8", "Handwriting to text", "Lasso → Smart", "Once (model)"),
        ("A9", "Maths", "Lasso → Smart → Solve maths", "Once (model)"),
        ("A10", "Smart ink", "Hold pen still; Lasso → Smart", "No"),
        ("A11", "Focus mode and Pomodoro", "Note → timer; Today tile", "No"),
        ("A12", "Today review queue", "Bookshelf → Today tile", "No"),
        ("A13", "Dictation (speech to text)", "Text bar → microphone", "Phone-dependent"),
        ("A14", "Passwords, encryption, hidden shelf", "Long-press a book; Bookshelf ⋮", "No"),
        ("A15", "Review flashcards", "Note ⋮; Bookshelf ⋮; Today", "No"),
        ("A16", "Recently deleted", "Bookshelf ⋮ → Recently deleted", "No"),
        ("A17", "Fingerprint or face unlock", "After typing a password", "No"),
        ("A18", "Save from other apps", "Other app → Share → InkNotes", "No"),
        ("A19", "Search inside PDFs and pictures", "Automatic; Search", "Once (model)"),
        ("A20", "Two notes side by side", "Note ⋮ → Open another note beside…", "No"),
        ("A21", "Faster pen", "Automatic; Note ⋮ → Settings…", "No"),
        ("A22", "Links between notes", "Text bar → Link; type [[; Lasso → Smart", "No"),
    ]
    rows += [list(r) for r in overview_free]
    t = table(rows, [12 * mm, 62 * mm, 66 * mm, cw - 140 * mm])
    story += [t, Spacer(1, 4),
              P("* Transcription runs on the phone, but Android may need to download the speech model for your "
                "language the first time.", "small"), Spacer(1, 12)]
    story += [P("Finding your way around", "h2")] + bullets([
        "<b>Bookshelf</b>: the first screen. Notebooks on the upper shelves, loose notes below, both A–Z. "
        "At the top are two tiles: <b>Today</b> (focus timer and review) and <b>Backup</b> (it shows when "
        "the last automatic backup ran). The top bar has Search; its ⋮ menu has the hidden shelf, "
        "Recently deleted, Theme, Fingerprint unlock (on phones with a sensor) and Privacy policy (and Review "
        "flashcards when you have some).",
        "<b>The + button</b> (bottom right) makes things: a <b>Note</b>, a <b>Notebook</b> (a <b>Section</b> "
        "inside a notebook) or an import from a PDF or pictures.",
        "<b>The bottom bar</b> switches between <b>Bookshelf</b>, <b>All notes</b>, <b>Recent</b> and "
        "<b>Favourites</b>.",
        "<b>Privacy policy</b>: Bookshelf ⋮ → <b>Privacy policy</b> shows what the app stores, what leaves the "
        "phone (only ML Kit’s model downloads and diagnostics, and dictation if your phone’s "
        "speech service is online) and how to delete your data.",
        "<b>Themed icon</b>: on Android 13 and newer, turning on <i>Themed icons</i> in the wallpaper "
        "settings shows InkNotes’ icon in your wallpaper colours.",
        "<b>Getting back home</b>: from any list or notebook, tap <b>Bookshelf</b> in the bottom bar. Inside "
        "a notebook the top bar is tinted in the notebook’s colour, and its ⋮ menu is about that notebook.",
        "<b>Note editor</b>: the top bar has Undo and Redo (plus the microphone and focus timer when there is "
        "room). Under it, one short line says when the note was last edited and made. The tool row has pan, "
        "select, pen, highlighter, eraser, lasso and text, then <b>Insert</b> (a picture or a shape).",
        "<b>The note’s ⋮ menu</b> is in short groups: recording, focus and flashcards; rename, share and "
        "<b>Save as PDF…</b> and <b>Open another note beside…</b>; links (<b>Linked from…</b>, <b>Copy link to "
        "this page</b>, <b>Paste link here</b>); <b>Page setup…</b> and <b>Settings…</b>; paste and reset zoom; delete.",
        "<b>Page setup…</b> opens a panel with the page size (infinite canvas, A4 or Letter, portrait or "
        "landscape), the background (plain, ruled, grid, dots, to-do, Cornell, planner, music), the page "
        "colour and the header &amp; footer. Changes show on the page straight away.",
        "<b>Settings…</b> opens a panel of switches: draw with stylus only, hold to snap shapes, spelling "
        "&amp; auto-correct, low-latency pen (Android 10+), dark pages (in dark mode), plus Theme and Keyboard shortcuts.",
        "<b>Lasso → Smart</b>: select ink with the lasso tool, then tap Smart for handwriting, maths and smart-ink "
        "actions.",
        "On a phone, the microphone and focus timer move to the top of the ⋮ menu, with the same names.",
    ])
    story += [Spacer(1, 8), P("Permissions the app may ask for", "h2"),
              table([["Permission", "Why", "When it is asked"],
                     ["Microphone", "Recording audio linked to your writing", "First time you tap Record"],
                     ["Notifications", "Recording indicator, focus timer, daily review reminder",
                      "First time you start a timer or turn on the reminder (Android 13+)"],
                     ["Alarms &amp; reminders", "Ring exactly when a focus or break period ends",
                      "Allowed by default on most phones; otherwise alerts may be slightly late"]],
                    [32 * mm, 70 * mm, cw - 102 * mm])]

    # ---------------------------------------------------------------- Part A
    story += [PageBreak(), heading("Features", 0, S["part"], "Features"), Spacer(1, 6),
              box([P("Everything here is built into InkNotes and runs on your phone. You don’t need an "
                     "account, a subscription or an API key. Your notes stay on your device unless you "
                     "choose to back them up or share them.")], FREE_BG, FREE), Spacer(1, 14)]
    feature_list(story, FREE_FEATURES)

    # ---------------------------------------------------------------- troubleshooting
    story += [PageBreak(), heading("Troubleshooting", 0, S["part"]), Spacer(1, 8),
              P("Common problems", "h2"),
              table([["Problem", "What to do"],
                     ["Couldn’t download handwriting recognition",
                      "Connect to the internet (Wi-Fi for background reading) and try Smart again."],
                     ["Handwritten note not found by search",
                      "Leave the note once so it is read in the background; make sure the model has downloaded."],
                     ["Transcribing needs Android 13 or newer", "On-device transcription isn’t available on this "
                      "phone. Recording and tap-to-play still work."],
                     ["Speech model is downloading", "Android is fetching the language model. Try again in a "
                      "few minutes."],
                     ["Couldn’t open that PDF", "The file may be damaged or password-protected. Save an "
                      "unprotected copy and import that."],
                     ["Focus alerts arrive late or not at all",
                      "Allow notifications for InkNotes, and allow Alarms &amp; reminders in Android settings. "
                      "Some phones’ battery savers delay alarms; exclude InkNotes from them."],
                     ["Automatic backup shows an error",
                      "Open Automatic backup… and tap Change file to pick the location again (Drive access may "
                      "have been revoked)."],
                     ["Another note is already recording", "Stop that recording first; one note records at a "
                      "time."],
                     ["Speech typing isn’t available on this phone",
                      "Install or enable the Google app / Speech Services, or use your keyboard’s microphone key."],
                     ["Wrong password", "Passwords are case-sensitive. A forgotten password can’t be reset."],
                     ["Note asks for an earlier password",
                      "It was encrypted with a password it had before (for example, restored from an old "
                      "backup). Enter that password once; it then moves to the current one."],
                     ["Unlocking takes a second or two",
                      "That’s expected: the password is stretched 600,000 times so it can’t be guessed quickly. "
                      "The first unlock of a password from an older version also upgrades it."],
                     ["A screenshot of the hidden shelf or a protected note is black",
                      "That’s on purpose: private pages are blocked from screenshots and the recent-apps preview."],
                     ["A notebook asks for a password again",
                      "Unlocks are forgotten after a minute in the background, so the password is asked again."],
                     ["Fingerprint unlock asks for the password",
                      "A fingerprint or face was added to the phone, or there were too many tries. Type the "
                      "password once; the app offers to set fingerprint unlock up again."],
                     ["A deleted note isn’t in Recently deleted",
                      "It was there for more than 30 days, or it is on the hidden shelf: open the hidden shelf "
                      "first."],
                     ["InkNotes isn’t in another app’s Share list",
                      "It accepts PDFs, pictures and text. Other files (Word, PowerPoint) need saving as PDF first."],
                     ["Words in a PDF aren’t found yet",
                      "Reading runs in the background when the battery isn’t low, and needs Google Play services. "
                      "Protected and hidden notes are never read."],
                     ["A link is grey", "What it pointed to was deleted for good. Press and hold it → Change link… "
                      "or Remove link."],
                     ["Tapping a link writes a dot instead", "The pen writes. Switch to the hand or select tool, tap the "
                      "chain badge, or turn on Draw with stylus only and tap with a finger."],
                     ["A link shows Private link with a padlock", "It points to something on the hidden shelf. Open it (the "
                      "hidden shelf’s password is asked) to see it."],
                     ["Lines flicker with the low-latency pen",
                      "Turn off ⋮ → Settings… → Low-latency pen (test) and tell the developer which phone it is."]],
                    [70 * mm, cw - 70 * mm], accent=FREE)]

    doc.multiBuild(story)


if __name__ == "__main__":
    build(sys.argv[1])
