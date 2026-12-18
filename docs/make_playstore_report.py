"""Builds the InkNotes Google Play readiness audit and publishing guide (PDF)."""
import sys
from reportlab.lib.pagesizes import A4
from reportlab.lib.units import mm
from reportlab.lib import colors
from reportlab.lib.styles import ParagraphStyle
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
pdfmetrics.registerFont(TTFont("Mono", FONT_DIR + "DejaVuSansMono.ttf"))
pdfmetrics.registerFontFamily("Sans", normal="Sans", bold="Sans-Bold", italic="Sans-Oblique",
                              boldItalic="Sans-BoldOblique")

INK = colors.HexColor("#1F2430")
MUTED = colors.HexColor("#5B6170")
RULE = colors.HexColor("#D9DCE3")
ACCENT = colors.HexColor("#1F5FA8")
NOTE_BG = colors.HexColor("#FFF7E0")
NOTE_LINE = colors.HexColor("#E3B341")
GOOD_BG = colors.HexColor("#E8F5EE")
GOOD_LINE = colors.HexColor("#1E7A4F")
CODE_BG = colors.HexColor("#F3F4F7")

SEV = {
    "BLOCKER": (colors.HexColor("#FFFFFF"), colors.HexColor("#B3261E")),
    "HIGH": (colors.HexColor("#FFFFFF"), colors.HexColor("#D9730D")),
    "MEDIUM": (colors.HexColor("#3D2E00"), colors.HexColor("#F2C230")),
    "LOW": (colors.HexColor("#FFFFFF"), colors.HexColor("#5B6170")),
    "OK": (colors.HexColor("#FFFFFF"), colors.HexColor("#1E7A4F")),
}

W, H = A4
MARGIN = 20 * mm
REPORT_DATE = "18 December 2026"
COMMIT = "85e6eaf"

base = ParagraphStyle("base", fontName="Sans", fontSize=9.6, leading=14, textColor=INK)
S = {
    "body": base,
    "small": ParagraphStyle("small", parent=base, fontSize=8.3, leading=11.5, textColor=MUTED),
    "title": ParagraphStyle("title", parent=base, fontName="Sans-Bold", fontSize=28, leading=34),
    "subtitle": ParagraphStyle("subtitle", parent=base, fontSize=13, leading=18, textColor=MUTED),
    "h1": ParagraphStyle("h1", parent=base, fontName="Sans-Bold", fontSize=16, leading=21,
                         spaceBefore=2, spaceAfter=6, textColor=ACCENT),
    "h2": ParagraphStyle("h2", parent=base, fontName="Sans-Bold", fontSize=11.5, leading=15,
                         spaceBefore=9, spaceAfter=3, keepWithNext=1),
    "h3": ParagraphStyle("h3", parent=base, fontName="Sans-Bold", fontSize=9.8, leading=13.5,
                         spaceBefore=5, spaceAfter=1, keepWithNext=1),
    "bullet": ParagraphStyle("bullet", parent=base, leftIndent=14, bulletIndent=3, spaceAfter=1.5),
    "step": ParagraphStyle("step", parent=base, leftIndent=20, bulletIndent=0, spaceAfter=2, bulletFontName="Sans"),
    "cell": ParagraphStyle("cell", parent=base, fontSize=8.4, leading=11.2),
    "cellb": ParagraphStyle("cellb", parent=base, fontSize=8.4, leading=11.2, fontName="Sans-Bold"),
    "code": ParagraphStyle("code", parent=base, fontName="Mono", fontSize=7.8, leading=10.4),
    "label": ParagraphStyle("label", parent=base, fontName="Sans-Bold", fontSize=8.6, leading=12,
                            textColor=MUTED),
    "toc0": ParagraphStyle("toc0", parent=base, fontName="Sans-Bold", fontSize=10.5, leading=17,
                           spaceBefore=2),
}


class Doc(BaseDocTemplate):
    def __init__(self, path):
        super().__init__(path, pagesize=A4, leftMargin=MARGIN, rightMargin=MARGIN,
                         topMargin=MARGIN + 4 * mm, bottomMargin=MARGIN,
                         title="InkNotes: Google Play readiness audit and publishing guide",
                         author="InkNotes", subject="Security, compliance and policy audit")
        frame = Frame(MARGIN, MARGIN, W - 2 * MARGIN, H - 2 * MARGIN - 4 * mm, id="f",
                      leftPadding=0, rightPadding=0, topPadding=0, bottomPadding=0)
        self.addPageTemplates([
            PageTemplate("cover", [frame], onPage=self.cover_page),
            PageTemplate("normal", [frame], onPage=self.normal_page),
        ])

    def afterFlowable(self, f):
        if isinstance(f, Paragraph) and getattr(f, "toc_level", None) is not None:
            text = f.toc_text
            key = "h-%s" % self.seq.nextf("heading")
            self.canv.bookmarkPage(key)
            self.notify("TOCEntry", (f.toc_level, text, self.page, key))

    def cover_page(self, c, d):
        c.saveState()
        c.setFillColor(ACCENT)
        c.rect(0, H - 14 * mm, W, 14 * mm, stroke=0, fill=1)
        c.setFillColor(colors.HexColor("#B3261E"))
        c.rect(0, H - 17 * mm, W * 0.35, 3 * mm, stroke=0, fill=1)
        c.setFillColor(colors.HexColor("#D9730D"))
        c.rect(W * 0.35, H - 17 * mm, W * 0.3, 3 * mm, stroke=0, fill=1)
        c.setFillColor(colors.HexColor("#1E7A4F"))
        c.rect(W * 0.65, H - 17 * mm, W * 0.35, 3 * mm, stroke=0, fill=1)
        c.restoreState()

    def normal_page(self, c, d):
        c.saveState()
        c.setFont("Sans", 7.8)
        c.setFillColor(MUTED)
        c.drawString(MARGIN, H - MARGIN + 2 * mm, "InkNotes · Google Play readiness audit")
        c.drawRightString(W - MARGIN, H - MARGIN + 2 * mm, REPORT_DATE)
        c.setStrokeColor(RULE)
        c.line(MARGIN, H - MARGIN + 0.5 * mm, W - MARGIN, H - MARGIN + 0.5 * mm)
        c.drawCentredString(W / 2, MARGIN - 9 * mm, "Page %d" % d.page)
        c.restoreState()


def esc(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def H1(text):
    p = Paragraph(text, S["h1"])
    p.toc_level, p.toc_text = 0, text
    return p


def H2(text):
    return Paragraph(text, S["h2"])


def H3(text):
    return Paragraph(text, S["h3"])


def P(text, style="body"):
    return Paragraph(text, S[style])


def bullets(items, style="bullet"):
    return [Paragraph(t, S[style], bulletText="•") for t in items]


def steps(items):
    return [Paragraph(t, S["step"], bulletText="%d." % (i + 1)) for i, t in enumerate(items)]


def checks(items):
    return [Paragraph(t, S["step"], bulletText="☐") for t in items]


class Badge(Flowable):
    def __init__(self, text):
        super().__init__()
        self.text = text
        self.fg, self.bg = SEV[text]

    def wrap(self, aw, ah):
        self.w = pdfmetrics.stringWidth(self.text, "Sans-Bold", 7.5) + 10
        return self.w, 12

    def draw(self):
        c = self.canv
        c.setFillColor(self.bg)
        c.roundRect(0, 0, self.w, 12, 3, stroke=0, fill=1)
        c.setFillColor(self.fg)
        c.setFont("Sans-Bold", 7.5)
        c.drawString(5, 3.3, self.text)


def badge_cell(sev):
    fg, bg = SEV[sev]
    return Paragraph('<font color="%s"><b>%s</b></font>' % (fg.hexval().replace("0x", "#"), sev),
                     ParagraphStyle("b", parent=S["cell"], backColor=bg, borderPadding=(1.5, 3, 1.5, 3),
                                    fontSize=7.4, leading=10))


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
    return box([P("<b>%s</b>" % title), P(text)], NOTE_BG, NOTE_LINE)


def good(text, title="Already in good shape"):
    return box([P("<b>%s</b>" % title), P(text)], GOOD_BG, GOOD_LINE)


def code(lines):
    t = Table([[[Paragraph(esc(l).replace(" ", "&nbsp;") or "&nbsp;", S["code"]) for l in lines]]],
              colWidths=[W - 2 * MARGIN])
    t.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, -1), CODE_BG),
        ("LEFTPADDING", (0, 0), (-1, -1), 8), ("RIGHTPADDING", (0, 0), (-1, -1), 8),
        ("TOPPADDING", (0, 0), (-1, -1), 6), ("BOTTOMPADDING", (0, 0), (-1, -1), 6),
    ]))
    return t


def table(rows, widths, header=True):
    data = []
    for r, row in enumerate(rows):
        cells = []
        for cell in row:
            if isinstance(cell, str):
                cells.append(Paragraph(cell, S["cellb"] if (header and r == 0) else S["cell"]))
            else:
                cells.append(cell)
        data.append(cells)
    total = W - 2 * MARGIN
    t = Table(data, colWidths=[total * w for w in widths], repeatRows=1 if header else 0)
    style = [
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("LINEBELOW", (0, 0), (-1, -1), 0.4, RULE),
        ("LEFTPADDING", (0, 0), (-1, -1), 4), ("RIGHTPADDING", (0, 0), (-1, -1), 4),
        ("TOPPADDING", (0, 0), (-1, -1), 3.5), ("BOTTOMPADDING", (0, 0), (-1, -1), 4),
    ]
    if header:
        style += [("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#E9EEF6")),
                  ("LINEBELOW", (0, 0), (-1, 0), 0.8, ACCENT)]
    t.setStyle(TableStyle(style))
    return t


def finding(fid, sev, title, found, why, fix, effort=None, where=None):
    head = Table([[Badge(sev), P("<b>%s  %s</b>" % (fid, title))]],
                 colWidths=[22 * mm, W - 2 * MARGIN - 22 * mm])
    head.setStyle(TableStyle([("VALIGN", (0, 0), (-1, -1), "MIDDLE"),
                              ("LEFTPADDING", (0, 0), (-1, -1), 0),
                              ("TOPPADDING", (0, 0), (-1, -1), 0), ("BOTTOMPADDING", (0, 0), (-1, -1), 2)]))
    rows = [[P("What we found", "label"), P(found)], [P("Why it matters", "label"), P(why)]]
    fix_cell = [P(x) for x in fix] if isinstance(fix, list) else P(fix)
    rows.append([P("How to fix", "label"), fix_cell])
    if where:
        rows.append([P("Where", "label"), P(where, "small")])
    if effort:
        rows.append([P("Effort", "label"), P(effort, "small")])
    body = Table(rows, colWidths=[27 * mm, W - 2 * MARGIN - 27 * mm])
    body.setStyle(TableStyle([("VALIGN", (0, 0), (-1, -1), "TOP"),
                              ("LEFTPADDING", (0, 0), (-1, -1), 0), ("RIGHTPADDING", (0, 0), (-1, -1), 2),
                              ("TOPPADDING", (0, 0), (-1, -1), 1.5), ("BOTTOMPADDING", (0, 0), (-1, -1), 2.5),
                              ("LINEBELOW", (0, -1), (-1, -1), 0.5, RULE)]))
    return [KeepTogether([head, body]), Spacer(1, 7)]


story = []

# ------------------------------------------------------------------ cover
story += [Spacer(1, 38 * mm),
          P("InkNotes", "title"),
          P("Google Play readiness audit and publishing guide", "subtitle"),
          Spacer(1, 6 * mm),
          P("Security · Privacy and compliance · Play policy · Step-by-step publishing", "body"),
          Spacer(1, 14 * mm)]
story.append(table([
    ["Item", "Value"],
    ["App", "InkNotes (package <font face='Mono'>com.inknotes.app</font>), version 1.0 (versionCode 1)"],
    ["Code audited", "Branch claude/android-notes-media-canvas-x026m5, commit %s. Updated after the AI study tools "
                     "(Claude API) were removed." % COMMIT],
    ["Report date", REPORT_DATE],
    ["Overall verdict", "<b>Not ready to submit yet, but close.</b> 6 blockers and 6 high-priority items to fix first. "
                        "The app has no fundamental problem that would stop it being accepted."],
], [0.24, 0.76]))
story += [Spacer(1, 10 * mm),
          P("This report is a technical and policy review, not legal advice. Google changes its Play "
            "policies and deadlines often. Before you submit, check every deadline and form named here "
            "against the live Play Console and the official pages listed in the Sources section.", "small"),
          NextPageTemplate("normal"), PageBreak()]

# ------------------------------------------------------------------ contents
story.append(P("<b>Contents</b>", "h1"))
toc = TableOfContents()
toc.levelStyles = [S["toc0"]]
story += [toc, PageBreak()]

# ------------------------------------------------------------------ 1 verdict
story.append(H1("1. The short answer"))
story += [
    P("<b>No, InkNotes should not be submitted to the Play Store today.</b> It is well built and its "
      "privacy design is better than most note apps: there are no ads, no analytics, no accounts, no "
      "server and no AI service, and protected notes are encrypted. But Google's technical rules and a few required "
      "documents are not yet in place. Some of these would get the upload rejected straight away, such "
      "as the target API level and the missing release signing. Others would get the app rejected or "
      "removed at review, such as the missing privacy policy."),
    Spacer(1, 4),
    P("The good news: every item below is fixable. Most are small code or configuration changes, and "
      "the rest are forms and documents you fill in once. A realistic timeline is:"),
]
story += bullets([
    "<b>About 1 week</b> to fix the blockers and high-priority items and to test on real phones.",
    "<b>At least 14 days</b> of closed testing with 12 or more testers. This is mandatory if your Play developer "
    "account is a personal account created after 13 November 2023.",
    "<b>A few days to a week</b> for Google's review of the production release.",
])
story.append(Spacer(1, 6))
story.append(H2("Blockers: must be fixed before you submit"))
story.append(table([
    ["#", "Problem", "Fix in one line"],
    ["B1", "App targets Android 15 (API 35). Since 31 Aug 2026 new apps must target Android 16 (API 36).",
     "Raise compileSdk/targetSdk to 36, update the Android build tools, test the Android 16 changes."],
    ["B2", "The handwriting library (ML Kit 18.1.0) ships native code that isn't 16 KB page aligned.",
     "Upgrade to ML Kit digital-ink-recognition 19.0.0 (checked: it is aligned)."],
    ["B3", "No release signing set up; the CI only builds a debug APK.",
     "Create an upload key, sign a release App Bundle (.aab), and enrol in Play App Signing."],
    ["B4", "No privacy policy exists.",
     "Write and host one, put the URL in Play Console, and link it inside the app."],
    ["B5", "The Data safety form needs to be filled in accurately (ML Kit diagnostics).",
     "Use the draft answers in section 6."],
    ["B6", "The microphone foreground service needs a Play Console declaration and video.",
     "Record a short video of starting a recording; declare it under App content."],
], [0.06, 0.52, 0.42]))
story.append(Spacer(1, 6))
story.append(H2("High priority: fix before launch"))
story.append(table([
    ["#", "Problem"],
    ["H1", "No backup rules. Android Auto Backup and device-to-device transfer copy all app data, including "
           "the clipboard picture stash."],
    ["H2", "Password key derivation (PBKDF2, 60,000 rounds) is below current guidance (600,000)."],
    ["H3", "Code shrinking (R8) is off, so the app is bigger than it needs to be (16.4 MB bundle)."],
    ["H4", "The release build has never been run on a real device; there is no device test matrix."],
    ["H5", "Android lint reported 4 errors and 69 warnings."],
    ["H6", "Out-of-date libraries: ML Kit and AndroidX."],
], [0.06, 0.94]))
story.append(PageBreak())

# ------------------------------------------------------------------ 2 method
story.append(H1("2. What was checked and how"))
story.append(P("The audit looked at the app the way Google's review systems and a security reviewer would:"))
story += bullets([
    "<b>Source code review</b> of all Kotlin source files, with extra attention to anything that touches user "
    "data: storage, encryption, backup and restore, sharing, recording, dictation and handwriting recognition. "
    "The AI study tools and the Anthropic SDK were reviewed first and have since been removed from the app.",
    "<b>The final (merged) manifest</b> of the built app. This shows every permission and component, "
    "including those added by libraries.",
    "<b>Android lint</b>, Google's static checker: 4 errors and 69 warnings.",
    "<b>A release App Bundle build</b> (<font face='Mono'>bundleRelease</font>). It builds, unsigned, at "
    "16.4 MB (28.6 MB before the AI SDK was removed).",
    "<b>Native library inspection</b> for the 16 KB page-size requirement. The ELF LOAD segment alignment "
    "of <font face='Mono'>libdigitalink.so</font> was read on 64-bit ARM and x86.",
    "<b>The automated test suite</b>: 131 unit tests, all passing.",
    "<b>Google Play policy</b> as published in December 2026: target API level, 16 KB pages, testing "
    "requirements for new accounts, foreground services, Data safety, User Data and developer verification.",
])
story.append(Spacer(1, 4))
story.append(H2("Severity scale"))
story.append(table([
    ["Level", "Meaning"],
    [badge_cell("BLOCKER"), "Play Console will refuse the upload, or review will reject or remove the app."],
    [badge_cell("HIGH"), "Real security, privacy or quality risk. Fix before launch."],
    [badge_cell("MEDIUM"), "Should be fixed soon; unlikely to cause a rejection by itself."],
    [badge_cell("LOW"), "Polish and good practice."],
], [0.18, 0.82]))
story.append(Spacer(1, 8))
story.append(H2("What is already done well"))
story.append(good(
    "These points were checked and are fine as they are:"
    "<br/>• <b>Almost no data leaves the phone.</b> There are no ads, analytics, crash-reporting SDKs, "
    "AI services, accounts or server. There is also no advertising ID: the AD_ID permission is absent from the final manifest."
    "<br/>• <b>Protected and hidden notes are encrypted</b> with AES-256-GCM, using a separate key per note "
    "that is wrapped by a key derived from the password. Files are authenticated, so tampering, truncation "
    "and swapping are detected. Wrong passwords never decrypt anything."
    "<br/>• <b>Backups keep protected notes encrypted.</b> Restore is protected against “zip slip” "
    "path tricks: file names are checked and paths canonicalised."
    "<br/>• <b>Only the launcher screen is exported.</b> The recording service, the focus receiver and "
    "the FileProvider are private. Every PendingIntent is FLAG_IMMUTABLE."
    "<br/>• <b>Network traffic is HTTPS only</b>, because Android blocks plain HTTP by default for this target level."
    "<br/>• <b>Handwriting recognition and recording transcription run on the device.</b>"
    "<br/>• <b>Permissions are asked when needed</b>, not at start-up. The microphone is asked when "
    "you record; notifications when you start a focus timer or reminder."
    "<br/>• <b>The editor sets FLAG_SECURE</b> for protected and hidden notes, so they stay out of "
    "screenshots and the recent-apps preview."
    "<br/>• <b>The web page export escapes all text</b>, so there is no script injection from note titles."

    "<br/>• <b>The app already handles Android 15+ layout changes</b>: edge-to-edge drawing with insets, "
    "and the new back-gesture API (OnBackPressedDispatcher)."))
story.append(PageBreak())

# ------------------------------------------------------------------ 3 blockers
story.append(H1("3. Blockers in detail"))
story += finding(
    "B1", "BLOCKER", "Target API level is too low",
    "<font face='Mono'>targetSdk = 35</font> and <font face='Mono'>compileSdk = 35</font> (Android 15). "
    "The Android Gradle Plugin is 8.7.3.",
    "Since <b>31 August 2026</b>, Google Play requires new apps and app updates to target <b>Android 16 "
    "(API level 36)</b> or higher. Play Console will refuse an upload that targets 35.",
    ["1. Upgrade the Android Gradle Plugin to a version that supports API 36 (Android Studio's AGP "
     "Upgrade Assistant picks the right one), and Gradle with it.",
     "2. Set <font face='Mono'>compileSdk = 36</font> and <font face='Mono'>targetSdk = 36</font>.",
     "3. Test the Android 16 behaviour changes:"
     "<br/>• Apps can no longer opt out of edge-to-edge. InkNotes already handles this."
     "<br/>• Predictive back. InkNotes already uses the right API; test the back gesture in the editor."
     "<br/>• On large screens (600 dp and wider), Android ignores orientation and resizability locks. "
     "Test on a tablet and a foldable."
     "<br/>• Stricter background job (JobScheduler) quotas. Test the focus timer and the daily backup."],
    "Half a day plus testing.", "app/build.gradle.kts, build.gradle.kts")
story += finding(
    "B2", "BLOCKER", "Native code isn't ready for 16 KB memory pages",
    "The only native library in the app is ML Kit's <font face='Mono'>libdigitalink.so</font> (version 18.1.0). "
    "Its memory segments are aligned to 4 KB (0x1000). Google requires 16 KB (0x4000). "
    "We downloaded ML Kit <b>19.0.0</b> and checked it: its libraries are aligned to 16 KB.",
    "Newer phones use 16 KB memory pages. On those phones, a 4 KB-aligned library may fail to load, which "
    "would break handwriting recognition, handwriting search and maths. Google Play requires 16 KB support "
    "for apps targeting Android 15+. Google's current developer page says updates that don't comply "
    "can't be released from <b>1 February 2027</b>. Play Console's App bundle explorer already flags bundles that don't comply.",
    "Change one line: <font face='Mono'>com.google.mlkit:digital-ink-recognition:19.0.0</font>. "
    "Then rebuild, check Play Console's App bundle explorer (it reports 16 KB compliance), and test "
    "handwriting recognition on a real phone.",
    "1 hour.", "app/build.gradle.kts")
story += finding(
    "B3", "BLOCKER", "No release signing and no release build pipeline",
    "There is no <font face='Mono'>signingConfig</font> for release. The CI workflow only builds and "
    "uploads a debug APK. A release bundle does build, but it is unsigned.",
    "Play only accepts a <b>signed Android App Bundle (.aab)</b>. Debug builds are rejected. "
    "If you lose the signing key, you can't update the app, unless Play App Signing is used, "
    "in which case you can reset a lost upload key.",
    ["1. Create an <b>upload key</b> (section 9, step 2), and back it up in two safe places.",
     "2. Keep the keystore and its passwords <b>out of git</b>. Put them in "
     "<font face='Mono'>~/.gradle/gradle.properties</font> or in CI secrets, and read them in the "
     "release signingConfig.",
     "3. Enrol in <b>Play App Signing</b> when you create the first release (it is the default). "
     "Google keeps the real app-signing key, and you only hold the upload key.",
     "4. Optional: add a CI job, run on tags only, that builds <font face='Mono'>bundleRelease</font> "
     "using GitHub Actions secrets."],
    "2 hours.", "app/build.gradle.kts, .github/workflows/android.yml")
story += finding(
    "B4", "BLOCKER", "No privacy policy",
    "The app records audio and stores personal notes, and ML Kit sends diagnostics to Google. There is no "
    "privacy policy, and nothing in the app links to one.",
    "Google Play's User Data policy requires a privacy policy for every app that handles personal or "
    "sensitive data, and InkNotes asks for the microphone. The link must be entered in Play Console "
    "<b>and</b> be available inside the app. The page must be public, not a PDF download, not "
    "geo-blocked, and must name the app and developer.",
    ["1. Write the policy using the outline in section 7.",
     "2. Host it at a stable public URL. Google Sites is free. GitHub Pages also works, but needs a "
     "public repo or a paid plan.",
     "3. Add a “Privacy policy” item to the app's ⋮ menu or an About screen that opens the URL.",
     "4. Paste the URL into Play Console → App content → Privacy policy."],
    "Half a day.")
story += finding(
    "B5", "BLOCKER", "Data safety form",
    "Play requires every app to complete the Data safety form, and the answers must match what the app "
    "and its libraries actually do. InkNotes itself collects nothing. The one thing that leaves the phone "
    "automatically: ML Kit sends device information and the configured handwriting languages to Google for "
    "diagnostics.",
    "If the form doesn't match what the app does, it is a policy violation. It can lead to rejection, "
    "the app being removed, or a warning on the store listing.",
    "Use the answers drafted in section 6. Check ML Kit's current data disclosure page when you fill "
    "in the form, because Google updates it per SDK version.",
    "1 hour.")
story += finding(
    "B6", "BLOCKER", "Foreground service declaration (microphone)",
    "RecordingService is a foreground service of type <font face='Mono'>microphone</font>, so lecture "
    "recording keeps going with the screen off.",
    "For apps targeting Android 14+, Play Console asks you to declare each foreground service type, "
    "explain the user-visible use, and usually give a short video. Without it the release is blocked "
    "at review.",
    "In Play Console → App content → Foreground service permissions:"
    "<br/>• Choose <b>Microphone</b>."
    "<br/>• Describe it as: “Records lectures that the user starts with the record button; recording "
    "continues while the screen is off and stops when the user taps Stop. A notification is shown the "
    "whole time.”"
    "<br/>• Attach a 30–60 second screen recording (an unlisted YouTube link is fine) that shows starting a "
    "recording, turning the screen off and on, the notification, and stopping it.",
    "30 minutes.")
story.append(PageBreak())

# ------------------------------------------------------------------ 4 high
story.append(H1("4. High-priority findings"))
story += finding(
    "H1", "HIGH", "No backup and device-transfer rules",
    "Android Auto Backup (cloud) and device-to-device transfer copy the app's files and preferences. "
    "The temporary decrypted folder <font face='Mono'>cache/plain</font> is safe, because Android never "
    "backs up the cache, but the clipboard picture stash lives in <font face='Mono'>files/clipboard</font> "
    "and is included. A picture copied from a protected note could end up in the backup unencrypted. Cloud backup also stops silently "
    "once app data passes 25 MB, which is easy with PDFs and recordings.",
    "Plain copies of private data can end up in places the user didn't expect. Protected notes are "
    "encrypted, so they stay safe, but their encryption only helps if nothing else leaks.",
    "Add <font face='Mono'>android:dataExtractionRules=\"@xml/data_extraction_rules\"</font> for Android 12+ and "
    "<font face='Mono'>android:fullBackupContent=\"@xml/backup_rules\"</font> for Android 8–11. Exclude:"
    "<br/>• <font face='Mono'>file/clipboard/</font>;"
    "<br/>• <font face='Mono'>file/restore-tmp/</font>."
    "<br/>Decide whether to keep note files in the cloud backup. The app's own daily backup to a file "
    "the user picks is clearer for users, so the recommended setting is to exclude notes from Auto "
    "Backup and keep only settings. Explain the choice in the privacy policy.",
    "2 hours.", "AndroidManifest.xml, res/xml/")
story += finding(
    "H2", "HIGH", "Password stretching is weaker than current guidance",
    "Passwords are turned into keys with PBKDF2-HMAC-SHA256 at <b>60,000 iterations</b> "
    "(<font face='Mono'>Lock.ITERATIONS</font>). The stored verifier lets an attacker who copies the files "
    "test guesses offline at that cost. There is no limit on wrong tries in the app; that matters less, "
    "because offline guessing ignores it.",
    "OWASP's current guidance for PBKDF2-HMAC-SHA256 is <b>600,000 iterations</b>. At 60,000, a GPU can try "
    "short or common passwords quickly. Encryption is only as strong as the password plus the stretching.",
    ["1. Raise new locks to about 600,000 iterations. Time it on a low-end phone and aim for about "
     "0.5–1 second.",
     "2. Re-wrap older locks the next time the user unlocks them. The format already stores the iteration "
     "count, and the app already upgrades old locks on unlock, so the same path can do this.",
     "3. Show a password-strength hint when a password is created, and add a short delay after "
     "repeated wrong attempts."],
    "Half a day.", "model/Library.kt (Lock), ui/PasswordDialogs.kt")
story += finding(
    "H3", "HIGH", "Code shrinking (R8) is turned off",
    "<font face='Mono'>isMinifyEnabled = false</font> for release. The unsigned release bundle is 16.4 MB, "
    "down from 28.6 MB now that the Anthropic SDK is gone. Most of what is left is ML Kit's native code for "
    "4 CPU types.",
    "A smaller download means more installs and fewer uninstalls on low-storage phones. R8 also removes "
    "unused code, which shrinks what an attacker can reverse-engineer. The App Bundle already gives each "
    "phone only its own CPU's native code.",
    "Turn on <font face='Mono'>isMinifyEnabled = true</font> and "
    "<font face='Mono'>isShrinkResources = true</font>, then test the <b>release</b> build: handwriting "
    "recognition, backup and restore, and encrypted notes. With the AI SDK gone, few or no extra keep rules "
    "should be needed. If it gets complicated, shipping without R8 is allowed; this is optimisation, not a rule.",
    "Half a day plus testing.", "app/build.gradle.kts, app/proguard-rules.pro")
story += finding(
    "H4", "HIGH", "Release build not tested on real devices",
    "All testing so far has used unit tests, Robolectric and debug builds. The release build has never "
    "been installed on a phone.",
    "Play's pre-launch report and Android vitals judge the app on crashes and ANRs (“app not "
    "responding”). Play lowers the visibility of apps above about <b>1.09% user-perceived crash rate</b> "
    "or <b>0.47% ANR rate</b>. A crash in the first week hurts ratings, and that is hard to undo.",
    "Test the signed release build on at least:"
    "<br/>• Android 8 or 9 (minSdk 26);"
    "<br/>• Android 12, 14 and 16;"
    "<br/>• one tablet with a stylus;"
    "<br/>• one low-memory phone;"
    "<br/>• the Android Studio emulator with 16 KB pages."
    "<br/>Cover: create, edit and draw; import a PDF; record and transcribe; handwriting recognition; "
    "lock, encrypt, change and remove passwords; hidden shelf; backup and restore; flashcard review; the "
    "focus timer across a reboot. Also read the Play <b>pre-launch report</b> after your first "
    "internal-testing upload.",
    "1–2 days.")
story += finding(
    "H5", "HIGH", "Lint errors",
    "Lint found <b>4 errors</b>:"
    "<br/>• 2 × MissingPermission in <font face='Mono'>FocusTimer.kt:186, 211</font>: "
    "<font face='Mono'>notify()</font> without a permission check. It is wrapped in runCatching, so it "
    "can't crash."
    "<br/>• 2 × WrongConstant in <font face='Mono'>NoteRenderer.kt:699</font> and "
    "<font face='Mono'>RichEditText.kt:99</font>: the old <font face='Mono'>Layout.BREAK_STRATEGY_SIMPLE</font> "
    "has the same value as the new one, so it is harmless."
    "<br/>Lint also gave <b>69 warnings</b>. The main ones are 31 DrawAllocation (objects created "
    "while drawing), 9 outdated dependencies, 5 hard-coded strings, 5 missing plurals and 1 missing "
    "monochrome (themed) icon.",
    "These errors don't stop a release build. But some lint errors are “fatal” for release, and new lint "
    "versions upgrade checks. Allocations in <font face='Mono'>onDraw</font> cause stutter while drawing, "
    "which is the app's core experience.",
    "Add explicit <font face='Mono'>checkSelfPermission</font> before both <font face='Mono'>notify()</font> "
    "calls. Use <font face='Mono'>LineBreaker.BREAK_STRATEGY_SIMPLE</font>. Move Paint, Path and Rect "
    "allocations out of the drawing methods. Add a monochrome layer to the adaptive icon.",
    "Half a day.")
story += finding(
    "H6", "HIGH", "Outdated libraries",
    "ML Kit digital ink is 18.1.0 (latest is 19.0.0; see B2). Lint lists 9 outdated AndroidX and Material "
    "libraries.",
    "Updates bring security fixes and compatibility with new Android versions.",
    "Update the libraries, rebuild and re-test.",
    "2 hours.")
story.append(PageBreak())

# ------------------------------------------------------------------ medium / low
story.append(H1("5. Medium and low findings"))
story += finding(
    "M1", "MEDIUM", "Hidden shelf can appear in screenshots and the recent-apps view",
    "FLAG_SECURE is set only in the editor. When the hidden shelf is open on the home screen, its titles "
    "and covers show in the recent-apps preview and can be screenshotted.",
    "Hidden means hidden. A preview in the app switcher is a common way such content leaks.",
    "Set FLAG_SECURE on MainActivity while the hidden shelf is shown, and clear it when the user leaves it.",
    "1 hour.", "ui/MainActivity.kt")
story += finding(
    "M2", "MEDIUM", "Dictation may use an online speech service",
    "Dictation uses the phone's standard SpeechRecognizer. On most phones that is Google's speech service, "
    "which may send audio to Google's servers. Transcribing a recording, by contrast, is forced to "
    "on-device.",
    "Users of an encrypted notes app may assume dictation is private too. The privacy policy should say so.",
    "Mention it in the privacy policy and the manual. On Android 13+, add "
    "<font face='Mono'>EXTRA_PREFER_OFFLINE</font>, or use the on-device recognizer when available, with "
    "a fallback.",
    "1–2 hours.", "ui/Dictation.kt")
story += finding(
    "M3", "MEDIUM", "Describe the encryption accurately in the store listing",
    "Titles, dates and author names aren't encrypted. A recording is plain until it stops. Short-lived "
    "decrypted temporary files are used for PDFs and audio. A copied picture is plain until the app locks.",
    "Play's policies on misleading claims and user data apply to store listings. “Everything is "
    "encrypted” would be inaccurate.",
    "In the listing, say: “Notebooks and notes you protect with a password are encrypted on your device "
    "with AES-256.” Don't claim “military-grade” or “everything encrypted”.",
    "Writing only.")
story += finding(
    "M4", "MEDIUM", "Exact alarms for the focus timer",
    "The app declares SCHEDULE_EXACT_ALARM and falls back to an inexact alarm when the permission isn't "
    "granted. On Android 14+ it isn't granted by default to newly installed apps.",
    "This is allowed. Don't add USE_EXACT_ALARM: Play restricts it to alarm-clock and calendar apps. "
    "The current fallback means a focus session may ring a little late.",
    "Optional: when the timer starts and exact alarms aren't allowed, offer a one-time “Allow exact "
    "timing” button that opens the system's alarm permission screen "
    "(<font face='Mono'>ACTION_REQUEST_SCHEDULE_EXACT_ALARM</font>).",
    "1 hour.", "focus/FocusTimer.kt")
story += finding(
    "M5", "MEDIUM", "Target audience and children",
    "The app suits students, and some of them may be under 13.",
    "If you pick an under-13 age group in Play Console, the <b>Families policy</b> applies. It brings extra "
    "rules on SDKs (only Families-certified ones), ads and disclosures, and a stricter review.",
    "Set the target audience to <b>13+</b> unless you deliberately want to join the Families programme. "
    "Don't use child-directed store art.",
    "Form only.")
story += finding(
    "L1", "LOW", "App name and trademark check",
    "The name “InkNotes” is generic and may already be used on Play or trademarked.",
    "Play's impersonation and intellectual property policies apply to names. A clash can lead to removal "
    "or a forced rename after launch.",
    "Search Play and a trademark database (for example WIPO's Global Brand Database) before you commit "
    "to the name. If it is taken, add a distinctive word, such as “InkNotes: Study Notebook”. "
    "The app title can be up to 30 characters.",
    "30 minutes.")
story += finding(
    "L2", "LOW", "Accessibility",
    "Lint flags a custom touch view without accessibility handling, 4 hard-coded strings and 5 strings "
    "that should be plurals. The canvas is naturally hard for screen readers.",
    "Accessibility isn't a Play blocker, but it affects reviews, tablet featuring and some markets' laws.",
    "Add content descriptions for icon buttons, use plurals and string resources, and test the main "
    "flows with TalkBack.",
    "Half a day.")
story += finding(
    "L3", "LOW", "Encryption export rules",
    "The app uses standard AES encryption to protect user data.",
    "Apps that use encryption are in principle covered by export regulations, such as the US EAR. "
    "Standard encryption used for data protection in a mass-market app is generally exempt. Play "
    "Console doesn't ask a separate question about this, but you are responsible for compliance.",
    "No action is normally needed for a free consumer app that only uses the platform's standard crypto. "
    "If you are a company or distribute to restricted countries, check with an adviser.",
    "None.")
story += finding(
    "L4", "LOW", "Explicitly declare INTERNET",
    "INTERNET used to reach the final manifest only through libraries.",
    "It worked, but it was fragile if a library changed, and less clear to reviewers.",
    "<b>Done.</b> The app's own manifest now declares INTERNET, which is needed to download the "
    "handwriting model.",
    "None.")
story.append(PageBreak())

# ------------------------------------------------------------------ permissions & data
story.append(H1("6. Permissions and Data safety (draft answers)"))
story.append(H2("Permissions in the final app"))
story.append(table([
    ["Permission", "Why InkNotes needs it", "Play requirement"],
    ["RECORD_AUDIO", "Lecture recording linked to ink; dictation.", "Runtime prompt (done). Privacy policy must mention audio."],
    ["FOREGROUND_SERVICE, FOREGROUND_SERVICE_MICROPHONE", "Recording continues with the screen off.", "Foreground service declaration and video (B6)."],
    ["POST_NOTIFICATIONS", "Recording, focus timer and review reminders.", "Runtime prompt on Android 13+ (done)."],
    ["SCHEDULE_EXACT_ALARM", "Focus timer rings on time.", "No declaration; user-granted on Android 14+ (M4)."],
    ["RECEIVE_BOOT_COMPLETED", "Restore the focus timer and reminders after a restart.", "None."],
    ["INTERNET, ACCESS_NETWORK_STATE", "Handwriting model download (ML Kit).", "None."],
    ["WAKE_LOCK", "Added by WorkManager (daily backup).", "None."],
], [0.3, 0.38, 0.32]))
story.append(Spacer(1, 4))
story.append(P("There is no location, contacts, camera, storage, phone, SMS, accessibility service, "
               "QUERY_ALL_PACKAGES or advertising ID permission. That is excellent and keeps the review simple. "
               "The app reads files through the system picker, which needs no permission."))
story.append(H2("Where data goes"))
story.append(table([
    ["Data", "Leaves the phone?", "Where to / when"],
    ["Notes, ink, pictures, PDFs, recordings, flashcards", "No", "Stored privately in the app; protected notes are encrypted."],
    ["Device model, OS version, handwriting languages", "Yes, automatically", "Google, via ML Kit (diagnostics). Models are also downloaded from Google."],
    ["Dictation audio", "Possibly", "The phone's speech service, often Google (M2). The app itself doesn't send it."],
    ["Backups", "Only where the user chooses", "A file the user picks (for example in Google Drive); protected notes stay encrypted. Also Android Auto Backup (H2)."],
    ["Shared exports", "Only when the user shares", "Whatever app the user picks in the share sheet."],
], [0.3, 0.25, 0.45]))
story.append(H2("Data safety form: suggested answers"))
story.append(P("In Play Console go to App content → Data safety. “Collected” means the app sends the data "
               "off the device, even to another company's service (here, Google ML Kit)."))
story.append(table([
    ["Question / data type", "Suggested answer"],
    ["Does your app collect or share any of the required user data types?", "Yes."],
    ["Is all collected data encrypted in transit?", "Yes (HTTPS)."],
    ["Do you provide a way for users to request deletion?", "No server data is kept by you. Answer per the form's options, "
     "and explain in the privacy policy that data is on the device and how to delete it."],
    ["App activity, photos, files and docs (notes, pictures, PDFs)", "Not collected: they never leave the phone, "
     "except when the user shares or backs them up to a place they choose."],
    ["App info and performance → Diagnostics (ML Kit)", "Collected · Not shared · Required (automatic) · Purpose: Analytics. Confirm against Google's “ML Kit Android data disclosure” page."],
    ["Audio → Voice or sound recordings", "Not collected by InkNotes: recordings and transcription stay on the device. Re-check if you ever use a cloud recogniser."],
    ["Personal info, location, contacts, financial, health, messages, device IDs", "Not collected."],
    ["Independent security review", "No (optional)."],
], [0.42, 0.58]))
story.append(PageBreak())

# ------------------------------------------------------------------ privacy policy
story.append(H1("7. Privacy policy: what it must say"))
story.append(P("Keep it short and plain, and make it accurate. A suggested outline:"))
story += steps([
    "<b>Who we are.</b> The app name, the developer name as shown on Play, and a contact email.",
    "<b>What the app stores.</b> Notes, handwriting, pictures, PDFs, recordings and settings. All are stored "
    "on the device only; the developer runs no server and has no account system.",
    "<b>Encryption.</b> Password-protected and hidden notes are encrypted with AES-256-GCM. Say what isn't "
    "encrypted (titles, dates, author names), and that a forgotten password can't be recovered.",
    "<b>Handwriting recognition.</b> Recognition runs on the device with Google ML Kit. ML Kit downloads "
    "language models and sends limited diagnostics, such as device model, OS version and configured "
    "languages, to Google. Link Google's privacy policy.",
    "<b>Microphone.</b> It is used only while the user records or dictates. Recordings stay on the device. "
    "Dictation uses the phone's speech recognition service, which may process audio online.",
    "<b>Backups.</b> Backups go to a location the user chooses, and protected notes stay encrypted. Describe "
    "Android's own backup as configured under H2.",
    "<b>Sharing.</b> Data is never sold, and there are no ads or analytics.",
    "<b>Children.</b> The app isn't directed at children under 13.",
    "<b>Deleting data.</b> Delete notes in the app, clear the app's storage, or uninstall.",
    "<b>Changes</b> to the policy and the date it takes effect.",
])
story.append(Spacer(1, 4))
story.append(note("If you have users in the EU, UK or California, a policy that is honest about "
                  "“local only, with diagnostics by Google ML Kit” "
                  "covers most of what GDPR and CCPA notices need for an app like this. Because you hold "
                  "no user data, there are no access or deletion requests for you to process. This is not legal advice."))

# ------------------------------------------------------------------ store listing
story.append(H1("8. Store listing: what to prepare"))
story.append(table([
    ["Asset", "Requirement", "Tip for InkNotes"],
    ["App name", "Up to 30 characters", "“InkNotes: Handwriting & Study” (after the L1 check)."],
    ["Short description", "Up to 80 characters", "“Handwrite, type, record lectures and study smarter, with private encrypted notebooks.”"],
    ["Full description", "Up to 4,000 characters", "Features in short groups. Lead with what is special: handwriting, recordings linked to ink, and private encrypted notebooks."],
    ["App icon", "512 × 512 PNG, 32-bit, up to 1 MB", "Export from the adaptive icon. No badges or text like “free”."],
    ["Feature graphic", "1024 × 500 JPEG or 24-bit PNG", "The bookshelf with a pen-written page in front."],
    ["Phone screenshots", "2–8; 320–3840 px per side; aspect ratio no more than 2:1", "Bookshelf, handwriting, PDF annotation, recording with transcript, focus timer, encrypted notebook."],
    ["Tablet screenshots", "7\" and 10\" sets (needed for tablet featuring)", "Important: stylus users are on tablets."],
    ["Category and tags", "Choose one category", "Productivity (or Education)."],
    ["Contact details", "Email required; website optional", "Use a dedicated support address, not a personal one."],
], [0.2, 0.33, 0.47]))
story.append(Spacer(1, 4))
story.append(P("Avoid in the listing: words like “best” or “#1”, other apps' names or logos, AI claims "
               "(the app has no AI features now), and claims you can't show, such as “everything encrypted”.", "small"))
story.append(PageBreak())

# ------------------------------------------------------------------ 9 publishing steps
story.append(H1("9. Step-by-step: publishing on Google Play"))
story.append(H2("Step 1 · Create the Google Play developer account"))
story += steps([
    "Go to <b>play.google.com/console</b> and sign in with the Google account that will own the app. "
    "Use a dedicated account, not your everyday one.",
    "Choose the account type:"
    "<br/>• <b>Personal</b>: for an individual."
    "<br/>• <b>Organization</b>: for a company. It needs a D-U-N-S number, which is free but can take "
    "a few weeks. New organization accounts don't have the 12-tester rule (step 7)."
    "<br/>You can't change the type later.",
    "Pay the one-time <b>US$25</b> registration fee.",
    "Complete <b>identity verification</b>: legal name, address and a government ID, plus email and phone "
    "verification. You may also be asked to verify that you have an Android device through the Play "
    "Console app. This also covers Google's new <b>Android developer verification</b>, which starts in "
    "some countries from 30 September 2026 and goes worldwide in 2027. Play apps of verified developers "
    "are registered automatically.",
    "Choose your <b>public developer name</b> carefully: it is shown on the store and must not imitate "
    "another brand.",
])
story.append(H2("Step 2 · Create the upload key (once, keep it safe)"))
story.append(code([
    "keytool -genkeypair -v -keystore inknotes-upload.jks -alias upload \\",
    "        -keyalg RSA -keysize 4096 -validity 10000",
]))
story.append(Spacer(1, 3))
story.append(P("Store <font face='Mono'>inknotes-upload.jks</font> and its passwords in a password manager, "
               "and keep an offline copy. <b>Never commit it to git.</b> Then point Gradle at it from "
               "<font face='Mono'>~/.gradle/gradle.properties</font>:"))
story.append(code([
    "INKNOTES_STORE_FILE=/path/to/inknotes-upload.jks",
    "INKNOTES_STORE_PASSWORD=********",
    "INKNOTES_KEY_ALIAS=upload",
    "INKNOTES_KEY_PASSWORD=********",
]))
story.append(Spacer(1, 3))
story.append(P("In <font face='Mono'>app/build.gradle.kts</font>, add a release signingConfig that reads "
               "those four properties, and set <font face='Mono'>signingConfig</font> on the release build type."))
story.append(H2("Step 3 · Fix the blockers and build the release"))
story += steps([
    "Fix B1–B6 and H1–H6 (section 10 has the order).",
    "Raise <font face='Mono'>versionCode</font> for every upload (1, 2, 3, …). Play rejects a number it has "
    "already seen. <font face='Mono'>versionName</font> is what users see, for example 1.0.0.",
    "Build: <font face='Mono'>./gradlew bundleRelease</font>. The result is "
    "<font face='Mono'>app/build/outputs/bundle/release/app-release.aab</font>.",
    "Test the exact bundle on a phone with Google's bundletool:"
    "<br/><font face='Mono'>bundletool build-apks --bundle=app-release.aab --output=inknotes.apks "
    "--ks=inknotes-upload.jks --ks-key-alias=upload</font>"
    "<br/>then <font face='Mono'>bundletool install-apks --apks=inknotes.apks</font>.",
    "Run the device test plan from H5.",
])
story.append(H2("Step 4 · Create the app in Play Console"))
story += steps([
    "Click <b>Create app</b>. Enter the app name and default language, choose <b>App</b> and <b>Free</b>. "
    "A free app can never be changed to paid. You can still add in-app purchases later.",
    "Accept the declarations: Developer Program Policies and US export laws.",
    "On the <b>Dashboard</b>, follow the “Set up your app” checklist. Steps 5 and 6 below cover every item.",
])
story.append(H2("Step 5 · App content (Policy and programs → App content)"))
story.append(table([
    ["Section", "What to answer for InkNotes"],
    ["Privacy policy", "The URL from B4."],
    ["App access", "“All functionality is available without special access.” There is no login."],
    ["Ads", "No, the app doesn't contain ads."],
    ["Content rating", "Fill in the IARC questionnaire. Category: Reference, News or Educational (or "
     "Utility/Productivity). No violence, sexual content, gambling or drugs. Users can't interact or share "
     "content with each other inside the app. No AI-generated content. The expected rating is Everyone or "
     "PEGI 3."],
    ["Target audience and content", "13+ (or older); not appealing to children (M5)."],
    ["News app", "No."],
    ["Data safety", "Section 6 answers."],
    ["Government app / Financial features / Health", "No / None / None."],
    ["Advertising ID", "No: the app doesn't use the advertising ID."],
    ["Foreground service permissions", "Microphone, with description and video (B6)."],
], [0.28, 0.72]))
story.append(H2("Step 6 · Store listing (Grow users → Store presence → Main store listing)"))
story += steps([
    "Enter the name, short and full description (section 8).",
    "Upload the icon, feature graphic and screenshots: phone, plus 7\" and 10\" tablet.",
    "Set the category (Productivity) and contact email. Add a website if you have one; the privacy "
    "policy page can live there.",
    "Optional: translate the listing for your main markets.",
])
story.append(H2("Step 7 · Testing tracks"))
story += steps([
    "<b>Internal testing</b> (Test and release → Testing → Internal testing): create a release, upload the "
    ".aab, add up to 100 testers by email, and roll out. It is usually available within minutes. "
    "Use it to confirm the Play-signed build installs and works, and read the <b>pre-launch report</b>.",
    "<b>Closed testing</b>: if your account is a <b>personal account created after 13 November 2023</b>, "
    "you must run a closed test with <b>at least 12 testers who stay opted in for 14 days in a row</b> "
    "before you can apply for production. Tips:"
    "<br/>• Recruit 15–20 people, so a drop-out doesn't reset the clock."
    "<br/>• Ask them to actually use the app over the two weeks."
    "<br/>• Collect feedback and ship at least one improvement during the test.",
    "After 14 days, <b>Apply for production</b> from the Dashboard. You answer questions about the test: "
    "how you recruited testers, what feedback you got and what you changed. Google replies in about 7 days.",
])
story.append(H2("Step 8 · Production release"))
story += steps([
    "Test and release → Production → <b>Countries/regions</b>: choose where to publish.",
    "Create a new release, add the .aab from your tested track (or promote it), and write release notes.",
    "Use a <b>staged rollout</b>, for example 10–20% first. Watch crashes for 2–3 days, then go to 100%.",
    "Send for review. A first review often takes several days; allow up to about 7. Approval and policy "
    "emails go to the account's email address.",
])
story.append(H2("Step 9 · After launch"))
story += bullets([
    "Check <b>Android vitals</b> weekly (crash and ANR rates), and reply to reviews.",
    "<b>Every year</b> Google raises the minimum target API level, normally by 31 August. Plan an update each summer.",
    "Update the <b>Data safety form and privacy policy</b> before shipping any feature that changes what data "
    "leaves the phone.",
    "Keep the upload key safe. If it is lost, request an upload key reset in Play Console. Play App Signing makes that possible.",
    "Read Google's policy emails. They usually give 30+ days to fix an issue, and ignoring them can lead "
    "to the app being removed.",
])
story.append(PageBreak())

# ------------------------------------------------------------------ 10 plan
story.append(H1("10. Recommended order of work"))
story.append(table([
    ["Order", "Work", "Covers", "Estimate"],
    ["1", "Upgrade build tools, target API 36, ML Kit 19.0.0, other libraries", "B1, B2, H6", "1 day"],
    ["2", "Backup and device-transfer rules", "H1", "2 hours"],
    ["3", "Raise PBKDF2 to about 600k with upgrade on unlock; FLAG_SECURE on the hidden shelf", "H2, M1", "Half a day"],
    ["4", "In-app privacy policy link", "B4", "1 hour"],
    ["5", "Fix lint errors and the worst drawing allocations", "H5", "Half a day"],
    ["6", "Release signing, R8, release CI job", "B3, H3", "Half a day"],
    ["7", "Device test matrix on the signed release bundle", "H4", "1–2 days"],
    ["8", "Write and host the privacy policy; prepare store assets", "B4, section 8", "1 day"],
    ["9", "Play Console: account, app, App content, Data safety, FGS video", "B5, B6, M5", "Half a day"],
    ["10", "Internal test → closed test (12+ testers, 14 days) → production", "Step 7–8", "2–3 weeks"],
], [0.08, 0.55, 0.2, 0.17]))
story.append(Spacer(1, 6))
story.append(note("Steps 1–6 are code changes I can make in this repository if you want, followed by the "
                  "usual tests and CI build. Steps 7–10 need you: a real phone, your Google account, "
                  "your ID and your testers.", "What I can do for you"))

# ------------------------------------------------------------------ 11 checklist
story.append(H1("11. Final pre-submission checklist"))
story += checks([
    "targetSdk and compileSdk are 36; the app was tested on Android 16.",
    "ML Kit is 19.0.0 or later; App bundle explorer shows the bundle as 16 KB compatible.",
    "versionCode was raised; the release .aab is signed with the upload key; Play App Signing is on.",
    "R8 is on (or knowingly off), and the release build was tested.",
    "Backup rules exclude the clipboard stash.",
    "PBKDF2 has about 600k iterations; FLAG_SECURE covers the hidden shelf.",
    "Lint shows no errors.",
    "The privacy policy is live, linked in Play Console and inside the app, and matches the Data safety answers.",
    "The Data safety form is filled in, including ML Kit (diagnostics).",
    "The foreground service (microphone) declaration and video are submitted.",
    "Content rating, target audience (13+), ads (no), advertising ID (no) and app access notes are done.",
    "Store listing is ready: name, descriptions, icon, feature graphic, phone and tablet screenshots, "
    "accurate encryption wording.",
    "Internal test passed; the pre-launch report was reviewed.",
    "Closed test ran with 12+ testers for 14 continuous days (personal accounts after 13 Nov 2023).",
    "Production uses a staged rollout; Android vitals are being monitored.",
])

# ------------------------------------------------------------------ sources
story.append(H1("12. Sources"))
story.append(P("Official pages checked for this report in December 2026. Check them again before you submit, "
               "because deadlines and forms change.", "small"))
src = [
    ("Target API level requirements for Google Play apps", "https://support.google.com/googleplay/android-developer/answer/11926878"),
    ("Meet Google Play's target API level requirement", "https://developer.android.com/google/play/requirements/target-sdk"),
    ("Support 16 KB page sizes", "https://developer.android.com/guide/practices/page-sizes"),
    ("App testing requirements for new personal developer accounts", "https://support.google.com/googleplay/android-developer/answer/14151465"),
    ("Foreground service and full-screen intent requirements", "https://support.google.com/googleplay/android-developer/answer/13392821"),
    ("Declare foreground services and request permissions", "https://developer.android.com/develop/background-work/services/fgs/declare"),
    ("ML Kit Android data disclosure", "https://developers.google.com/ml-kit/android-data-disclosure"),
    ("Understanding Android developer verification", "https://support.google.com/android-developer-console/answer/16561738"),
    ("Android developer verification rolling out to all developers (blog, March 2026)", "https://android-developers.googleblog.com/2026/03/android-developer-verification-rolling-out-to-all-developers.html"),
    ("Data safety section in Play Console", "https://support.google.com/googleplay/android-developer/answer/10787469"),
    ("User Data policy (privacy policy requirements)", "https://support.google.com/googleplay/android-developer/answer/10144311"),
    ("Back up user data with Auto Backup", "https://developer.android.com/identity/data/autobackup"),
    ("OWASP Password Storage Cheat Sheet (PBKDF2 iterations)", "https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html"),
]
story.append(table([["Page", "URL"]] + [[t, '<link href="%s"><font color="#1F5FA8">%s</font></link>' % (u, u)] for t, u in src],
                   [0.42, 0.58]))
story.append(Spacer(1, 6))
story.append(P("Measured on this codebase: lint 4 errors and 69 warnings; unsigned release bundle 16.4 MB "
               "(28.6 MB with the AI SDK); "
               "<font face='Mono'>libdigitalink.so</font> 18.1.0 LOAD alignment 0x1000 (4 KB), and 19.0.0 "
               "alignment 0x4000 (16 KB); 131 unit tests passing after the AI removal.", "small"))


def build(path):
    Doc(path).multiBuild(story)


if __name__ == "__main__":
    build(sys.argv[1] if len(sys.argv) > 1 else "docs/InkNotes_PlayStore_Readiness_Report.pdf")
