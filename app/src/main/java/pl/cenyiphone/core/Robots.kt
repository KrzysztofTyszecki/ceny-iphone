package pl.cenyiphone.core

import java.util.Locale

/**
 * Minimalny parser robots.txt (RFC 9309): grupy User-agent, Allow/Disallow z wzorcami „*" i „$",
 * wygrywa najdłuższe dopasowanie, przy remisie – Allow.
 */
class RobotsRules internal constructor(private val rules: List<Rule>) {

    internal data class Rule(val allow: Boolean, val pattern: String, val regex: Regex)

    /** @param pathAndQuery np. "/products/x.html?y=1" */
    fun allows(pathAndQuery: String): Boolean {
        var best: Rule? = null
        for (r in rules) {
            if (!r.regex.containsMatchIn(pathAndQuery)) continue
            val b = best
            if (b == null || r.pattern.length > b.pattern.length || (r.pattern.length == b.pattern.length && r.allow)) best = r
        }
        return best?.allow ?: true
    }

    companion object {
        val ALLOW_ALL = RobotsRules(emptyList())
    }
}

object Robots {

    /** @param agentToken nazwa automatu bez wersji, np. "cenyiphone" */
    fun parse(text: String, agentToken: String): RobotsRules {
        data class Group(val agents: MutableList<String> = mutableListOf(), val rules: MutableList<RobotsRules.Rule> = mutableListOf())

        val groups = mutableListOf<Group>()
        var current: Group? = null
        var lastWasAgent = false
        for (rawLine in text.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val field = line.substring(0, idx).trim().lowercase(Locale.ROOT)
            val value = line.substring(idx + 1).trim()
            when (field) {
                "user-agent" -> {
                    if (current == null || !lastWasAgent) current = Group().also { groups += it }
                    current.agents += value.lowercase(Locale.ROOT)
                    lastWasAgent = true
                }
                "allow", "disallow" -> {
                    lastWasAgent = false
                    val g = current ?: continue
                    if (value.isEmpty()) continue // pusty Disallow = brak ograniczeń
                    g.rules += RobotsRules.Rule(field == "allow", value, toRegex(value))
                }
                else -> lastWasAgent = false
            }
        }
        val token = agentToken.lowercase(Locale.ROOT)
        val specific = groups.filter { g -> g.agents.any { it != "*" && token.startsWith(it.substringBefore('/')) } }
        val chosen = specific.ifEmpty { groups.filter { "*" in it.agents } }
        return RobotsRules(chosen.flatMap { it.rules })
    }

    private fun toRegex(pattern: String): Regex {
        val anchored = pattern.endsWith("$")
        val body = if (anchored) pattern.dropLast(1) else pattern
        val sb = StringBuilder("^")
        for (part in body.split('*').withIndex()) {
            if (part.index > 0) sb.append(".*")
            sb.append(Regex.escape(part.value))
        }
        if (anchored) sb.append("$")
        return Regex(sb.toString())
    }
}
