package com.keepplus.app

import com.keepplus.app.text.Checklist
import com.keepplus.app.text.WikiLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WikiLinksTest {
    @Test fun findsPlainAndAliasedLinks() {
        val links = WikiLinks.find("See [[Trip plan]] and [[Budget|the numbers]].")
        assertEquals(listOf("Trip plan" to "Trip plan", "Budget" to "the numbers"), links.map { it.target to it.label })
    }

    @Test fun ignoresThingsThatAreNotLinks() {
        for (text in listOf("[[]]", "[[ ]]", "[a]", "[[open", "[[a\nb]]", "[[a]")) {
            assertEquals(text, emptyList<Any>(), WikiLinks.find(text))
        }
    }

    @Test fun keysIgnoreCaseSpacingAndReservedCharacters() {
        assertEquals(WikiLinks.key("Trip  plan "), WikiLinks.key("trip plan"))
        assertEquals("a b c", WikiLinks.key("A [b] | C"))
    }

    @Test fun renameKeepsAliasesAndOtherLinks() {
        assertEquals(
            "[[New]] [[New|x]] [[Older]]",
            WikiLinks.rename("[[old]] [[Old|x]] [[Older]]", "Old", "New"),
        )
        assertEquals("[[\$1 off]]", WikiLinks.rename("[[Old]]", "Old", "\$1 off"))
        assertEquals("[[Old]]", WikiLinks.rename("[[Old]]", "Old", "  "))
    }

    @Test fun queryOnlyInsideAnUnfinishedLink() {
        assertEquals("Tri", WikiLinks.queryAt("go [[Tri", 8)?.text)
        assertEquals("", WikiLinks.queryAt("[[", 2)?.text)
        assertEquals("ca", WikiLinks.queryAt("[[ca and [[Foo]]", 4)?.text)
        assertNull(WikiLinks.queryAt("[[Trip]]", 4))
        assertNull(WikiLinks.queryAt("[[Trip]] x", 10))
        assertNull(WikiLinks.queryAt("[[a\nb", 5))
        assertNull(WikiLinks.queryAt("[", 1))
    }

    @Test fun renderHidesBracketsAndMapsBack() {
        val source = "a [[B|see b]] c [[D]]"
        val r = WikiLinks.render(source)
        assertEquals("a see b c D", r.text)
        assertEquals(source.indexOf("see b"), r.toSource(r.text.indexOf("see b")))
        assertEquals(source.indexOf(" c ") + 1, r.toSource(r.text.indexOf(" c ") + 1))
        assertEquals(source.indexOf("D]]"), r.toSource(r.text.indexOf("D")))
        assertEquals("[[a|a]]".lastIndexOf('a'), WikiLinks.render("[[a|a]]").toSource(0))
    }

    @Test fun checklistRoundTrips() {
        val items = listOf(Checklist.Item(false, "[[Milk]]"), Checklist.Item(true, ""), Checklist.Item(false, "[x] odd"))
        assertEquals(items, Checklist.decode(Checklist.encode(items)))
        assertEquals("one\ntwo", Checklist.toText(Checklist.fromText("one\n\ntwo")))
    }
}
