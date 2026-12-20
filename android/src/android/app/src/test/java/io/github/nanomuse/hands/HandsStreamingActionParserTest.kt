package io.github.nanomuse.hands

import org.junit.Assert.*
import org.junit.Test

class HandsStreamingActionParserTest {
    @Test fun emitsFirstActionBeforeArrayCloses() {
        val parser = HandsStreamingActionParser()
        assertNull(parser.feed("<think>wait</think> ```json {\"actions\":["))
        val action = parser.feed("{\"action_type\":\"scroll\",\"direction\":\"down\"}, {\"action_type\":\"back\"}"))
        assertEquals(HandsAction.Scroll("down", "normal"), action)
    }

    @Test fun handlesRandomChunksAndEscapedQuotes() {
        val parser = HandsStreamingActionParser()
        val json = "{\"actions\":[{\"action_type\":\"input_text\",\"text\":\"say \\\"hi\\\"\",\"field\":\"message\"}]}"
        var result: HandsAction? = null
        json.chunked(3).forEach { result = result ?: parser.feed(it) }
        assertEquals(HandsAction.InputText("say \"hi\"", "message"), result)
    }

    @Test fun malformedOrTruncatedJsonDoesNotEmit() {
        val parser = HandsStreamingActionParser()
        assertNull(parser.feed("```json {\"actions\":[{\"action_type\":\"scroll\",\"direction\":\"down\""))
        parser.finish()
        assertTrue(parser.finishedWithoutAction)
    }
}
