package io.github.nanomuse.hands

import org.junit.Assert.*
import org.junit.Test

class HandsStreamingActionParserTest {
    @Test fun ignoresThinkAndEmitsAllActionsInOrder() {
        val parser = HandsStreamingActionParser()
        assertTrue(parser.feed("<think>{\"actions\":[{\"action_type\":\"home\"}]}</think>").isEmpty())
        val actions = parser.feed("Thought: scroll then go back ```json {\"actions\":[{\"action_type\":\"scroll\",\"direction\":\"down\"},{\"action_type\":\"back\"}]} ```")
        assertEquals(listOf(HandsAction.Scroll("down", "normal"), HandsAction.Back), actions)
        assertEquals("Thought: scroll then go back", parser.thought)
        assertTrue(parser.arrayComplete)
    }

    @Test fun ignoresUnclosedThinkContent() {
        val parser = HandsStreamingActionParser()
        assertTrue(parser.feed("<think> {\"actions\":[{\"action_type\":\"back\"}]").isEmpty())
        assertTrue(parser.finish().isEmpty())
        assertTrue(parser.finishedWithoutAction)
    }

    @Test fun handlesRandomChunksAndEscapedQuotes() {
        val parser = HandsStreamingActionParser()
        val json = "{\"actions\":[{\"action_type\":\"input_text\",\"text\":\"say \\\"hi\\\"\",\"field\":\"message\"}]}"
        val result = json.chunked(3).flatMap(parser::feed)
        assertEquals(listOf(HandsAction.InputText("say \"hi\"", "message")), result)
    }

    @Test fun malformedOrTruncatedJsonDoesNotEmit() {
        val parser = HandsStreamingActionParser()
        assertTrue(parser.feed("```json {\"actions\":[{\"action_type\":\"scroll\",\"direction\":\"down\"").isEmpty())
        parser.finish()
        assertTrue(parser.finishedWithoutAction)
    }

    @Test fun emitsFirstActionBeforeOuterArrayAndStreamAreClosed() {
        val parser = HandsStreamingActionParser()
        val partial = "{\"actions\":[{\"action_type\":\"back" + "\""
        assertTrue(parser.feed(partial).isEmpty())
        val actions = parser.feed("}")
        assertEquals(listOf(HandsAction.Back), actions)
        assertTrue(parser.firstActionReady)
        assertFalse(parser.arrayComplete)
    }
}
