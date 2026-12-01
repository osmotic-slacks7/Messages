package org.fossify.messages.helpers

/**
 * Parses SMS "tapback" style reactions such as `Liked “See you at 8”` (sent by iPhones and by
 * Google Messages when the other side can't receive RCS reactions) and works out which message
 * they refer to, so they can be shown as an emoji on that message instead of as a separate text.
 *
 * Only the English wording is recognised.
 */
object MessageReactions {

    const val LOVE = "❤️"
    const val LIKE = "👍"
    const val DISLIKE = "👎"
    const val LAUGH = "😂"
    const val EMPHASIZE = "‼️"
    const val QUESTION = "❓"

    /** Emoji offered when the user sends a reaction, in display order. */
    val SENDABLE = listOf(LOVE, LIKE, DISLIKE, LAUGH, EMPHASIZE, QUESTION)

    private val ADD_VERBS = linkedMapOf(
        "Loved" to LOVE,
        "Liked" to LIKE,
        "Disliked" to DISLIKE,
        "Laughed at" to LAUGH,
        "Emphasized" to EMPHASIZE,
        "Emphasised" to EMPHASIZE,
        "Questioned" to QUESTION,
    )

    private val REMOVE_NOUNS = linkedMapOf(
        "a heart" to LOVE,
        "a like" to LIKE,
        "a dislike" to DISLIKE,
        "a laugh" to LAUGH,
        "an exclamation" to EMPHASIZE,
        "an exclamation point" to EMPHASIZE,
        "a question mark" to QUESTION,
    )

    private val MEDIA_TARGETS = setOf(
        "an image", "a photo", "a picture", "a video", "a movie", "a gif", "an attachment",
        "an audio message", "a sticker", "a contact", "a file",
    )

    private const val MIN_REACTION_LENGTH = 8
    private const val MIN_TRUNCATED_PREFIX_LENGTH = 3
    private const val ASCII_ELLIPSIS = "..."

    private const val QUOTE_OPEN = "[“\"]"
    private const val QUOTE_CLOSE = "[”\"]"
    private val TARGET = "(?:$QUOTE_OPEN(.+)$QUOTE_CLOSE|(${MEDIA_TARGETS.joinToString("|") { Regex.escape(it) }}))"

    private val ADD_REGEX = Regex(
        "^(${ADD_VERBS.keys.joinToString("|") { Regex.escape(it) }}) $TARGET$",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val REACTED_REGEX = Regex(
        "^Reacted (\\S{1,16}) to $TARGET$",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val REMOVE_REGEX = Regex(
        "^Removed (.{1,24}?) from $TARGET$",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    data class ParsedReaction(
        val emoji: String,
        val isRemoval: Boolean,
        /** The quoted text of the message reacted to, or null when it targets an attachment. */
        val targetText: String?,
    )

    fun parse(body: String): ParsedReaction? {
        val text = body.trim()
        if (text.length < MIN_REACTION_LENGTH) return null
        return parseTapback(text) ?: parseCustomEmoji(text) ?: parseRemoval(text)
    }

    private fun parseTapback(text: String): ParsedReaction? {
        val match = ADD_REGEX.matchEntire(text) ?: return null
        val verb = ADD_VERBS.entries.first { it.key.equals(match.groupValues[1], ignoreCase = true) }
        return ParsedReaction(verb.value, false, quotedOrNull(match.groupValues[2]))
    }

    private fun parseCustomEmoji(text: String): ParsedReaction? {
        val match = REACTED_REGEX.matchEntire(text) ?: return null
        val emoji = match.groupValues[1].takeIf { isEmojiToken(it) } ?: return null
        return ParsedReaction(emoji, false, quotedOrNull(match.groupValues[2]))
    }

    private fun parseRemoval(text: String): ParsedReaction? {
        val match = REMOVE_REGEX.matchEntire(text) ?: return null
        val what = match.groupValues[1]
        val emoji = REMOVE_NOUNS.entries.firstOrNull { it.key.equals(what, ignoreCase = true) }?.value
            ?: what.takeIf { isEmojiToken(it) }
            ?: return null
        return ParsedReaction(emoji, true, quotedOrNull(match.groupValues[2]))
    }

    /** Builds the text sent for a reaction, in the format iPhones and Google Messages understand. */
    fun buildReactionText(emoji: String, targetBody: String): String {
        val verb = ADD_VERBS.entries.firstOrNull { it.value == emoji }?.key
        val quoted = "“${targetBody.trim()}”"
        return if (verb != null) "$verb $quoted" else "Reacted $emoji to $quoted"
    }

    /** The subset of a message the matcher needs. Kept free of Android types so it can be unit tested. */
    data class Item(
        val key: Long,
        val body: String,
        val reactorKey: String,
        val hasAttachment: Boolean,
        /** False for messages that must stay visible even if they look like a reaction, such as failed sends. */
        val canBeReaction: Boolean,
    )

    data class Reaction(val emoji: String, val reactorKey: String)

    data class Result(
        /** Keys of reaction messages that were matched to a target and should be hidden. */
        val consumedKeys: Set<Long>,
        /** Reactions per target message key, in the order they were first added. */
        val reactions: Map<Long, List<Reaction>>,
    )

    /**
     * Resolves reactions in [items], which must be sorted oldest first. A reaction whose target
     * can't be found is left alone so the original text is still shown.
     */
    fun resolve(items: List<Item>): Result {
        val consumed = HashSet<Long>()
        // target key -> (reactor key -> emoji), one reaction per person per message like iMessage/RCS
        val state = LinkedHashMap<Long, LinkedHashMap<String, String>>()

        items.forEachIndexed { index, item ->
            if (!item.canBeReaction) return@forEachIndexed
            val parsed = parse(item.body) ?: return@forEachIndexed
            val target = findTarget(items, index, parsed.targetText, consumed) ?: return@forEachIndexed

            consumed.add(item.key)
            val reactors = state.getOrPut(target.key) { LinkedHashMap() }
            if (parsed.isRemoval) {
                if (reactors[item.reactorKey] == parsed.emoji) {
                    reactors.remove(item.reactorKey)
                }
            } else {
                reactors.remove(item.reactorKey)
                reactors[item.reactorKey] = parsed.emoji
            }
        }

        val reactions = state
            .filterValues { it.isNotEmpty() }
            .mapValues { (_, reactors) -> reactors.map { Reaction(it.value, it.key) } }
        return Result(consumed, reactions)
    }

    /** Groups reactions into display text, e.g. "❤️ 👍2". */
    fun formatForDisplay(reactions: List<Reaction>): String {
        return reactions
            .groupingBy { it.emoji }
            .eachCount()
            .entries
            .joinToString(" ") { (emoji, count) -> if (count > 1) "$emoji$count" else emoji }
    }

    private fun findTarget(items: List<Item>, reactionIndex: Int, targetText: String?, consumed: Set<Long>): Item? {
        val candidates = (reactionIndex - 1 downTo 0)
            .asSequence()
            .map { items[it] }
            .filter { it.key !in consumed }

        if (targetText == null) {
            return candidates.firstOrNull { it.hasAttachment }
        }

        val wanted = normalize(targetText)
        // iPhones shorten long messages, e.g. Liked “This is a really long mess…”
        val truncatedPrefix = when {
            wanted.endsWith("…") -> wanted.dropLast(1).trimEnd()
            wanted.endsWith("...") -> wanted.dropLast(ASCII_ELLIPSIS.length).trimEnd()
            else -> null
        }?.takeIf { it.length >= MIN_TRUNCATED_PREFIX_LENGTH }

        return when {
            wanted.isEmpty() -> null
            else -> candidates.firstOrNull { normalize(it.body) == wanted }
                ?: truncatedPrefix?.let { prefix -> candidates.firstOrNull { normalize(it.body).startsWith(prefix) } }
        }
    }

    private fun quotedOrNull(value: String) = value.takeIf { it.isNotEmpty() }

    private fun normalize(text: String): String {
        return text
            .replace('‘', '\'').replace('’', '\'')
            .replace('“', '"').replace('”', '"')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun isEmojiToken(token: String): Boolean {
        return token.isNotEmpty() && token.none { it.isLetterOrDigit() || it.isWhitespace() }
    }
}
