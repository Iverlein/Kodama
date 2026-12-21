package io.github.iverlein.kodama.connector.pachca

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PachcaRulesTest {
    private val settings = PachcaApi.Settings(chats = "on", personalChats = "on", threads = "only_mentions")

    @Test
    fun modeFollowsTheKindOfChat() {
        assertEquals("on", PachcaRules.mode(settings, personal = true, thread = false))
        assertEquals("only_mentions", PachcaRules.mode(settings, personal = false, thread = true))
        assertEquals("on", PachcaRules.mode(settings, personal = false, thread = false))
    }

    @Test
    fun mentions() {
        assertTrue(PachcaRules.mentioned("@ivanov глянь", "ivanov", 1))
        assertTrue(PachcaRules.mentioned("глянь, @Ivanov.", "ivanov", 1))
        assertTrue(PachcaRules.mentioned("всем @all", "ivanov", 1))
        assertTrue(PachcaRules.mentioned("<@1001> ping", "", 1001))
        // As Pachca delivers it: the text carries the display name, the markup the id.
        val me = PachcaRules.Mark("mention", "user", 1001)
        assertTrue(PachcaRules.mentioned("@Иван Иванов тест", "ivanov", 1001, listOf(me)))
        assertFalse(PachcaRules.mentioned("@Иван Петров тест", "ivanov", 1001, listOf(PachcaRules.Mark("mention", "user", 5))))
        assertTrue(PachcaRules.mentioned("@all", "ivanov", 1001, listOf(PachcaRules.Mark("mention", "all", 0))))
        assertFalse(PachcaRules.mentioned("mail me at x@ivanov.ru", "ivanov", 1))
        assertFalse(PachcaRules.mentioned("@ivanovsky", "ivanov", 1))
        assertFalse(PachcaRules.mentioned("plain text", "ivanov", 1))
    }

    @Test
    fun mutedChatsRingOnlyForMentions() {
        assertFalse(PachcaRules.shouldNotify("on", muted = true, mentioned = false))
        assertTrue(PachcaRules.shouldNotify("on", muted = true, mentioned = true))
        assertFalse(PachcaRules.shouldNotify("off", muted = false, mentioned = true))
        assertFalse(PachcaRules.shouldNotify("only_mentions", muted = false, mentioned = false))
        assertTrue(PachcaRules.shouldNotify("only_mentions", muted = false, mentioned = true))
        assertTrue(PachcaRules.shouldNotify("on", muted = false, mentioned = false))
    }
}
