package com.jarvis.assistant.live

import com.google.gson.JsonArray
import com.google.gson.JsonObject

object ToolSchemas {

    fun allDeclarations(): JsonArray = JsonArray().apply {
        add(fn("inspect_screen", "Read visible interactive and text elements on the current screen."))
        add(
            fn(
                "tap",
                "Tap a labeled UI element from the latest inspect_screen list.",
                props = obj(
                    "number" to prop("integer", "1-based element number from the latest list"),
                    "label" to prop("string", "Exact element label from the latest list"),
                    "mode" to prop("string", "click or long_click"),
                    "user_confirmed" to prop("boolean", "True only after explicit user confirmation for risky actions")
                ),
                required = listOf("number", "label")
            )
        )
        add(
            fn(
                "type_text",
                "Type text into a labeled input field from the latest inspect_screen list.",
                props = obj(
                    "number" to prop("integer", "1-based element number"),
                    "label" to prop("string", "Exact element label"),
                    "text" to prop("string", "Text to type"),
                    "submit" to prop("boolean", "Whether to submit/search after typing"),
                    "clear_first" to prop("boolean", "Whether to clear existing text first")
                ),
                required = listOf("number", "label", "text")
            )
        )
        add(
            fn(
                "scroll",
                "Scroll the current screen in a direction.",
                props = obj(
                    "direction" to prop("string", "up, down, left, or right"),
                    "amount" to prop("integer", "Scroll steps 1 to 3")
                ),
                required = listOf("direction")
            )
        )
        add(
            fn(
                "press_key",
                "Press a global navigation key.",
                props = obj("key" to prop("string", "back, home, or recents")),
                required = listOf("key")
            )
        )
        add(
            fn(
                "wait",
                "Wait briefly for the screen to finish loading and inspect again.",
                props = obj("ms" to prop("integer", "Milliseconds to wait (max 3000)")),
                required = listOf("ms")
            )
        )
        add(
            fn(
                "open_app",
                "Launch an installed Android app by display name or package.",
                props = obj("app_name" to prop("string", "App name such as YouTube, WhatsApp, Spotify")),
                required = listOf("app_name")
            )
        )
        add(
            fn(
                "open_url",
                "Open an http or https URL directly (including search URLs).",
                props = obj("url" to prop("string", "Full http or https URL")),
                required = listOf("url")
            )
        )
        add(
            fn(
                "media_control",
                "Control media playback.",
                props = obj("action" to prop("string", "play, pause, play_pause, next, previous, or stop")),
                required = listOf("action")
            )
        )
        add(
            fn(
                "set_volume",
                "Adjust media volume by percent or direction.",
                props = obj(
                    "percent" to prop("integer", "Target volume 0 to 100"),
                    "direction" to prop("string", "up, down, or mute")
                )
            )
        )
        add(
            fn(
                "set_flashlight",
                "Turn the device flashlight on or off.",
                props = obj("on" to prop("boolean", "True for on, false for off")),
                required = listOf("on")
            )
        )
        add(
            fn(
                "set_alarm",
                "Set an alarm for a 24-hour time.",
                props = obj(
                    "hour" to prop("integer", "Hour 0 to 23"),
                    "minute" to prop("integer", "Minute 0 to 59"),
                    "label" to prop("string", "Optional alarm label")
                ),
                required = listOf("hour", "minute")
            )
        )
        add(
            fn(
                "set_timer",
                "Start a countdown timer in seconds.",
                props = obj(
                    "seconds" to prop("integer", "Duration in seconds"),
                    "label" to prop("string", "Optional timer label")
                ),
                required = listOf("seconds")
            )
        )
        add(
            fn(
                "call_contact",
                "Call a contact by name.",
                props = obj(
                    "name" to prop("string", "Contact display name"),
                    "user_confirmed" to prop("boolean", "True after user confirms calling an uncalled contact")
                ),
                required = listOf("name")
            )
        )
        add(
            fn(
                "set_voice",
                "Switch Jarvis voice mid-conversation.",
                props = obj("name" to prop("string", "One of Aoede, Charon, Kore, Fenrir, Puck, Leda, Orus, Zephyr")),
                required = listOf("name")
            )
        )
        add(
            fn(
                "set_app_alias",
                "Save a custom spoken word or nickname for an installed app (e.g., alias 'mochy' -> target_app 'Spotify').",
                props = obj(
                    "alias" to prop("string", "Custom spoken word or nickname"),
                    "target_app" to prop("string", "Installed app display name")
                ),
                required = listOf("alias", "target_app")
            )
        )
        add(
            fn(
                "remove_app_alias",
                "Remove a previously saved custom app word or nickname.",
                props = obj("alias" to prop("string", "Custom word to remove")),
                required = listOf("alias")
            )
        )
        add(
            fn(
                "set_focus_mode",
                "Enable or disable Focus Mode (which blocks Instagram, adult content, games, and YouTube Shorts).",
                props = obj("enabled" to prop("boolean", "True to enable Focus Mode, false to disable")),
                required = listOf("enabled")
            )
        )
        add(
            fn(
                "set_user_name",
                "Save the user's preferred name and optional serious/focus title when they tell you what to call them.",
                props = obj(
                    "name" to prop("string", "User's preferred name"),
                    "serious_title" to prop("string", "Optional title for serious or focus tasks")
                ),
                required = listOf("name")
            )
        )
        add(
            fn(
                "run_termux_command",
                "Execute a validated Linux binary with structured arguments directly inside Termux (auto-chooses background output capture or foreground terminal).",
                props = obj(
                    "executable" to prop("string", "Linux binary name or Termux bin path (e.g. ls, pwd, mkdir, pkg, python3, cat, df, free, ps, rm). Never include shell operators."),
                    "arguments" to arrProp("Ordered list of individual CLI arguments, e.g. [\"-la\", \"projects\"]"),
                    "workdir" to prop("string", "Optional working directory (e.g. ~, projects, /sdcard/Download); defaults to current Termux working dir"),
                    "background" to prop("boolean", "Optional: true to capture stdout/stderr silently, false to open interactively in Termux window"),
                    "user_confirmed" to prop("boolean", "True only after user explicitly confirms a destructive or sensitive command")
                ),
                required = listOf("executable")
            )
        )
        add(
            fn(
                "change_termux_directory",
                "Change and remember the active Termux working directory for follow-up commands.",
                props = obj("path" to prop("string", "Directory path such as ~, .., projects, or /sdcard/Download")),
                required = listOf("path")
            )
        )
        add(fn("open_termux", "Open the Termux app window in foreground."))
        add(fn("get_termux_last_output", "Retrieve full real stdout, stderr, exit code, and working directory from the last Termux command."))
        add(fn("diagnose_termux", "Check Termux installation, RUN_COMMAND permission, and allow-external-apps connection status."))
        add(
            fn(
                "task_done",
                "Mark a phone control task as finished once verified on screen.",
                props = obj("summary" to prop("string", "Short plain-English summary of what was completed")),
                required = listOf("summary")
            )
        )
    }

    private fun fn(
        name: String,
        description: String,
        props: JsonObject? = null,
        required: List<String> = emptyList()
    ): JsonObject = JsonObject().apply {
        addProperty("name", name)
        addProperty("description", description)
        if (props != null) {
            add("parameters", JsonObject().apply {
                addProperty("type", "OBJECT")
                add("properties", props)
                if (required.isNotEmpty()) {
                    add("required", JsonArray().apply { required.forEach { add(it) } })
                }
            })
        }
    }

    private fun obj(vararg pairs: Pair<String, JsonObject>): JsonObject = JsonObject().apply {
        pairs.forEach { (k, v) -> add(k, v) }
    }

    private fun prop(type: String, description: String): JsonObject = JsonObject().apply {
        addProperty("type", type.uppercase())
        addProperty("description", description)
    }

    private fun arrProp(description: String): JsonObject = JsonObject().apply {
        addProperty("type", "ARRAY")
        addProperty("description", description)
        add("items", JsonObject().apply {
            addProperty("type", "STRING")
        })
    }
}
