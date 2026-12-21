package io.github.iverlein.kodama.connector.pachca

/**
 * Whether a message notifies, by the account's own Pachca settings, so Kodama
 * rings exactly when Pachca's push would. Pure: tested on the JVM.
 */
object PachcaRules {
    const val ON = "on"
    const val OFF = "off"
    const val ONLY_MENTIONS = "only_mentions"

    /** The setting that governs a chat: personal chats, threads, or other chats. */
    fun mode(settings: PachcaApi.Settings, personal: Boolean, thread: Boolean): String = when {
        personal -> settings.personalChats
        thread -> settings.threads
        else -> settings.chats
    }

/** One entry of a message's markup, as {"style": "mention", "attributes": {"type": "user", "id": 1}}. */
    data class Mark(val style: String, val type: String, val id: Long)

    private val EVERYONE = setOf("all", "here", "everyone", "group")

    /**
     * A message mentions the person when its markup carries a mention of them
     * or of everyone, or its text names them (@nickname, <@id>) or everyone
     * (@all, @here). Pachca turns <@id> into "@Display Name" in the text and
     * keeps the id only in the markup. The chat's own "mentioned" flag is not
     * used: it stays set until the chat is read, so every later message would ring.
     */
    fun mentioned(text: String, nickname: String, profileId: Long, marks: List<Mark> = emptyList()): Boolean {
        if (marks.any { it.style == "mention" && ((it.type == "user" && it.id == profileId) || it.type in EVERYONE) }) return true
        if (text.contains("<@$profileId>")) return true
        val names = buildList {
            if (nickname.isNotBlank()) add(Regex.escape(nickname))
            add("all")
            add("here")
        }.joinToString("|")
        return Regex("(^|[^\\w@])@($names)(?![\\w-])", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    /** A muted chat rings only for a mention, as Pachca's help centre says of muted chats. */
    fun shouldNotify(mode: String, muted: Boolean, mentioned: Boolean): Boolean = when {
        muted -> mentioned
        mode == OFF -> false
        mode == ONLY_MENTIONS -> mentioned
        else -> true
    }
}
