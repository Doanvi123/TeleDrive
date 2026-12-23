package com.drdisagree.teledrive.data.remote.telegram

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

object LinkedChannelMeta {

    private const val KEY = "linkedChannelId"

    fun sourceChatIdOf(extraText: String?): Long? {
        if (extraText.isNullOrBlank()) return null
        return (ExtraFields.fromText(extraText)[KEY] as? JsonPrimitive)?.longOrNull
    }

    fun isLinked(extraText: String?): Boolean = sourceChatIdOf(extraText) != null

    fun withSourceChatId(extraText: String?, sourceChatId: Long): String {
        val updated = ExtraFields.fromText(extraText) + (KEY to JsonPrimitive(sourceChatId))
        return ExtraFields.toText(updated)!!
    }

    fun withoutSourceChatId(extraText: String?): String? {
        if (extraText.isNullOrBlank()) return null
        val remaining = ExtraFields.fromText(extraText) - KEY
        return ExtraFields.toText(remaining)
    }
}
