package com.jarvis.assistant.termux

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class ParsedNaturalCommand(
    val executable: String,
    val arguments: List<String> = emptyList(),
    val workdir: String? = null,
    val foregroundHint: Boolean = false
)

/**
 * Resolves raw Linux CLI commands and Hindi / Hinglish / English natural-language instructions
 * into structured Termux commands locally offline (zero internet required), with an optional
 * Gemini structured fallback for complex multi-clause prompts when an API key & network exist.
 */
object TermuxNaturalLanguageParser {

    private val DIRECT_CLI_HEADS = setOf(
        "cd", "ls", "pwd", "mkdir", "rmdir", "touch", "cp", "mv", "rm", "chmod", "chown",
        "cat", "head", "tail", "grep", "find", "df", "free", "ps", "top", "htop",
        "uname", "whoami", "id", "echo", "date", "du", "stat", "which", "env", "printenv",
        "wc", "sort", "uniq", "tar", "unzip", "zip", "ip", "ping", "clear",
        "pkg", "apt", "pip", "pip3", "python", "python3", "node", "npm", "git",
        "curl", "wget", "nano", "vim", "vi", "less", "man", "sh", "bash",
        "termux-info", "termux-battery-status", "termux-clipboard-get", "termux-reload-settings"
    )

    private val HINDI_TO_ROMAN_MAP = listOf(
        "टर्मक्स" to "termux",
        "फ़ाइलें" to "files",
        "फाइलें" to "files",
        "फ़ाइल" to "file",
        "फाइल" to "file",
        "फ़ोल्डर" to "folder",
        "फोल्डर" to "folder",
        "डायरेक्टरी" to "directory",
        "पैकेज" to "package",
        "पैकेजेस" to "packages",
        "दिखाओ" to "dikhao",
        "बताओ" to "batao",
        "खोलो" to "kholo",
        "बनाओ" to "banao",
        "डिलीट" to "delete",
        "हटाओ" to "hatao",
        "जाओ" to "jao",
        "पढ़ो" to "padho",
        "चेक" to "check",
        "इंस्टॉल" to "install",
        "अनइंस्टॉल" to "uninstall",
        "मेमोरी" to "memory",
        "स्टोरेज" to "storage",
        "प्रोसेस" to "process",
        "बैटरी" to "battery",
        "कहाँ" to "kahan",
        "कहां" to "kahan",
        "अंदर" to "andar"
    )

    fun parseLocal(rawInput: String): ParsedNaturalCommand? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        // 1. Check direct Linux command syntax first
        val tokens = TermuxCommandValidator.tokenizeCli(trimmed)
        if (!tokens.isNullOrEmpty()) {
            val head = tokens.first()
            val headLower = head.lowercase()
            if (headLower in DIRECT_CLI_HEADS || head.startsWith("/data/data/com.termux/") || head.startsWith("/system/bin/")) {
                return ParsedNaturalCommand(
                    executable = head,
                    arguments = tokens.drop(1)
                )
            }
        }

        // 2. Normalize Hindi / Hinglish / English phrasing
        var norm = trimmed.lowercase()
        for ((hi, rom) in HINDI_TO_ROMAN_MAP) {
            norm = norm.replace(hi, " $rom ")
        }
        norm = norm.replace(Regex("\\s+"), " ").trim()

        val wantsForeground = norm.contains("foreground") ||
            norm.contains("in termux window") ||
            norm.contains("open termux and") ||
            norm.contains("show inside termux") ||
            norm.contains("termux me dikhao") ||
            norm.contains("termux mein dikhao")

        // Open Termux itself
        if ((norm == "termux" || norm.contains("open termux") || norm.contains("launch termux") ||
                norm.contains("termux kholo") || norm.contains("termux chalu") || norm.contains("start termux")) &&
            !norm.contains(" and ") && !norm.contains(" aur ")
        ) {
            return ParsedNaturalCommand(executable = "open_termux", foregroundHint = true)
        }

        // Current working directory (pwd)
        if (norm.contains("current directory") || norm.contains("working directory") ||
            norm.contains("where am i") || norm.contains("kahan hoon") ||
            norm.contains("kahan hu") || norm.contains("konsa folder") || norm.contains("kaunsa folder")
        ) {
            return ParsedNaturalCommand(executable = "pwd")
        }

        // Installed packages
        if ((norm.contains("package") || norm.contains("packages") || norm.contains("pkg")) &&
            (norm.contains("installed") || norm.contains("list") || norm.contains("check") ||
                norm.contains("dikhao") || norm.contains("batao") || norm.contains("kaun"))
        ) {
            return ParsedNaturalCommand(executable = "pkg", arguments = listOf("list-installed"))
        }

        // Search package
        Regex("""(?:search|find|dhundo|khojo)\s+(?:package|pkg)?\s*([a-zA-Z0-9._+-]+)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "pkg", arguments = listOf("search", m.groupValues[1]))
        }

        // Install package
        Regex("""(?:install|lagao)\s+(?:package|pkg)?\s*([a-zA-Z0-9._+-]+)""").find(norm)?.let { m ->
            val pkgName = m.groupValues[1]
            if (pkgName !in setOf("hai", "kya", "karo", "kar", "packages", "package")) {
                return ParsedNaturalCommand(executable = "pkg", arguments = listOf("install", "-y", pkgName))
            }
        }

        // Uninstall / remove package
        Regex("""(?:uninstall|remove|hatao)\s+(?:package|pkg)\s+([a-zA-Z0-9._+-]+)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "pkg", arguments = listOf("uninstall", "-y", m.groupValues[1]))
        }

        // Change directory / navigate
        if (norm.contains("parent folder") || norm.contains("wapas") || norm.contains("go back") || norm.contains("up directory")) {
            return ParsedNaturalCommand(executable = "cd", arguments = listOf(".."))
        }
        if (norm.contains("home folder") && (norm.contains("jao") || norm.contains("go to") || norm.contains("switch"))) {
            return ParsedNaturalCommand(executable = "cd", arguments = listOf("~"))
        }
        Regex("""(?:go to|cd|switch to|enter|open directory|open folder)\s+(?:folder\s+|directory\s+)?([a-zA-Z0-9._/~-]+)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "cd", arguments = listOf(m.groupValues[1]))
        }
        Regex("""([a-zA-Z0-9._/~-]+)\s+(?:folder\s+|directory\s+)?(?:ke andar jao|mein jao|me jao)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "cd", arguments = listOf(m.groupValues[1]))
        }

        // Create directory (Hindi/Hinglish/English)
        Regex("""([a-zA-Z0-9._/-]+)\s+(?:naam ka\s+)?(?:naya\s+|new\s+)?(?:folder|directory|dir)\s+(?:banao|banado|create|make)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "mkdir", arguments = listOf("-p", m.groupValues[1]))
        }
        Regex("""(?:create|make|banao)\s+(?:a\s+)?(?:new\s+)?(?:folder|directory|dir)\s+(?:named\s+|called\s+)?([a-zA-Z0-9._/-]+)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "mkdir", arguments = listOf("-p", m.groupValues[1]))
        }

        // Create file
        Regex("""([a-zA-Z0-9._/-]+)\s+(?:naam ki\s+)?file\s+(?:banao|create|touch)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "touch", arguments = listOf(m.groupValues[1]))
        }
        Regex("""(?:create|make|touch)\s+(?:a\s+)?(?:new\s+)?file\s+(?:named\s+)?([a-zA-Z0-9._/-]+)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "touch", arguments = listOf(m.groupValues[1]))
        }

        // Delete file/folder (flagged by validator for confirmation)
        Regex("""(?:delete|remove|erase)\s+(?:file\s+|folder\s+|directory\s+)?([a-zA-Z0-9._/-]+)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "rm", arguments = listOf("-r", m.groupValues[1]))
        }
        Regex("""([a-zA-Z0-9._/-]+)\s+(?:file\s+|folder\s+)?(?:delete karo|hatao|mita do)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "rm", arguments = listOf("-r", m.groupValues[1]))
        }

        // List files
        if (norm.contains("list") || norm.contains("files") || norm.contains("file ") ||
            norm.contains("folder mein kya") || norm.contains("folder me kya") ||
            norm.contains("dikhao") && (norm.contains("folder") || norm.contains("directory") || norm.contains("home") || norm.contains("downloads"))
        ) {
            val dirArg = when {
                norm.contains("downloads") || norm.contains("download") -> "/sdcard/Download"
                norm.contains("home") -> "~"
                else -> {
                    val pathMatch = Regex("""(?:in|inside|of)\s+([a-zA-Z0-9._/~-]+)""").find(norm)?.groupValues?.get(1)
                    pathMatch?.takeIf { it !in setOf("my", "the", "this", "current", "termux") }
                }
            }
            val args = if (dirArg != null) listOf("-la", dirArg) else listOf("-la")
            return ParsedNaturalCommand(executable = "ls", arguments = args, foregroundHint = wantsForeground)
        }

        // Read file
        Regex("""(?:read|show|cat|padho)\s+(?:file\s+)?([a-zA-Z0-9._/~-]+\.[a-zA-Z0-9]+)""").find(norm)?.let { m ->
            return ParsedNaturalCommand(executable = "head", arguments = listOf("-n", "80", m.groupValues[1]))
        }

        // Storage / Memory / Processes / System / IP / Battery
        if (norm.contains("storage") || norm.contains("disk") || norm.contains("space") || norm.contains("jagah")) {
            return ParsedNaturalCommand(executable = "df", arguments = listOf("-h"), foregroundHint = wantsForeground)
        }
        if (norm.contains("memory") || norm.contains("ram")) {
            return ParsedNaturalCommand(executable = "free", arguments = listOf("-h"), foregroundHint = wantsForeground)
        }
        if (norm.contains("process") || norm.contains("running") || norm.contains("chal raha")) {
            return ParsedNaturalCommand(executable = "ps", arguments = listOf("-ef"), foregroundHint = wantsForeground)
        }
        if (norm.contains("system info") || norm.contains("kernel") || norm.contains("architecture") || norm.contains("os version")) {
            return ParsedNaturalCommand(executable = "uname", arguments = listOf("-a"), foregroundHint = wantsForeground)
        }
        if (norm.contains("ip address") || norm.contains("network info") || norm.contains("wifi ip")) {
            return ParsedNaturalCommand(executable = "ip", arguments = listOf("addr"), foregroundHint = wantsForeground)
        }
        if (norm.contains("battery")) {
            return ParsedNaturalCommand(executable = "termux-battery-status")
        }

        // Version checks
        for (tool in listOf("python3", "python", "node", "npm", "git", "pip")) {
            if (norm.contains(tool) && (norm.contains("version") || norm.contains("check") || norm.contains("installed") || norm.contains("hai kya"))) {
                val bin = if (tool == "python") "python3" else tool
                return ParsedNaturalCommand(executable = bin, arguments = listOf("--version"))
            }
        }

        return null
    }

    /**
     * Optional online translation via Gemini Flash when offline parser cannot match a complex
     * Hindi/Hinglish/English request AND an API key + network are available.
     * Result is ALWAYS verified by TermuxCommandValidator before running.
     */
    fun translateOnlineIfAvailable(
        apiKey: String,
        rawInput: String,
        currentWorkdir: String
    ): ParsedNaturalCommand? {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) return null

        val prompt = """Convert the user's Hindi, Hinglish, or English instruction into a single structured Linux command for Termux on Android.
Current working directory: $currentWorkdir
Rules:
- Return ONLY JSON: {"executable":"<binary or cd or open_termux>","arguments":["arg1","arg2"],"workdir":"<optional dir>","foreground":false}
- NEVER use shell chaining (;, &&, ||, |, backticks, >). Put flags/args inside arguments array.
- If the request is ambiguous or conversational and not a Linux command, return {"executable":""}.
User instruction: $rawInput"""

        val payload = JsonObject().apply {
            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply { addProperty("text", prompt) })
                    })
                })
            })
            add("generationConfig", JsonObject().apply {
                addProperty("responseMimeType", "application/json")
                addProperty("temperature", 0.1)
            })
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()

        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$cleanKey")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val text = JsonParser.parseString(body).asJsonObject
                    .getAsJsonArray("candidates")?.firstOrNull()?.asJsonObject
                    ?.getAsJsonObject("content")?.getAsJsonArray("parts")?.firstOrNull()?.asJsonObject
                    ?.get("text")?.asString ?: return null

                val obj = JsonParser.parseString(text).asJsonObject
                val exec = obj.get("executable")?.asString?.trim().orEmpty()
                if (exec.isEmpty()) return null
                val args = obj.getAsJsonArray("arguments")?.mapNotNull {
                    runCatching { it.asString }.getOrNull()
                } ?: emptyList()
                val wd = obj.get("workdir")?.asString?.takeIf { it.isNotBlank() }
                val fg = obj.get("foreground")?.asBoolean ?: false
                ParsedNaturalCommand(
                    executable = exec,
                    arguments = args,
                    workdir = wd,
                    foregroundHint = fg
                )
            }
        }.getOrNull()
    }
}
