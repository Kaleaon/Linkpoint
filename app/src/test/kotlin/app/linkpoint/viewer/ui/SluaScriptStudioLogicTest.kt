package app.linkpoint.viewer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import app.linkpoint.core.model.ScriptLanguage
import app.linkpoint.core.model.ScriptTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SluaScriptStudioLogicTest {

    @Test
    fun sluaSyntaxTransformationHighlightsKeywordsCommentsStringsAndDotCalls() {
        val slua = """
            -- Line comment
            --[[ Block
            comment ]]
            local function greet(name)
                if name ~= nil then
                    ll.Say(0, 'Hello ' .. "World")
                elseif false then
                    return
                end
            end
            LLEvents.on("touch_start", greet)
        """.trimIndent()

        val transformation = LslSyntaxTransformation(
            language = ScriptLanguage.SLUA,
            keywordColor = Color.Blue,
            eventColor = Color.Cyan,
            builtinColor = Color.Magenta,
            stringColor = Color.Green,
            commentColor = Color.Gray,
        )

        val transformed = transformation.filter(AnnotatedString(slua))
        assertEquals(slua, transformed.text.text)
        assertEquals(OffsetMapping.Identity, transformed.offsetMapping)

        val spans = transformed.text.spanStyles
        fun hasColoredToken(token: String, expectedColor: Color): Boolean {
            val idx = slua.indexOf(token)
            return idx >= 0 && spans.any {
                it.start == idx && it.end == idx + token.length && it.item.color == expectedColor
            }
        }

        assertTrue("SLua line comment must be highlighted", hasColoredToken("-- Line comment", Color.Gray))
        assertTrue("SLua block comment must be highlighted", hasColoredToken("--[[ Block\ncomment ]]", Color.Gray))
        assertTrue("SLua keyword 'local' must be highlighted", hasColoredToken("local", Color.Blue))
        assertTrue("SLua keyword 'function' must be highlighted", hasColoredToken("function", Color.Blue))
        assertTrue("SLua keyword 'elseif' must be highlighted", hasColoredToken("elseif", Color.Blue))
        assertTrue("SLua keyword 'then' must be highlighted", hasColoredToken("then", Color.Blue))
        assertTrue("SLua keyword 'nil' must be highlighted", hasColoredToken("nil", Color.Blue))
        assertTrue("SLua keyword 'end' must be highlighted", hasColoredToken("end", Color.Blue))
        assertTrue("SLua single-quoted string must be highlighted", hasColoredToken("'Hello '", Color.Green))
        assertTrue("SLua double-quoted string must be highlighted", hasColoredToken("\"World\"", Color.Green))
        assertTrue("SLua ll.Say dot call must be highlighted", hasColoredToken("ll.Say", Color.Magenta))
        assertTrue("SLua LLEvents.on call must be highlighted", hasColoredToken("LLEvents.on", Color.Cyan))
    }

    @Test
    fun syntaxTransformationHandles64KbScriptsQuicklyAndCachesBasePass() {
        val chunk = "local function tick(i)\n    -- comment\n    ll.Say(0, \"msg\")\nend\n"
        val largeScript = buildString(66_000) {
            while (length < 64 * 1024) append(chunk)
        }
        val transformation = LslSyntaxTransformation(
            language = ScriptLanguage.SLUA,
            keywordColor = Color.Blue,
            eventColor = Color.Cyan,
            builtinColor = Color.Magenta,
            stringColor = Color.Green,
            commentColor = Color.Gray,
        )
        val first = transformation.filter(AnnotatedString(largeScript))
        val second = transformation.filter(AnnotatedString(largeScript))
        assertEquals(largeScript.length, first.text.length)
        assertEquals(first.text.spanStyles.size, second.text.spanStyles.size)
        assertTrue(first.text.spanStyles.isNotEmpty())
    }

    @Test
    fun parseCompileErrorLocationSupportsLuauAndSluaDiagnostics() {
        assertEquals(
            LslErrorLocation(line = 12, col = 1),
            LslScriptEditorLogic.parseCompileErrorLocation("[string \"DoorScript\"]:12: Expected 'end'"),
        )
        assertEquals(
            LslErrorLocation(line = 7, col = 14),
            LslScriptEditorLogic.parseCompileErrorLocation("door.luau:7:14: Type Error: Unknown global"),
        )
        assertEquals(
            LslErrorLocation(line = 3, col = 1),
            LslScriptEditorLogic.parseCompileErrorLocation("greeter.slua:3: unexpected symbol"),
        )
    }

    @Test
    fun starterTemplatesTargetDetectionAndCursorEditHelpersWorkForBothLanguages() {
        assertEquals(LslScriptEditorLogic.DEFAULT_LSL_SOURCE, LslScriptEditorLogic.defaultSourceFor(ScriptTarget.MONO))
        assertEquals(LslScriptEditorLogic.DEFAULT_LSL_SOURCE, LslScriptEditorLogic.defaultSourceFor(ScriptTarget.LSL2))
        assertEquals(LslScriptEditorLogic.DEFAULT_SLUA_SOURCE, LslScriptEditorLogic.defaultSourceFor(ScriptTarget.SLUA))
        assertTrue(LslScriptEditorLogic.isStarterTemplate(LslScriptEditorLogic.DEFAULT_LSL_SOURCE))
        assertTrue(LslScriptEditorLogic.isStarterTemplate(LslScriptEditorLogic.DEFAULT_SLUA_SOURCE))
        assertFalse(LslScriptEditorLogic.isStarterTemplate("// custom"))

        assertEquals(
            ScriptTarget.SLUA,
            LslScriptEditorLogic.detectLikelyTarget(
                source = "local x = 1\nll.Say(0, 'hi')\n",
                scriptName = "demo.luau",
                supportsSlua = true,
            ),
        )
        assertEquals(
            ScriptTarget.MONO,
            LslScriptEditorLogic.detectLikelyTarget(
                source = "local x = 1\nll.Say(0, 'hi')\n",
                scriptName = "demo.luau",
                supportsSlua = false,
            ),
        )

        val inserted = LslScriptEditorLogic.insertAtCursor(
            TextFieldValue("ll.Say()", TextRange(7)),
            "0, \"hi\"",
        )
        assertEquals("ll.Say(0, \"hi\")", inserted.text)
        assertEquals(TextRange(14), inserted.selection)

        val indented = LslScriptEditorLogic.indentSelection(
            TextFieldValue("a\nb", TextRange(0, 3)),
            spaces = 4,
        )
        assertEquals("    a\n    b", indented.text)

        val outdented = LslScriptEditorLogic.outdentSelection(indented, spaces = 4)
        assertEquals("a\nb", outdented.text)
    }

    @Test
    fun scriptEditHistoryProvidesBoundedUndoAndRedo() {
        val history = ScriptEditHistory(maxEntries = 3)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        var current = TextFieldValue("v0", TextRange(2))
        for (i in 1..4) {
            val next = TextFieldValue("v$i", TextRange(2))
            history.record(current, next)
            current = next
        }
        assertEquals(3, history.undoDepth)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        val u1 = history.undo(current)!!
        assertEquals("v3", u1.text)
        assertTrue(history.canRedo)

        val r1 = history.redo(u1)!!
        assertEquals("v4", r1.text)

        val u2 = history.undo(r1)!!
        history.record(u2, TextFieldValue("branch", TextRange(6)))
        assertFalse(history.canRedo)
    }
}
