package app.linkpoint.viewer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import app.linkpoint.core.model.ScriptLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LslScriptEditorErgonomicsTest {

    @Test
    fun indentSelectionHandlesSingleAndMultiLineText() {
        val collapsed = TextFieldValue("llSay(0, \"hi\");", selection = TextRange(0))
        val indentedSingle = LslScriptEditorLogic.indentSelection(collapsed)
        assertEquals("    llSay(0, \"hi\");", indentedSingle.text)
        assertEquals(TextRange(4), indentedSingle.selection)

        val multi = TextFieldValue("a()\nb()\nc()", selection = TextRange(0, 7))
        val indentedMulti = LslScriptEditorLogic.indentSelection(multi)
        assertEquals("    a()\n    b()\nc()", indentedMulti.text)
        assertEquals(TextRange(4, 15), indentedMulti.selection)
    }

    @Test
    fun syntaxTransformationHighlightsSluaTokensAndPreservesLslHighlighting() {
        val sluaCode = "-- comment\nlocal function f()\n    if true then\n        ll.Say(0, 'hi')\n    end\nend"
        val keywordColor = Color.Blue
        val eventColor = Color.Cyan
        val builtinColor = Color.Magenta
        val stringColor = Color.Green
        val commentColor = Color.Gray

        val sluaTransform = LslSyntaxTransformation(
            keywordColor = keywordColor,
            eventColor = eventColor,
            builtinColor = builtinColor,
            stringColor = stringColor,
            commentColor = commentColor,
            language = ScriptLanguage.SLUA,
        )
        val transformed = sluaTransform.filter(AnnotatedString(sluaCode))
        assertEquals(sluaCode, transformed.text.text)
        assertEquals(OffsetMapping.Identity, transformed.offsetMapping)

        val spans = transformed.text.spanStyles
        assertTrue(spans.any { it.item.color == commentColor && sluaCode.substring(it.start, it.end) == "-- comment" })
        assertTrue(spans.any { it.item.color == keywordColor && sluaCode.substring(it.start, it.end) == "local" })
        assertTrue(spans.any { it.item.color == keywordColor && sluaCode.substring(it.start, it.end) == "function" })
        assertTrue(spans.any { it.item.color == keywordColor && sluaCode.substring(it.start, it.end) == "then" })
        assertTrue(spans.any { it.item.color == keywordColor && sluaCode.substring(it.start, it.end) == "end" })
        assertTrue(spans.any { it.item.color == builtinColor && sluaCode.substring(it.start, it.end) == "ll.Say" })
        assertTrue(spans.any { it.item.color == stringColor && sluaCode.substring(it.start, it.end) == "'hi'" })

        // Verify LSL mode still highlights LSL events and builtins without regressions
        val lslCode = "default { state_entry() { llSay(0, \"ok\"); } }"
        val lslTransform = LslSyntaxTransformation(
            keywordColor = keywordColor,
            eventColor = eventColor,
            builtinColor = builtinColor,
            stringColor = stringColor,
            commentColor = commentColor,
            language = ScriptLanguage.LSL,
        )
        val lslSpans = lslTransform.filter(AnnotatedString(lslCode)).text.spanStyles
        assertTrue(lslSpans.any { it.item.color == keywordColor && lslCode.substring(it.start, it.end) == "default" })
        assertTrue(lslSpans.any { it.item.color == eventColor && lslCode.substring(it.start, it.end) == "state_entry" })
        assertTrue(lslSpans.any { it.item.color == builtinColor && lslCode.substring(it.start, it.end) == "llSay" })
    }
}
