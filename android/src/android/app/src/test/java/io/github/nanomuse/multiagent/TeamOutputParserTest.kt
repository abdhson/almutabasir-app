package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.model.BlackboardCategory
import com.openminis.app.multiagent.model.MessageKind
import com.openminis.app.multiagent.orchestration.TeamOutputParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamOutputParserTest {
    private fun assertDisplay(expected: String, raw: String) {
        assertEquals(expected, TeamOutputParser.displayMessage(raw))
        if (raw.isNotBlank()) assertEquals(expected, TeamOutputParser.parse(raw).message)
    }

    @Test fun completeEnvelopeDisplaysOnlyMessageAndPreservesControlFields() {
        val raw = """{"kind":"CRITIQUE","summary":"internal summary","message":"Visible answer","mentions":["@reviewer"],"blackboard_updates":[{"category":"FACT","key":"x","value":"y"}],"needs_human_approval":true,"confidence":0.8,"done":true}"""
        assertDisplay("Visible answer", raw)
        val envelope = TeamOutputParser.parse(raw)
        assertEquals(MessageKind.CRITIQUE, envelope.kind)
        assertEquals("internal summary", envelope.summary)
        assertEquals(listOf("@reviewer"), envelope.mentions)
        assertEquals(BlackboardCategory.FACT, envelope.blackboardUpdates.single().category)
        assertTrue(envelope.needsHumanApproval)
        assertTrue(envelope.done)
        assertEquals(0.8, envelope.confidence, 0.0)
    }

    @Test fun fencedJsonSupportsLabelsWhitespaceAndMissingClosingFence() {
        for (raw in listOf(
            "```json\n{\"message\":\"Answer\",\"summary\":\"hidden\"}\n```",
            "  ```JSON\r\n{\"message\":\"Answer\"}\r\n```  ",
            "```\n{\"message\":\"Answer\"}\n```",
            "```json {\"message\":\"Answer\"}```",
            "```json\n{\"message\":\"Answer\"}",
            "```json\n{\"summary\":\"hidden\",\"message\":\"Answer",
        )) assertDisplay("Answer", raw)
    }

    @Test fun truncatedMessageDecodesEscapesRatherThanLeakingJsonSyntax() {
        val raw = """{"kind":"DRAFT","message":"Line\n\"quoted\" path C:\\tmp\/file\t\u0633\uD83D\uDE00"""
        assertDisplay("Line\n\"quoted\" path C:\\tmp/file\tس😀", raw)
    }

    @Test fun providerPreambleAndTrailingProseCannotExposeFencedProtocol() {
        assertDisplay("مرحبا", "إليك الرد:\n```json\n{\"message\":\"مرحبا\",\"mentions\":[]}\n```\nانتهى")
        assertDisplay("مرحبا", "إليك الرد:\n```json\n{\"message\":\"مرحبا")
        assertDisplay("", "إليك الرد:\n```json\n{\"summary\":\"internal\"}\n```\nانتهى")
    }

    @Test fun completeMessageDecodesEscapesAndKeepsCodeInsideMessage() {
        val message = "Use `x` and ```kotlin\nval path = \"C:\\\\tmp\"\n```\nNext line"
        assertDisplay(message, JSONObject().put("message", message).put("summary", "hidden").toString())
    }

    @Test fun truncatedEscapeSequencesDoNotInventOrExposeCharacters() {
        for (suffix in listOf("\\", "\\u", "\\u0", "\\u00", "\\u006", "\\uZZZZ", "\\q", "\\uD83D")) {
            assertDisplay("Safe", "{\"message\":\"Safe$suffix")
        }
        assertDisplay("Safe\\", "{\"message\":\"Safe\\\\")
    }

    @Test fun closedMessageInTruncatedEnvelopeDoesNotIncludeFollowingMetadata() {
        assertDisplay("Answer", """{"message":"Answer","mentions":["AGENT/""" + "\\")
        assertDisplay("Answer", """{"message":"Answer","summary":"internal"""")
        assertDisplay("Answer", """{"message":"Answer","done":tru""")
    }

    @Test fun recoveryIgnoresNestedAndEscapedMessageLookalikes() {
        assertDisplay("", """{"summary":"quoted \"message\":\"secret\"","nested":{"message":"secret"},"done":tru""")
        assertDisplay("Real", """{"nested":{"message":"secret","array":["}",","]},"summary":"\"message\":\"secret\"","message":"Real""")
        assertDisplay("", """[{"message":"not a top-level envelope"}""")
    }

    @Test fun validJsonWithoutStringMessageFailsClosed() {
        for (raw in listOf(
            "{}", "{\"summary\":\"must stay hidden\",\"mentions\":[\"@reviewer\"]}",
            "{\"message\":null}", "{\"message\":42}", "{\"message\":true}",
            "{\"message\":{\"secret\":\"metadata\"}}", "{\"message\":[\"metadata\"]}",
            "[]", "[1,2]", "[{\"message\":\"not an envelope\"}]",
            "```json\n{\"summary\":\"secret\"}\n```",
        )) assertDisplay("", raw)
    }

    @Test fun malformedJsonWithoutMessageNeverFallsBackToRawPayload() {
        for (raw in listOf(
            "{", "{\"summary\":\"internal", "{\"kind\":\"DRAFT\",\"mentions\":[\"@reviewer\"",
            "{\"message\":", "{\"message\":{\"nested\":\"secret", "[", "[{\"summary\":\"secret",
            "```json\n{\"summary\":\"secret", "```json\nnot an envelope\n```",
        )) {
            assertDisplay("", raw)
            assertFalse(TeamOutputParser.parse(raw).mentions.contains("@reviewer"))
        }
    }

    @Test fun plainTextAndOrdinaryCodeAreNotStripped() {
        for (text in listOf(
            "Ordinary prose with { braces }, [notes], and `inline code`.",
            "```kotlin\nval map = mapOf(\"message\" to \"example\")\n```",
            "```\nprintln(\"hello\")\n```", "{ return true; }", "[notes] for later",
            "Use handoff carefully; mentions are prose here.",
        )) assertDisplay(text, text)
    }

    @Test fun emptyDisplayIsEmptyAndParseKeepsExistingEmptyResponseError() {
        assertEquals("", TeamOutputParser.displayMessage(" \n "))
        assertEquals(MessageKind.ERROR, TeamOutputParser.parse(" \n ").kind)
    }

    @Test fun removingMetadataDoesNotReformatUnrelatedCodeOrProse() {
        val code = "```kotlin\n    if (ready) {\n        run()\n    }\n```"
        assertDisplay("Answer.\n$code", "Answer. handoff: ['USER']\n$code")
        assertDisplay("Keep  two spaces. Answer.", "Keep  two spaces. handoff: ['USER'] Answer.")
    }

    @Test fun removesUserHandoffInlineWithoutDroppingSurroundingAnswer() {
        assertDisplay("Answer. Next step.", "Answer. handoff: ['USER'] Next step.")
        assertDisplay("Answer.", "handoff: [\"USER\"] Answer.")
        assertDisplay("Answer.", "Answer. ['USER']")
        val raw = JSONObject().put("message", "Answer. handoff: ['USER']").toString()
        assertDisplay("Answer.", raw)
        assertTrue(TeamOutputParser.parse(raw).mentions.isEmpty())
    }

    @Test fun removesAgentHandoffAndNormalizesItsRecipientForRouting() {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val raw = "Answer. handoff: ['AGENT/$id'] More text."
        assertDisplay("Answer. More text.", raw)
        assertEquals(listOf("@$id"), TeamOutputParser.parse(raw).mentions)
        assertDisplay("Answer.", "Answer. ['AGENT/$id']")
        assertDisplay("Answer.", JSONObject().put("message", raw.substringBefore(" More text.")).toString())
    }

    @Test fun truncatedHandoffAndMentionsMetadataNeverReachesDisplay() {
        for (metadata in listOf(
            "handoff: ['USER'", "handoff: ['USER", "handoff: ['AGENT/uuid'", "handoff: ['AGENT/uuid",
            "['USER", "['AGENT/", "['USE", "['AGEN", "mentions: ['AGENT/']", "mentions: ['AGENT/",
            "handoff: [", "mentions: [\"@reviewer\"",
        )) assertDisplay("Answer.", "Answer. $metadata")
        assertTrue(TeamOutputParser.parse("Answer. handoff: ['AGENT/partial").mentions.isEmpty())
    }

    @Test fun malformedRecipientsAreDiscardedWithoutRoutingOrDisplayLeakage() {
        val raw = """{"message":"Answer. mentions: ['AGENT/']","mentions":["AGENT/","USER","@","@@bad","AGENT/bad/id",{},null,3,"AGENT/ with spaces"]}"""
        assertDisplay("Answer.", raw)
        assertTrue(TeamOutputParser.parse(raw).mentions.isEmpty())
    }

    @Test fun legitimateHandlesAndAgentIdsAreNormalizedAndDeduplicated() {
        val raw = """{"message":"Ask @reviewer and @reviewer. handoff: ['AGENT/worker-1']","mentions":[" @reviewer ","AGENT/worker-1","worker_2","USER","AGENT/"]}"""
        assertDisplay("Ask @reviewer and @reviewer.", raw)
        assertEquals(listOf("@reviewer", "@worker-1", "@worker_2"), TeamOutputParser.parse(raw).mentions)
        assertEquals(listOf("@researcher"), TeamOutputParser.parse("@researcher check this result").mentions)
        assertEquals(MessageKind.HANDOFF, TeamOutputParser.parse("@researcher check this result").kind)
    }

    @Test fun bareAgentIdsDoNotAppearInDisplayAndEmailIsNotAMention() {
        assertDisplay("Ask to review.", "Ask AGENT/worker-1 to review.")
        assertEquals(listOf("@worker-1"), TeamOutputParser.parse("Ask AGENT/worker-1 to review.").mentions)
        assertTrue(TeamOutputParser.parse("Contact user@example.com or @@invalid").mentions.isEmpty())
        assertTrue(TeamOutputParser.parse("@" + "a".repeat(41)).mentions.isEmpty())
    }

    @Test fun inlineCodeMentionIsVisibleButNeverRoutes() {
        val raw = "Use `@coder` as the literal example, then ask @critic to review."
        assertEquals(listOf("@critic"), TeamOutputParser.parse(raw).mentions)
        assertEquals(raw, TeamOutputParser.displayMessage(raw))
    }

    @Test fun fencedCodeMentionsAndAgentIdsAreExcludedFromRouting() {
        val raw = "Review @captain.\n```kotlin\nval route = \"@coder\" // AGENT/critic\n```\nThen @writer documents it."
        assertEquals(listOf("@captain", "@writer"), TeamOutputParser.parse(raw).mentions)
        assertEquals(raw, TeamOutputParser.displayMessage(raw))
    }

    @Test fun longerBacktickRunsMaskTheirContentsAsOneCodeSpan() {
        val raw = "Literal ``text `@coder` and @critic`` then @writer."
        assertEquals(listOf("@writer"), TeamOutputParser.parse(raw).mentions)
    }

    @Test fun unmatchedInlineCodeMasksTheRemainingTextFromRouting() {
        assertEquals(emptyList<String>(), TeamOutputParser.parse("Example `@coder and @critic").mentions)
    }

    @Test fun emailAddressDoesNotCreateRoutingButFollowingMentionDoes() {
        assertEquals(listOf("@captain"), TeamOutputParser.parse("Email user@mail.com; route this to @captain.").mentions)
    }

    @Test fun arabicPunctuationAndParenthesesDoNotBreakMentionRecognition() {
        assertEquals(listOf("@captain", "@coder"), TeamOutputParser.parse("@captain، ثم (@coder)! راجعوا.").mentions)
    }

    @Test fun repeatedAllAndBotMentionsAreDeduplicatedInFirstSeenOrder() {
        assertEquals(listOf("@all", "@captain", "@coder"), TeamOutputParser.parse("@all @all @captain @coder @captain").mentions)
    }

    @Test fun protocolMetadataDoesNotRouteMentionsThatAppearOnlyInSummary() {
        val envelope = TeamOutputParser.parse("""{"summary":"@coder @critic","message":"Answer without routing","mentions":[]}""")
        assertTrue(envelope.mentions.isEmpty())
        assertEquals("Answer without routing", envelope.message)
    }

    @Test fun unknownMessageKindFailsClosedToDraft() {
        val envelope = TeamOutputParser.parse("""{"kind":"UNRECOGNIZED_PROVIDER_KIND","message":"visible"}""")
        assertEquals(MessageKind.DRAFT, envelope.kind)
        assertEquals("visible", envelope.message)
    }

    @Test fun nonStringSummaryUsesVisibleMessageWithoutLeakingMetadata() {
        val envelope = TeamOutputParser.parse("""{"summary":{"secret":"do not expose"},"message":"safe output"}""")
        assertEquals("safe output", envelope.summary)
        assertEquals("safe output", envelope.message)
    }

    @Test fun confidenceIsClampedAtBothNumericBoundaries() {
        assertEquals(0.0, TeamOutputParser.parse("""{"message":"low","confidence":-9}""").confidence, 0.0)
        assertEquals(1.0, TeamOutputParser.parse("""{"message":"high","confidence":9}""").confidence, 0.0)
    }

    @Test fun malformedBlackboardRowsAreIgnoredWhileValidFactsSurvive() {
        val raw = """{"message":"answer","blackboard_updates":[null,7,{"category":"NO_SUCH_CATEGORY","key":"bad","value":"x"},{"category":"FACT","key":"good","value":"kept"}]}"""
        val updates = TeamOutputParser.parse(raw).blackboardUpdates
        assertEquals(1, updates.size)
        assertEquals("good", updates.single().key)
        assertEquals("kept", updates.single().value)
    }

    @Test fun blankBlackboardKeysAreRejectedButNonblankKeysAreTrimmed() {
        val raw = """{"message":"answer","blackboard_updates":[{"category":"FACT","key":"  ","value":"ignored"},{"category":"FACT","key":"  decision  ","value":"preserved"}]}"""
        val updates = TeamOutputParser.parse(raw).blackboardUpdates
        assertEquals(1, updates.size)
        assertEquals("decision", updates.single().key)
    }

    @Test fun providerMentionsOfMixedTypesAreFilteredAndRepeatedStringsDeduplicated() {
        val raw = """{"message":"answer","mentions":["@coder",7,null,"@coder","@@invalid"]}"""
        assertEquals(listOf("@coder"), TeamOutputParser.parse(raw).mentions)
    }
}
