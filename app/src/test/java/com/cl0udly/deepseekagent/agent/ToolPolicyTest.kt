package com.cl0udly.deepseekagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPolicyTest {

    @Test
    fun dangerousRussianLabelsRequireConfirmation() {
        val labels = listOf(
            "Оплатить заказ",
            "Удалить аккаунт",
            "Сбросить настройки",
            "Купить подписку",
            "Оформить заказ",
            "Отправить сообщение",
            "Подтвердить перевод",
            "Установить приложение",
            "Разрешить доступ",
            "Очистить все данные"
        )
        for (label in labels) {
            assertTrue("Ожидалось подтверждение для «$label»", ToolPolicy.requiresConfirmation(label))
        }
    }

    @Test
    fun dangerousEnglishLabelsRequireConfirmation() {
        val labels = listOf(
            "Buy now",
            "Place order",
            "Delete file",
            "Factory reset",
            "Uninstall app",
            "Pay $10",
            "Confirm purchase",
            "Send money"
        )
        for (label in labels) {
            assertTrue("Ожидалось подтверждение для «$label»", ToolPolicy.requiresConfirmation(label))
        }
    }

    @Test
    fun safeLabelsDoNotRequireConfirmation() {
        val labels = listOf(
            "",
            "Назад",
            "Поиск",
            "Настройки",
            "Wi-Fi",
            "Открыть",
            "Включить",
            "Яндекс",
            "com.android.settings"
        )
        for (label in labels) {
            assertFalse("Не ожидалось подтверждение для «$label»", ToolPolicy.requiresConfirmation(label))
        }
    }

    @Test
    fun matchedDangerReturnsMarker() {
        assertNotNull(ToolPolicy.matchedDanger("УДАЛИТЬ ВСЁ"))
        assertEquals("delete", ToolPolicy.matchedDanger("Delete account"))
        assertNull(ToolPolicy.matchedDanger("Open settings"))
    }
}
