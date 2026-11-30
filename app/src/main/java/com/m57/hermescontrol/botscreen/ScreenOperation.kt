package com.m57.hermescontrol.botscreen

import androidx.annotation.StringRes
import com.m57.hermescontrol.R
import com.m57.hermescontrol.ui.chat.ChatMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/** Tools that act on the bot's desktop. Browser tools use it only while the screen is running. */
internal fun isScreenTool(name: String?): Boolean = name == COMPUTER_USE || name?.startsWith("browser_") == true

internal const val COMPUTER_USE = "computer_use"

internal data class ScreenAction(
    @param:StringRes val label: Int,
    val target: String? = null,
    /** The bot's own one-line description; preferred over [label] when present. */
    val intent: String? = null,
)

/** What the bot is doing, in one line. Typed text, keys and full URLs are never read from the arguments. */
internal fun screenAction(operation: ChatMessage): ScreenAction {
    val args =
        runCatching { Json.parseToJsonElement(operation.content) as? JsonObject }
            .getOrNull()
            ?.get("args") as? JsonObject

    fun text(key: String): String? =
        (args?.get(key) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.takeIf(String::isNotEmpty)

    val verb =
        if (operation.toolName == COMPUTER_USE) text("action") else operation.toolName?.removePrefix("browser_")
    val intent =
        text("intent")?.replace(whitespace, " ")?.take(120)
    return describe(verb, ::text).copy(intent = intent)
}

private val whitespace = Regex("\\s+")

private fun describe(
    verb: String?,
    text: (String) -> String?,
): ScreenAction =
    when (verb) {
        "click", "double_click", "right_click", "middle_click" -> {
            ScreenAction(R.string.bot_screen_action_click)
        }

        "type", "set_value" -> {
            ScreenAction(R.string.bot_screen_action_type)
        }

        "key", "press" -> {
            ScreenAction(R.string.bot_screen_action_key)
        }

        "scroll" -> {
            ScreenAction(R.string.bot_screen_action_scroll)
        }

        "drag" -> {
            ScreenAction(R.string.bot_screen_action_drag)
        }

        "wait" -> {
            ScreenAction(R.string.bot_screen_action_wait)
        }

        "navigate" -> {
            val host = text("url")?.let { runCatching { URI(it).host }.getOrNull() }?.removePrefix("www.")
            if (host.isNullOrBlank()) {
                ScreenAction(R.string.bot_screen_action_open_page)
            } else {
                ScreenAction(R.string.bot_screen_action_open_site, host.take(60))
            }
        }

        "focus_app", "launch_app", "open_app" -> {
            text("app")?.let { ScreenAction(R.string.bot_screen_action_open_site, it.take(40)) }
                ?: ScreenAction(R.string.bot_screen_action_generic)
        }

        "capture", "snapshot", "vision", "get_images", "list_apps" -> {
            ScreenAction(R.string.bot_screen_action_look)
        }

        else -> {
            ScreenAction(R.string.bot_screen_action_generic)
        }
    }
