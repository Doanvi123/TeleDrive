package com.drdisagree.teledrive.domain.model

data class TelegramChannel(
    val chatId: Long,
    val title: String,
    val username: String? = null,
    val photoPath: String? = null
)
