package com.cimatn

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CimaTnParserTest {

    private val parser = CimaTnParser()

    private fun doc(html: String): org.jsoup.nodes.Document =
        Jsoup.parse(html, "https://www.cimatn.com/")

    private val cards = """
        <div id='holder'>
          <div class='Small-Box'>
            <a class='card' href='https://www.cimatn.com/2026/11/exile.html?m=1' title='فيلم اغتراب Exile'>
              <span class='Poster'><img src='https://example.com/exile.jpg'/></span>
              <h3 class='title text-sm text-white'>فيلم اغتراب Exile</h3>
            </a>
          </div>
          <div class='Small-Box'>
            <a class='card' href='https://www.cimatn.com/2026/02/serie-hayet.html?m=1' title='مسلسل حياة serie hayet'>
              <span class='Poster'><img src='https://example.com/hayet.jpg'/></span>
              <h3 class='title text-sm text-white'>مسلسل حياة serie hayet</h3>
            </a>
          </div>
        </div>
    """.trimIndent()

    @Test
    fun `current theme cards are parsed from holder`() {
        val items = parser.parseMainPage(doc("<html><body>$cards</body></html>"))

        assertEquals(2, items.size)
        assertEquals("فيلم اغتراب Exile", items[0].title)
        assertEquals("https://www.cimatn.com/2026/11/exile.html?m=1", items[0].url)
        assertEquals("https://example.com/exile.jpg", items[0].posterUrl)
        assertEquals("مسلسل حياة serie hayet", items[1].title)
    }

    @Test
    fun `search uses the same current card layout`() {
        val items = parser.parseSearch(doc("<html><body>$cards</body></html>"))

        assertEquals(listOf("فيلم اغتراب Exile", "مسلسل حياة serie hayet"), items.map { it.title })
    }

    @Test
    fun `movie and series titles are classified from the current card titles`() {
        assertFalse(parser.isSeries("فيلم اغتراب Exile", "https://www.cimatn.com/2026/11/exile.html", null))
        assertTrue(parser.isSeries("مسلسل حياة serie hayet", "https://www.cimatn.com/2026/02/serie-hayet.html", null))
    }

    @Test
    fun `blogger search paginates with start offsets`() {
        assertEquals(
            "https://www.cimatn.com/search?q=film&max-results=10&start=10",
            parser.getSearchUrl("https://www.cimatn.com", "film", 2)
        )
        assertTrue(parser.hasNextSearchPage(doc("<div id='blog-pager'><a class='blog-pager-older-link' href='next'>older</a></div>")))
        assertFalse(parser.hasNextSearchPage(doc("<div id='blog-pager'></div>")))
    }
}
