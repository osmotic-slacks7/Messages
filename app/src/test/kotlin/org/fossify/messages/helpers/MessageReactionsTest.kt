package org.fossify.messages.helpers

import org.fossify.messages.helpers.MessageReactions as R
import org.fossify.messages.helpers.MessageReactions.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageReactionsTest {
    private fun item(k: Long, body: String, who: String = "bob", att: Boolean = false, can: Boolean = true) =
        Item(k, body, who, att, can)

    @Test
    fun parse() {
        assertEquals(R.ParsedReaction("👍", false, "See you at 8"), R.parse("Liked “See you at 8”"))
        assertEquals(R.ParsedReaction("😂", false, "lol"), R.parse("Laughed at \"lol\""))
        assertEquals(R.ParsedReaction("❤️", true, "hi"), R.parse("Removed a heart from “hi”"))
        assertEquals(R.ParsedReaction("🥰", false, "hi"), R.parse("Reacted 🥰 to “hi”"))
        assertEquals(R.ParsedReaction("🥰", true, "came from home"), R.parse("Removed 🥰 from “came from home”"))
        assertEquals(R.ParsedReaction("❤️", false, null), R.parse("Loved an image"))
        assertEquals(R.ParsedReaction("‼️", false, null), R.parse("Emphasized a GIF"))
        assertNull(R.parse("Liked “Dune” a lot"))
        assertNull(R.parse("Reacted badly to “news”"))
        assertNull(R.parse("Removed the dog from “house”"))
        assertNull(R.parse("hello"))
    }

    @Test
    fun resolve() {
        val items = listOf(
            item(1, "See you at 8", who = "me"),
            item(2, "Ok"),
            item(3, "Liked “See you at 8”"),
            item(4, "Loved “See you at 8”", who = "me"),
            item(5, "Laughed at “This is a really long mess…”"),
            item(6, "This is a really long message that keeps going", who = "me"),
            item(7, "Laughed at “This is a really long mess…”"),
            item(8, "Liked “nonexistent”"),
            item(9, "Liked “Ok”", can = false),
        )
        val r = R.resolve(items)
        assertEquals(setOf(3L, 4L, 7L), r.consumedKeys)
        assertEquals(listOf(R.Reaction("👍", "bob"), R.Reaction("❤️", "me")), r.reactions[1])
        assertEquals(listOf(R.Reaction("😂", "bob")), r.reactions[6])
        assertEquals("👍 ❤️", R.formatForDisplay(r.reactions[1]!!))
    }

    @Test
    fun replaceAndRemove() {
        val r = R.resolve(listOf(
            item(1, "hi", who = "me"),
            item(2, "Liked “hi”"),
            item(3, "Loved “hi”"),
            item(4, "Liked “hi”", who = "carol"),
            item(10, "yo", who = "me"), item(11, "Liked “yo”"), item(12, "Removed a like from “yo”"),
        ))
        assertEquals(listOf(R.Reaction("❤️", "bob"), R.Reaction("👍", "carol")), r.reactions[1])
        assertNull(r.reactions[10])
        assertEquals(setOf(2L, 3L, 4L, 11L, 12L), r.consumedKeys)
    }

    @Test
    fun media() {
        val r = R.resolve(listOf(item(1, "", att = true), item(2, "nice"), item(3, "Loved an image")))
        assertEquals(listOf(R.Reaction("❤️", "bob")), r.reactions[1])
    }

    @Test
    fun counts() {
        val reactions = listOf(R.Reaction("👍", "a"), R.Reaction("😂", "b"), R.Reaction("👍", "c"))
        assertEquals("👍2 😂", R.formatForDisplay(reactions))
    }

    @Test
    fun build() {
        assertEquals("Liked “hi there”", R.buildReactionText("👍", " hi there "))
        assertEquals("Reacted 🥰 to “hi”", R.buildReactionText("🥰", "hi"))
        for (e in R.SENDABLE) { val p = R.parse(R.buildReactionText(e, "x y")); assertEquals(e, p?.emoji) }
    }
}
