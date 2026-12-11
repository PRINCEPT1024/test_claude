package com.inknotes.app.model

/**
 * Text rules for typing on a hardware keyboard (the on-screen keyboard does these itself):
 * where words end, capitalising sentences, and keeping the case of a corrected word.
 */
object AutoText {

    /** Characters that end a word, which is when it gets spell-checked. */
    fun isBoundary(c: Char): Boolean = c == ' ' || c == '\n' || c in ".,;:!?)\""

    private fun isWordChar(c: Char) = c.isLetter() || c == '\''

    /**
     * Start of the word that ends at [end] (exclusive), or -1 when there's no plain word there
     * (nothing, or letters glued to digits / symbols like "abc123" or "x@y").
     */
    fun wordStart(t: CharSequence, end: Int): Int {
        if (end <= 0 || end > t.length) return -1
        var i = end
        while (i > 0 && isWordChar(t[i - 1])) i--
        // No leading apostrophes ('quoted).
        while (i < end && t[i] == '\'') i++
        if (i >= end) return -1
        if (i > 0 && (t[i - 1].isLetterOrDigit() || t[i - 1] in "@#_/\\-")) return -1
        return i
    }

    /** [suggestion] written the way [typed] was: "Teh" -> "The", "TEH" -> "THE". */
    fun matchCase(typed: String, suggestion: String): String {
        if (typed.isEmpty() || suggestion.isEmpty()) return suggestion
        val letters = typed.filter { it.isLetter() }
        if (letters.length > 1 && letters.all { it.isUpperCase() }) return suggestion.uppercase()
        if (typed[0].isUpperCase()) return suggestion.replaceFirstChar { it.uppercaseChar() }
        return suggestion
    }

    /**
     * Does a letter typed at [pos] start a sentence? True at the start of a paragraph (after a
     * list marker, if any) and after ". ", "! " or "? ".
     */
    fun isSentenceStart(t: CharSequence, pos: Int): Boolean {
        if (pos < 0 || pos > t.length) return false
        val ls = TextLists.lineStart(t, pos)
        val contentStart = ls + (TextLists.kindAt(t, ls)?.prefix?.length ?: 0)
        if (pos == contentStart) return true
        if (pos < contentStart) return false
        var i = pos
        while (i > contentStart && t[i - 1] == ' ') i--
        if (i == pos) return false // in the middle of a word
        if (i == contentStart) return true
        return t[i - 1] in ".!?"
    }

    /** A word that looks like a name (capitalised mid-sentence) or an acronym: never auto-corrected. */
    fun isNameOrAcronym(word: String, sentenceStart: Boolean): Boolean {
        val letters = word.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        if (letters.length > 1 && letters.all { it.isUpperCase() }) return true
        return !sentenceStart && letters[0].isUpperCase()
    }

    /**
     * Corrections that need no spell checker: a lone "i" (and "i'm", "i'll"...), very common
     * typos, and a capital letter at the start of a sentence.
     */
    fun quickFix(word: String, sentenceStart: Boolean): String {
        if (word.isEmpty()) return word
        var w = when {
            word == "i" -> "I"
            word.length > 2 && word.startsWith("i'") -> "I" + word.substring(1)
            else -> COMMON_TYPOS[word.lowercase()]?.let { matchCase(word, it) } ?: word
        }
        if (sentenceStart && w[0].isLowerCase()) w = w.replaceFirstChar { it.uppercaseChar() }
        return w
    }

    /** Edits to turn [a] into [b]; swapping two neighbouring letters counts as one. */
    fun editDistance(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) for (j in 1..m) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var v = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, d[i - 2][j - 2] + 1)
            d[i][j] = v
        }
        return d[n][m]
    }

    /**
     * Is the spell checker's [suggestion] for a misspelled [word] safe to apply automatically?
     * Only small slips: one edit in a short word, two in a longer one. [recommended] is the
     * spell checker's own "confident" flag, which allows one more.
     */
    fun isSafeFix(word: String, suggestion: String, recommended: Boolean = false): Boolean {
        val a = word.lowercase()
        val b = suggestion.lowercase()
        if (a.length < 3 || b.isEmpty() || a == b || b.any { it == ' ' }) return false
        val limit = (if (a.length <= 5) 1 else 2) + if (recommended) 1 else 0
        return editDistance(a, b) <= limit
    }

    /** Frequent English typos, fixed even when Android's spell checker is off. */
    val COMMON_TYPOS: Map<String, String> = mapOf(
        "teh" to "the", "hte" to "the", "thier" to "their", "taht" to "that", "tath" to "that",
        "adn" to "and", "nad" to "and", "waht" to "what", "wiht" to "with",
        "becuase" to "because", "beacuse" to "because", "becasue" to "because", "becuz" to "because",
        "recieve" to "receive", "recieved" to "received", "beleive" to "believe", "belive" to "believe",
        "acheive" to "achieve", "acheived" to "achieved", "wierd" to "weird", "freind" to "friend",
        "freinds" to "friends", "definately" to "definitely", "definatly" to "definitely",
        "seperate" to "separate", "seperately" to "separately", "occured" to "occurred",
        "occuring" to "occurring", "occurence" to "occurrence", "untill" to "until", "alot" to "a lot",
        "goverment" to "government", "enviroment" to "environment", "tommorow" to "tomorrow",
        "tomorow" to "tomorrow", "tommorrow" to "tomorrow", "accomodate" to "accommodate",
        "calender" to "calendar", "begining" to "beginning", "beggining" to "beginning",
        "wich" to "which", "whihc" to "which", "woudl" to "would", "wouldnt" to "wouldn't",
        "coudl" to "could", "couldnt" to "couldn't", "shoudl" to "should", "shouldnt" to "shouldn't",
        "dont" to "don't", "doesnt" to "doesn't", "didnt" to "didn't", "cant" to "can't",
        "wont" to "won't", "isnt" to "isn't", "arent" to "aren't", "wasnt" to "wasn't",
        "werent" to "weren't", "havent" to "haven't", "hasnt" to "hasn't", "im" to "I'm",
        "ive" to "I've", "youre" to "you're", "theyre" to "they're", "thats" to "that's",
        "whats" to "what's", "jsut" to "just", "juts" to "just", "knwo" to "know",
        "konw" to "know", "nwo" to "now", "ot" to "to", "fo" to "of",
        "yuo" to "you", "yoru" to "your", "becaus" to "because", "realy" to "really",
        "probaly" to "probably", "probly" to "probably", "basicly" to "basically", "finaly" to "finally",
        "usualy" to "usually", "actualy" to "actually", "neccessary" to "necessary",
        "neccesary" to "necessary", "necesary" to "necessary", "embarass" to "embarrass",
        "existance" to "existence", "independant" to "independent", "maintainance" to "maintenance",
        "noticable" to "noticeable", "posession" to "possession", "prefered" to "preferred",
        "publically" to "publicly", "reccomend" to "recommend", "recomend" to "recommend",
        "refered" to "referred", "relevent" to "relevant", "succesful" to "successful",
        "successfull" to "successful", "suprise" to "surprise", "truely" to "truly",
        "arguement" to "argument", "comming" to "coming", "commitee" to "committee",
        "completly" to "completely", "concious" to "conscious", "curiousity" to "curiosity",
        "dissapoint" to "disappoint", "dissapear" to "disappear", "excercise" to "exercise",
        "foriegn" to "foreign", "fourty" to "forty", "gaurd" to "guard", "grammer" to "grammar",
        "happend" to "happened", "harrass" to "harass", "immediatly" to "immediately",
        "knowlege" to "knowledge", "liason" to "liaison", "libary" to "library", "lisence" to "licence",
        "mispell" to "misspell", "occassion" to "occasion", "persistant" to "persistent",
        "questionaire" to "questionnaire", "remeber" to "remember",
        "rember" to "remember", "resturant" to "restaurant", "rythm" to "rhythm", "sence" to "sense",
        "similiar" to "similar", "sincerly" to "sincerely", "speach" to "speech",
        "stregth" to "strength", "strenght" to "strength", "togehter" to "together",
        "tounge" to "tongue", "whereever" to "wherever", "writting" to "writing",
        "studing" to "studying", "pratice" to "practice", "importnat" to "important",
        "improtant" to "important", "informaiton" to "information", "infomation" to "information",
        "exmaple" to "example", "exampel" to "example", "diffrent" to "different",
        "differnt" to "different", "peopel" to "people", "poeple" to "people", "thign" to "thing",
        "thigns" to "things", "somthing" to "something", "someting" to "something",
        "anythign" to "anything", "evrything" to "everything", "everyting" to "everything",
        "beween" to "between", "betwen" to "between", "agian" to "again", "aginst" to "against",
        "abotu" to "about", "aboutt" to "about", "befor" to "before", "whn" to "when", "wnat" to "want",
        "thsi" to "this", "tihs" to "this", "ahve" to "have", "hvae" to "have", "nto" to "not",
        "onyl" to "only", "olny" to "only", "chnage" to "change", "chagne" to "change",
        "meetign" to "meeting", "notse" to "notes", "ntoes" to "notes",
    )
}
