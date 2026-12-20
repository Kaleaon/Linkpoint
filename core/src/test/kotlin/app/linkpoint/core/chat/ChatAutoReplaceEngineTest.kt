package app.linkpoint.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAutoReplaceEngineTest {

    private val defaultLists = DefaultAutoReplaceLists.defaults()

    @Test
    fun defaultListsMatchFirestormAbbreviationsAndSpellingCorrections() {
        assertEquals(2, defaultLists.size)
        assertEquals("Abbreviations", defaultLists[0].name)
        assertEquals("Spelling Corrections", defaultLists[1].name)
        assertEquals(18, defaultLists[0].entries.size)
        assertEquals(12, defaultLists[1].entries.size)
        assertEquals("be right back", defaultLists[0].entries["brb"])
        assertEquals("away from keyboard", defaultLists[0].entries["afk"])
        assertEquals("welcome back", defaultLists[0].entries["wb"])
        assertEquals("thank you", defaultLists[0].entries["ty"])
        assertEquals("the", defaultLists[1].entries["teh"])
    }

    @Test
    fun liveReplaceExpandsKeywordOnSpaceAndPreservesCursor() {
        val edit = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "brb",
                currentText = "brb ",
                cursorPosition = 4,
                lists = defaultLists,
            ),
        )
        assertEquals("be right back ", edit.text)
        assertEquals("be right back ".length, edit.cursorPosition)
        assertEquals("brb", edit.originalKeyword)
        assertEquals("be right back", edit.replacementText)
        assertEquals("brb ", edit.originalText)
        assertEquals(4, edit.originalCursorPosition)
    }

    @Test
    fun liveReplaceExpandsInMiddleOfSentenceWithoutCursorJump() {
        val edit = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "hi brb folks",
                currentText = "hi brb  folks",
                cursorPosition = 7,
                lists = defaultLists,
            ),
        )
        assertEquals("hi be right back  folks", edit.text)
        assertEquals("hi be right back ".length, edit.cursorPosition)
    }

    @Test
    fun liveReplaceDoesNotExpandOnDeletion() {
        val edit = ChatAutoReplaceEngine.tryLiveReplace(
            previousText = "brb !",
            currentText = "brb ",
            cursorPosition = 4,
            lists = defaultLists,
        )
        assertNull(edit)
    }

    @Test
    fun liveReplaceHandlesPunctuationBoundariesAndWrappers() {
        val exclamation = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "brb",
                currentText = "brb!",
                cursorPosition = 4,
                lists = defaultLists,
            ),
        )
        assertEquals("be right back!", exclamation.text)
        assertEquals("be right back!".length, exclamation.cursorPosition)

        val wrapped = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "(brb",
                currentText = "(brb)",
                cursorPosition = 5,
                lists = defaultLists,
            ),
        )
        assertEquals("(be right back)", wrapped.text)
        assertEquals("(be right back)".length, wrapped.cursorPosition)
    }

    @Test
    fun fire36304PunctuationContainingKeywordsMatchExactly() {
        val customLists = listOf(
            AutoReplaceList(
                name = "Emotes",
                entries = linkedMapOf(
                    ":)" to "😊",
                    "<3" to "❤️",
                    "etc." to "et cetera",
                    "w/" to "with",
                ),
            ),
        )

        val smiley = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = ":)",
                currentText = ":) ",
                cursorPosition = 3,
                lists = customLists,
            ),
        )
        assertEquals("😊 ", smiley.text)

        val heart = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "hi <3",
                currentText = "hi <3 ",
                cursorPosition = 6,
                lists = customLists,
            ),
        )
        assertEquals("hi ❤️ ", heart.text)

        val abbrWithDot = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "etc",
                currentText = "etc.",
                cursorPosition = 4,
                lists = customLists,
            ),
        )
        assertEquals("et cetera", abbrWithDot.text)
    }

    @Test
    fun priorityResolutionUsesFirstMatchingListAndUpdatesOnReorder() {
        val listA = AutoReplaceList("Primary", linkedMapOf("brb" to "back in a moment"))
        val listB = AutoReplaceList("Secondary", linkedMapOf("brb" to "be right back"))

        val matchA = requireNotNull(ChatAutoReplaceEngine.replaceWord("brb", listOf(listA, listB)))
        assertEquals("back in a moment", matchA.replacement)
        assertEquals("Primary", matchA.listName)

        val matchB = requireNotNull(ChatAutoReplaceEngine.replaceWord("brb", listOf(listB, listA)))
        assertEquals("be right back", matchB.replacement)
        assertEquals("Secondary", matchB.listName)
    }

    @Test
    fun slashCommandPrefixesAreSkippedWhileMessageWordsAfterPrefixExpand() {
        val listsWithSlashCommands = listOf(
            AutoReplaceList(
                name = "Test",
                entries = linkedMapOf(
                    "/shout" to "SCREAM",
                    "/me" to "MYSELF",
                    "/12" to "TWELVE",
                    "brb" to "be right back",
                    "ty" to "thank you",
                ),
            ),
        )

        // Prefix tokens themselves must not expand
        assertNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "/shout",
                currentText = "/shout ",
                cursorPosition = 7,
                lists = listsWithSlashCommands,
                isLocalChat = true,
            ),
        )
        assertNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "/me",
                currentText = "/me ",
                cursorPosition = 4,
                lists = listsWithSlashCommands,
                isLocalChat = false,
            ),
        )
        assertNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "/12",
                currentText = "/12 ",
                cursorPosition = 4,
                lists = listsWithSlashCommands,
                isLocalChat = true,
            ),
        )

        // Regular message words after /shout, /whisper, /say, /12, /me MUST expand
        val afterShout = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "/shout brb",
                currentText = "/shout brb ",
                cursorPosition = 11,
                lists = listsWithSlashCommands,
                isLocalChat = true,
            ),
        )
        assertEquals("/shout be right back ", afterShout.text)

        val afterChannel = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "/12 ty",
                currentText = "/12 ty ",
                cursorPosition = 7,
                lists = listsWithSlashCommands,
                isLocalChat = true,
            ),
        )
        assertEquals("/12 thank you ", afterChannel.text)

        val afterMe = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "/me brb",
                currentText = "/me brb ",
                cursorPosition = 8,
                lists = listsWithSlashCommands,
                isLocalChat = false,
            ),
        )
        assertEquals("/me be right back ", afterMe.text)
    }

    @Test
    fun viewerCommandLineInputsAreExcludedInLocalChatButNotInIm() {
        val isCmd: (String) -> Boolean = { raw ->
            val first = raw.trim().substringBefore(' ').lowercase()
            first == "tp" || first == "dd" || first == "gth" || first == "calc"
        }

        // In local chat with command line enabled, `tp ` is a viewer command and must not expand
        assertNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "tp",
                currentText = "tp ",
                cursorPosition = 3,
                lists = defaultLists,
                isLocalChat = true,
                commandLineEnabled = true,
                isViewerCommandInput = isCmd,
            ),
        )

        // In IM (isLocalChat = false), `tp ` expands to `teleport `
        val inIm = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "tp",
                currentText = "tp ",
                cursorPosition = 3,
                lists = defaultLists,
                isLocalChat = false,
                commandLineEnabled = true,
                isViewerCommandInput = isCmd,
            ),
        )
        assertEquals("teleport ", inIm.text)

        // Mid-sentence `tp ` in local chat still expands because input is not a viewer command
        val midSentence = requireNotNull(
            ChatAutoReplaceEngine.tryLiveReplace(
                previousText = "send tp",
                currentText = "send tp ",
                cursorPosition = 8,
                lists = defaultLists,
                isLocalChat = true,
                commandLineEnabled = true,
                isViewerCommandInput = isCmd,
            ),
        )
        assertEquals("send teleport ", midSentence.text)
    }

    @Test
    fun undoSuppressionPreventsReExpandingSameTokenOnSend() {
        val suppressed = AutoReplaceSuppression(startIndex = 0, keyword = "brb")
        assertEquals(
            "brb ",
            ChatAutoReplaceEngine.expandFinalWordOnSend(
                text = "brb ",
                lists = defaultLists,
                suppressed = suppressed,
            ),
        )
        // A different token still expands
        assertEquals(
            "brb thank you",
            ChatAutoReplaceEngine.expandFinalWordOnSend(
                text = "brb ty",
                lists = defaultLists,
                suppressed = suppressed,
            ),
        )
    }

    @Test
    fun sendTimeExpandsTrailingKeywordWithoutTrailingSpace() {
        assertEquals(
            "hello be right back",
            ChatAutoReplaceEngine.expandFinalWordOnSend("hello brb", defaultLists),
        )
        assertEquals(
            "hello be right back!",
            ChatAutoReplaceEngine.expandFinalWordOnSend("hello brb!", defaultLists),
        )
        assertEquals(
            "/shout thank you",
            ChatAutoReplaceEngine.expandFinalWordOnSend("/shout ty", defaultLists, isLocalChat = true),
        )
    }

    @Test
    fun llsdXmlRoundTripPreservesOrderAndEntries() {
        val original = listOf(
            AutoReplaceList(
                name = "Custom Emotes",
                entries = linkedMapOf(":)" to "😊", "<3" to "❤️", "brb" to "be right back soon"),
            ),
            AutoReplaceList(
                name = "Spelling Corrections",
                entries = linkedMapOf("teh" to "the", "recieve" to "receive"),
            ),
        )

        val xml = AutoReplaceLlsdCodec.exportToXml(original)
        val result = AutoReplaceLlsdCodec.importFromXml(xml)
        assertTrue(result is AutoReplaceImportResult.Success)
        assertEquals(original, (result as AutoReplaceImportResult.Success).lists)
    }

    @Test
    fun llsdImportAcceptsFirestormSingleListFormatAndRejectsMalformedOrDtdXml() {
        val singleListXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <llsd><map>
                <key>Name</key><string>Firestorm Custom</string>
                <key>List</key><map>
                    <key>wb</key><string>welcome back</string>
                </map>
            </map></llsd>
        """.trimIndent()
        val singleResult = AutoReplaceLlsdCodec.importFromXml(singleListXml)
        assertTrue(singleResult is AutoReplaceImportResult.Success)
        val singleLists = (singleResult as AutoReplaceImportResult.Success).lists
        assertEquals(1, singleLists.size)
        assertEquals("Firestorm Custom", singleLists[0].name)
        assertEquals("welcome back", singleLists[0].entries["wb"])

        val dtdXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE llsd [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <llsd><map><key>Lists</key><map /></map></llsd>
        """.trimIndent()
        val dtdResult = AutoReplaceLlsdCodec.importFromXml(dtdXml)
        assertTrue(dtdResult is AutoReplaceImportResult.Failure)
        assertEquals(AutoReplaceImportError.MALFORMED_XML, (dtdResult as AutoReplaceImportResult.Failure).error)

        val badSchemaXml = "<llsd><array><string>not a map</string></array></llsd>"
        val badSchemaResult = AutoReplaceLlsdCodec.importFromXml(badSchemaXml)
        assertTrue(badSchemaResult is AutoReplaceImportResult.Failure)
        assertEquals(AutoReplaceImportError.INVALID_SCHEMA, (badSchemaResult as AutoReplaceImportResult.Failure).error)

        val emptyResult = AutoReplaceLlsdCodec.importFromXml("   ")
        assertTrue(emptyResult is AutoReplaceImportResult.Failure)
        assertEquals(AutoReplaceImportError.EMPTY_INPUT, (emptyResult as AutoReplaceImportResult.Failure).error)
        assertTrue(AutoReplaceLlsdCodec.exportToXml(emptyList()).contains("<llsd>"))
    }
}
