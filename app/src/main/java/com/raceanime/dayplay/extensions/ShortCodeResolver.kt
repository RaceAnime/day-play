package com.raceanime.dayplay.extensions

/**
 * Resolves user-entered repository URLs, GitHub shorthands (`owner/repo`), `stremio://` links,
 * and registered short codes into concrete fetchable HTTP(S) URLs.
 */
object ShortCodeResolver {

    private val shortCodeAliases = mapOf(
        // Optional user-friendly protocol prefixes — never seeds piracy repos automatically.
        "echo-template" to "https://raw.githubusercontent.com/brahmkshatriya/echo-extension-template/main/README.md",
    )

    fun resolveCandidates(rawInput: String): List<String> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()

        // 1. Direct short code alias
        shortCodeAliases[trimmed.lowercase()]?.let { return listOf(it) }

        // 2. Stremio URI scheme
        if (trimmed.startsWith("stremio://", ignoreCase = true)) {
            val https = "https://" + trimmed.removePrefix("stremio://").removePrefix("STREMIO://")
            return listOf(https)
        }

        // 3. Full HTTP(S) URL
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return buildList {
                add(trimmed)
                // Convert GitHub blob URL to raw URL automatically
                if (trimmed.contains("github.com/") && trimmed.contains("/blob/")) {
                    add(trimmed.replace("github.com/", "raw.githubusercontent.com/").replace("/blob/", "/"))
                }
            }
        }

        // 4. GitHub shorthand `owner/repo`
        if (trimmed.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
            return listOf(
                "https://raw.githubusercontent.com/$trimmed/main/extensions.json",
                "https://raw.githubusercontent.com/$trimmed/main/repo.json",
                "https://raw.githubusercontent.com/$trimmed/main/index.json",
                "https://raw.githubusercontent.com/$trimmed/main/plugins.json",
                "https://raw.githubusercontent.com/$trimmed/main/manifest.json",
                "https://api.github.com/repos/$trimmed/releases",
            )
        }

        return listOf("https://$trimmed")
    }
}
