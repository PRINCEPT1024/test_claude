"""Writes the InkNotes privacy policy in two forms from one text:

- docs/privacy_policy.html: a standalone page to publish (Google Sites, GitHub Pages, your own
  site). Fill in DEVELOPER and CONTACT below first. Put its address in Play Console and in
  app/src/main/res/values/strings.xml (privacy_policy_url).
- app/src/main/res/values/privacy.xml: the same text, shown in the app (Home ⋮ → Privacy policy).

Run from the repository root:  python3 docs/make_privacy_policy.py
"""
import html
import pathlib

EFFECTIVE = "27 December 2026"
# The name shown as the developer on Google Play, and a support email. The in-app copy points to
# the store listing instead, so it never shows these placeholders.
DEVELOPER = "[Developer name as shown on Google Play]"
CONTACT = "[support email address]"

GOOGLE_PRIVACY = "https://policies.google.com/privacy"
MLKIT_DISCLOSURE = "https://developers.google.com/ml-kit/android-data-disclosure"

# (heading, [paragraphs or ("ul", [items])])
SECTIONS = [
    ("In short", [
        "InkNotes keeps your notes on your phone. There is no account, no advertising and no analytics, "
        "and the developer runs no server: your notes, recordings and pictures are never sent to the developer.",
    ]),
    ("What the app stores", [
        "Your notebooks and notes (typed text, handwriting, pictures, imported PDFs and pictures, audio "
        "recordings and their transcripts, flashcards) and your settings. They are kept in the app’s private "
        "storage on your device, which other apps can’t read.",
    ]),
    ("Passwords and encryption", [
        ("ul", [
            "Notebooks, notes and the hidden shelf can have a password. Their notes are encrypted on your device "
            "with AES-256-GCM, using a key that only your password can unlock. Passwords themselves are never stored.",
            "Titles, dates and author names are not encrypted, so the bookshelf can show them.",
            "A forgotten password can’t be recovered by anyone, including the developer.",
            "If you turn on fingerprint or face unlock, the key of that password is sealed by a key kept in your "
            "phone’s secure hardware (Android Keystore), usable only right after your fingerprint or face is "
            "checked by Android. The app never sees your fingerprint or face, and this sealed key is never backed "
            "up or sent anywhere. Turning the option off deletes it.",
        ]),
    ]),
    ("Microphone", [
        ("ul", [
            "The microphone is used only while you record a note or dictate text, and only after you allow it.",
            "Recordings are saved on your device. Turning a recording into text uses Android’s on-device "
            "speech recognition, so the audio doesn’t leave the phone.",
            "Dictation uses your phone’s speech recognition service (usually Google’s), which may process "
            "your voice online under that provider’s privacy policy.",
        ]),
    ]),
    ("Handwriting recognition (Google ML Kit)", [
        "Handwriting is read on your device by Google ML Kit. The app downloads the recognition model for your "
        "language from Google, and ML Kit sends Google limited technical information to keep it working: device "
        "model, Android version, the handwriting languages in use and performance figures. It does not send your "
        "handwriting or notes. See Google’s privacy policy (" + GOOGLE_PRIVACY + ") and ML Kit’s data "
        "disclosure (" + MLKIT_DISCLOSURE + ").",
    ]),
    ("Words in pictures and PDFs (Google ML Kit)", [
        "So that search can find words printed or written in your pictures and imported PDFs, the app reads "
        "them on your device with ML Kit text recognition, provided by Google Play services, which downloads "
        "its model. The pictures and pages are not sent anywhere; the words found stay in the note’s folder. "
        "Password-protected and hidden notes are not read. ML Kit’s data disclosure above applies.",
    ]),
    ("Backups", [
        ("ul", [
            "Backups you make in the app are saved where you choose, for example in your Google Drive. "
            "Password-protected and hidden notes stay encrypted in them.",
            "Android’s own backup and phone-to-phone transfer may include your notes and settings. Google "
            "encrypts that backup with your screen lock, and protected notes stay encrypted. You can turn it "
            "off in Android’s settings.",
        ]),
    ]),
    ("Sharing", [
        "Notes leave the app only when you share or export them, and only to the app or place you pick. What "
        "other apps share into InkNotes is saved as a note on your device. Links between notes stay inside the "
        "app; a link to a protected or hidden note never copies its words into another note. Your data is never "
        "sold or shared for advertising.",
    ]),
    ("Children", [
        "InkNotes is not directed at children under 13.",
    ]),
    ("Deleting your data", [
        "Delete notes and notebooks in the app: they wait in Recently deleted for 30 days (still encrypted if "
        "they were protected) and are then removed for good, or straight away if you delete them there. "
        "Uninstalling InkNotes, or clearing its storage in Android’s "
        "settings, removes everything it stored on the device. Backup files you saved elsewhere stay until "
        "you delete them.",
    ]),
    ("Changes", [
        "If this policy changes, the new version is shown in the app and on the published page, with a new "
        "effective date.",
    ]),
]


def para_html(p, inline=False):
    if isinstance(p, tuple):
        return "<ul>" + "".join("<li>%s</li>" % linkify(html.escape(i)) for i in p[1]) + "</ul>"
    return "<p>%s</p>" % linkify(html.escape(p))


def linkify(s):
    for url in (GOOGLE_PRIVACY, MLKIT_DISCLOSURE):
        s = s.replace(url, '<a href="%s">%s</a>' % (url, url))
    return s


def page():
    body = "".join("<h2>%s</h2>%s" % (html.escape(h), "".join(para_html(p) for p in ps)) for h, ps in SECTIONS)
    contact = ("<h2>Contact</h2><p>%s. Questions about this policy: %s.</p>"
               % (html.escape(DEVELOPER), html.escape(CONTACT)))
    return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>InkNotes privacy policy</title>
<style>
  body { font: 16px/1.6 system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; color: #1f2430;
         background: #fff; max-width: 720px; margin: 0 auto; padding: 24px 16px 48px; }
  h1 { font-size: 1.8em; margin-bottom: 0; }
  h2 { font-size: 1.15em; margin-top: 1.8em; }
  .date { color: #5b6170; margin-top: 4px; }
  a { color: #1f5fa8; word-break: break-word; }
  @media (prefers-color-scheme: dark) { body { background: #15171c; color: #e6e8ee; } a { color: #8ab4f8; } .date { color: #a0a6b4; } }
</style>
</head>
<body>
<h1>InkNotes privacy policy</h1>
<p class="date">Effective %s</p>
%s
%s
</body>
</html>
""" % (EFFECTIVE, body, contact)


def resource():
    body = "<p><i>Effective %s</i></p>" % EFFECTIVE
    for h, ps in SECTIONS:
        body += "<p><b>%s</b></p>" % html.escape(h)
        for p in ps:
            if isinstance(p, tuple):
                # TextView's HTML has no list spacing control; bullets as separate lines read well.
                body += "".join("<p>• %s</p>" % linkify(html.escape(i)) for i in p[1])
            else:
                body += para_html(p)
    body += "<p><b>Contact</b></p><p>Use the developer email on the InkNotes page in Google Play.</p>"
    assert "]]>" not in body
    return """<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by docs/make_privacy_policy.py; edit the text there, not here. -->
<resources>
    <string name="privacy_policy_text" formatted="false"><![CDATA[%s]]></string>
</resources>
""" % body


if __name__ == "__main__":
    root = pathlib.Path(__file__).resolve().parent.parent
    (root / "docs" / "privacy_policy.html").write_text(page(), encoding="utf-8")
    (root / "app" / "src" / "main" / "res" / "values" / "privacy.xml").write_text(resource(), encoding="utf-8")
    print("wrote docs/privacy_policy.html and app/src/main/res/values/privacy.xml")
