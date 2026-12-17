package com.jarvis.assistant.tools

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ConcurrentHashMap

enum class FocusBlockCategory(
    val shortLabel: String,
    val hintMessage: String
) {
    INSTAGRAM(
        "instagram",
        "Instagram is locked while Focus Mode is active."
    ),
    ADULT_CONTENT(
        "adult content",
        "Adult and pornographic content is blocked while Focus Mode is active."
    ),
    GAME(
        "games",
        "Games are blocked while Focus Mode is active."
    ),
    YOUTUBE_SHORTS(
        "youtube shorts",
        "YouTube Shorts is blocked while Focus Mode is active."
    )
}

/**
 * Enforces Focus Mode restrictions against Instagram, adult/porn content,
 * installed games, and YouTube Shorts across both voice commands and live screen activity.
 */
object FocusGuard {

    private val gamePackageCache = ConcurrentHashMap<String, Boolean>()

    private val INSTAGRAM_PACKAGES = setOf(
        "com.instagram.android",
        "com.instagram.lite"
    )

    private val YOUTUBE_PACKAGES = setOf(
        "com.google.android.youtube",
        "app.revanced.android.youtube",
        "com.vanced.android.youtube",
        "app.rvx.android.youtube"
    )

    private val GAME_PACKAGE_HINTS = listOf(
        "com.supercell.", "com.tencent.ig", "com.pubg.", "com.activision.",
        "com.dts.freefire", "com.roblox.", "com.mojang.minecraft", "com.kiloo.",
        "com.imangi.", "com.ea.game", "com.gameloft.", "com.king.", "com.miniclip.",
        "com.mihoyo.", "com.hoyoverse.", "com.riotgames.", "com.innersloth.",
        "com.playrix.", "com.rovio.", "com.zynga.", "com.outfit7.", "com.voodoo.",
        "com.epicgames.", "com.krafton.", "com.netease.", "com.bandainamcoent.",
        "com.square_enix.", "com.nexon.", "com.kabam.", "com.nintendo.",
        "com.garena.", "com.chess", "com.ludo"
    )

    private val GAME_NAME_KEYWORDS = listOf(
        "bgmi", "pubg", "free fire", "freefire", "roblox", "minecraft",
        "clash of clans", "clash royale", "brawl stars", "valorant",
        "call of duty", "cod mobile", "genshin", "subway surfers",
        "temple run", "candy crush", "ludo king", "among us", "fortnite",
        "mobile legends", "efootball", "fifa", "fc mobile", "dream11"
    )

    private val ADULT_DOMAINS_AND_BRANDS = listOf(
        "pornhub", "xvideos", "xnxx", "xhamster", "redtube", "youporn",
        "brazzers", "onlyfans", "chaturbate", "spankbang", "eporner",
        "tube8", "rule34", "nhentai", "hentai", "hanime", "beeg",
        "cam4", "stripchat", "bongacams", "livejasmin", "motherless",
        "txxx", "hqporner", "daftsex", "javhd", "missav", "porn",
        "xxnx", "sexvideos", "fapello", "simpcity", "coomer", "kemono",
        "literotica", "tnaflix", "drtuber", "xtube", "sunporno", "keezmovies"
    )

    private val ADULT_WORD_REGEX = Regex("""\b(porn|porno|pornography|xxx|nsfw|hentai|nude|nudes|sex\s+video|adult\s+video|camgirl)\b""")

    private val SYSTEM_SAFE_PREFIXES = listOf(
        "com.android.systemui",
        "com.android.settings",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller"
    )

    fun checkAppOrName(context: Context, packageOrName: String?): FocusBlockCategory? {
        val raw = packageOrName?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val norm = raw.lowercase()

        if (norm in INSTAGRAM_PACKAGES ||
            norm == "instagram" ||
            norm == "insta" ||
            norm == "ig" ||
            norm.contains("instagram")
        ) {
            return FocusBlockCategory.INSTAGRAM
        }

        if (norm.contains("youtube shorts") || norm.contains("yt shorts") || norm == "shorts") {
            return FocusBlockCategory.YOUTUBE_SHORTS
        }

        if (containsAdultSignal(norm)) {
            return FocusBlockCategory.ADULT_CONTENT
        }

        if (isGamePackage(context, norm) || GAME_NAME_KEYWORDS.any { norm.contains(it) }) {
            return FocusBlockCategory.GAME
        }

        return null
    }

    fun checkUrl(url: String?): FocusBlockCategory? {
        val norm = url?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return null
        if (norm.contains("instagram.com") || norm.contains("instagr.am")) {
            return FocusBlockCategory.INSTAGRAM
        }
        if (norm.contains("youtube.com/shorts") || norm.contains("youtu.be/shorts")) {
            return FocusBlockCategory.YOUTUBE_SHORTS
        }
        if (containsAdultSignal(norm)) {
            return FocusBlockCategory.ADULT_CONTENT
        }
        return null
    }

    fun checkTextInput(text: String?): FocusBlockCategory? {
        val norm = text?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return null
        if (containsAdultSignal(norm)) {
            return FocusBlockCategory.ADULT_CONTENT
        }
        if (norm.contains("youtube.com/shorts")) {
            return FocusBlockCategory.YOUTUBE_SHORTS
        }
        if (norm.contains("instagram.com")) {
            return FocusBlockCategory.INSTAGRAM
        }
        return null
    }

    fun checkActiveScreen(
        context: Context,
        root: AccessibilityNodeInfo?
    ): FocusBlockCategory? {
        if (root == null) return null
        val pkg = root.packageName?.toString()?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return null

        // Never lock out Jarvis itself, System UI, Settings, or standard Launchers.
        if (pkg == context.packageName.lowercase()) return null
        if (SYSTEM_SAFE_PREFIXES.any { pkg.startsWith(it) }) return null
        if (pkg.contains("launcher")) return null

        if (pkg in INSTAGRAM_PACKAGES || pkg.contains("instagram")) {
            return FocusBlockCategory.INSTAGRAM
        }

        if (isGamePackage(context, pkg)) {
            return FocusBlockCategory.GAME
        }

        if (pkg in YOUTUBE_PACKAGES) {
            return if (detectYoutubeShortsUi(root)) FocusBlockCategory.YOUTUBE_SHORTS else null
        }

        // Inspect visible nodes in browsers / WebViews / general apps for porn, IG web, or YT Shorts web.
        return scanNodesForWebOrContentBlock(root)
    }

    private fun isGamePackage(context: Context, packageName: String): Boolean {
        if (!packageName.contains('.')) return false
        gamePackageCache[packageName]?.let { return it }

        val detected = runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            @Suppress("DEPRECATION")
            val legacyGame = (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
            val catGame = info.category == ApplicationInfo.CATEGORY_GAME
            legacyGame || catGame
        }.getOrDefault(false) || GAME_PACKAGE_HINTS.any { packageName.startsWith(it) }

        gamePackageCache[packageName] = detected
        return detected
    }

    private fun detectYoutubeShortsUi(root: AccessibilityNodeInfo): Boolean {
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?): Boolean {
            if (node == null || visited >= 95) return false
            if (!node.isVisibleToUser) return false
            visited++

            val id = node.viewIdResourceName?.lowercase().orEmpty()
            if (id.contains("reel_watch") ||
                id.contains("reel_player") ||
                id.contains("shorts_player") ||
                id.contains("shorts_container") ||
                id.contains("reel_recycler") ||
                id.contains("shorts_video")
            ) {
                return true
            }

            val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            if ((text == "shorts" || desc == "shorts") && node.isSelected) {
                return true
            }
            if (id.contains("pivot_bar") && node.isSelected && (text.contains("shorts") || desc.contains("shorts"))) {
                return true
            }

            for (i in 0 until node.childCount) {
                if (walk(node.getChild(i))) return true
            }
            return false
        }
        return walk(root)
    }

    private fun scanNodesForWebOrContentBlock(root: AccessibilityNodeInfo): FocusBlockCategory? {
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?): FocusBlockCategory? {
            if (node == null || visited >= 75) return null
            if (!node.isVisibleToUser) return null
            visited++

            val id = node.viewIdResourceName?.lowercase().orEmpty()
            val isAddressBar = id.contains("url") || id.contains("address") || id.contains("omnibox") || id.contains("location")
            val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()

            if (isAddressBar && text.isNotEmpty()) {
                checkUrl(text)?.let { return it }
                if (containsAdultSignal(text)) return FocusBlockCategory.ADULT_CONTENT
            }

            if (text.isNotEmpty()) {
                if (text.contains("youtube.com/shorts")) return FocusBlockCategory.YOUTUBE_SHORTS
                if (text.contains("instagram.com")) return FocusBlockCategory.INSTAGRAM
                if (containsAdultSignal(text)) return FocusBlockCategory.ADULT_CONTENT
            }
            if (desc.isNotEmpty()) {
                if (desc.contains("youtube.com/shorts")) return FocusBlockCategory.YOUTUBE_SHORTS
                if (desc.contains("instagram.com")) return FocusBlockCategory.INSTAGRAM
                if (containsAdultSignal(desc)) return FocusBlockCategory.ADULT_CONTENT
            }

            for (i in 0 until node.childCount) {
                walk(node.getChild(i))?.let { return it }
            }
            return null
        }
        return walk(root)
    }

    private fun containsAdultSignal(text: String): Boolean {
        if (ADULT_DOMAINS_AND_BRANDS.any { kw ->
                text.contains("$kw.") ||
                    text.contains("/$kw") ||
                    Regex("""\b${Regex.escape(kw)}\b""").containsMatchIn(text)
            }
        ) {
            return true
        }
        return ADULT_WORD_REGEX.containsMatchIn(text)
    }
}
