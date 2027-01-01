package com.openminis.app.live

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveLocalCommandRulesTest {
    @Test fun stopAndMuteCommandsAreMatchedAfterPunctuationAndDiacritics() {
        assertEquals(LiveLocalVoiceCommand.STOP, LiveLocalCommandRules.parse("وقف."))
        assertEquals(LiveLocalVoiceCommand.STOP, LiveLocalCommandRules.parse("إِيقاف"))
        assertEquals(LiveLocalVoiceCommand.MUTE_RESPONSE, LiveLocalCommandRules.parse("اسكت!"))
    }

    @Test fun pauseCommandsAcceptCommonShortVariants() {
        assertEquals(LiveLocalVoiceCommand.PAUSE_TOOLS, LiveLocalCommandRules.parse("استنى"))
        assertEquals(LiveLocalVoiceCommand.PAUSE_TOOLS, LiveLocalCommandRules.parse("انتظر"))
    }

    @Test fun ordinarySentencesAreNotTreatedAsControlCommands() {
        assertEquals(LiveLocalVoiceCommand.NONE, LiveLocalCommandRules.parse("وقف الموسيقى"))
        assertEquals(LiveLocalVoiceCommand.NONE, LiveLocalCommandRules.parse("اسكت لحظة من فضلك"))
    }
}
