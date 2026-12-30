package com.cl0udly.deepseekagent.agent

import java.util.Locale

object ToolPolicy {

    private val DANGEROUS_MARKERS = listOf(
        "удал",
        "стереть",
        "сброс",
        "сбросить",
        "очист",
        "форматир",
        "деинсталл",
        "деинстал",
        "купить",
        "покупк",
        "оформ",
        "заказ",
        "оплат",
        "заплат",
        "платеж",
        "платёж",
        "перевод",
        "перевести",
        "отправ",
        "подтверд",
        "разреш",
        "установ",
        "подписк",
        "подписаться",
        "отписаться",
        "донат",
        "списать",
        "сменить пароль",
        "выйти из аккаунта",
        "delete",
        "remove",
        "erase",
        "wipe",
        "reset",
        "uninstall",
        "buy",
        "purchase",
        "checkout",
        "place order",
        "pay",
        "payment",
        "transfer",
        "send money",
        "subscribe",
        "unsubscribe",
        "donate",
        "confirm",
        "allow",
        "grant",
        "install",
        "sign out",
        "log out",
        "change password"
    )

    fun requiresConfirmation(text: String): Boolean = matchedDanger(text) != null

    fun matchedDanger(text: String): String? {
        if (text.isBlank()) return null
        val normalized = text.lowercase(Locale.ROOT)
        return DANGEROUS_MARKERS.firstOrNull { marker -> normalized.contains(marker) }
    }
}
