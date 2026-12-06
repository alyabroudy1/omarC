package com.eshk

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EshkParserTest {

    private val parser = EshkParser()

    @Test
    fun `search pagination uses the page segment after the query`() {
        assertEquals(
            "https://3iskk.xyz/search/breaking/",
            parser.getSearchUrl("https://3iskk.xyz", "breaking", 1)
        )
        assertEquals(
            "https://3iskk.xyz/search/breaking/page/2/",
            parser.getSearchUrl("https://3iskk.xyz", "breaking", 2)
        )
        assertTrue(parser.supportsSearchPagination)
    }

    @Test
    fun `hasNextSearchPage reads the live pagination block`() {
        val page1 = Jsoup.parse(
            """
            <div class="pagination"><div class="pagination-data">
              <span class="current">1</span>
              <a href="https://3iskk.xyz/search/x/page/2/">2</a>
              <a href="https://3iskk.xyz/search/x/page/3/">3</a>
            </div></div>
            """.trimIndent()
        )
        val lastPage = Jsoup.parse(
            """
            <div class="pagination"><div class="pagination-data">
              <a href="https://3iskk.xyz/search/x/page/2/">2</a>
              <span class="current">3</span>
            </div></div>
            """.trimIndent()
        )

        assertTrue(parser.hasNextSearchPage(page1))
        assertFalse(parser.hasNextSearchPage(lastPage))
        assertFalse(parser.hasNextSearchPage(null))
    }
}
