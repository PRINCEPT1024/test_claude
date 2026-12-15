package com.inknotes.app

import com.inknotes.app.text.DictationText
import org.junit.Assert.assertEquals
import org.junit.Test

class DictationTextTest {
    @Test
    fun startOfTextIsCapitalised() {
        assertEquals("Hello world", DictationText.join("", "hello world"))
    }

    @Test
    fun midSentenceGetsASpaceAndNoCapital() {
        assertEquals(" and then some", DictationText.join("I went home", "and then some"))
        assertEquals("and then", DictationText.join("I went home ", "and then"))
    }

    @Test
    fun newSentenceAndNewLine() {
        assertEquals(" Next one", DictationText.join("Done.", "next one"))
        assertEquals("Item", DictationText.join("List:\n", "item"))
    }

    @Test
    fun punctuationAndBlanks() {
        assertEquals(",", DictationText.join("Yes", ","))
        assertEquals("", DictationText.join("abc", "   "))
        assertEquals(" two words", DictationText.join("one", "  two   words "))
    }
}
