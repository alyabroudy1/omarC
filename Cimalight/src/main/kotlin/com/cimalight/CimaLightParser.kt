package com.cimalight

import com.cloudstream.shared.parsing.CssSelector
import com.cloudstream.shared.parsing.EpisodeConfig
import com.cloudstream.shared.parsing.LoadPageConfig
import com.cloudstream.shared.parsing.MainPageConfig
import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.parsing.WatchServerSelector

class CimaLightParser : NewBaseParser() {

    override fun getSearchUrl(domain: String, query: String): String {
        return "$domain/search.php?keywords=$query"
    }

    // Same site engine as Laroza (search.php?keywords=): page links follow "&page=N".
    override val searchPaginationFormat: String get() = "&page=%d"

    override val mainPageConfig = MainPageConfig(
        container = "div.pm-section",
        title = CssSelector(query = "h3 a, div.title", attr = "text"),
        url = CssSelector(query = "a:not(.pm-watch-later-add)", attr = "href"),
        poster = CssSelector(query = "img", attr = "src")
    )

    override val searchConfig = MainPageConfig(
        container = "ul#pm-grid li",
        title = CssSelector(query = "h3 a, div.title", attr = "text"),
        url = CssSelector(query = "a:not(.pm-watch-later-add)", attr = "href"),
        poster = CssSelector(query = "img", attr = "src")
    )

    override val loadPageConfig = LoadPageConfig(
        title = CssSelector(query = "h1[itemprop=name]", attr = "text"),
        poster = CssSelector(query = "div.video-bibplayer-poster", attr = "style", regex = """url\(['"]?(.*?)['"]?\)"""),
        plot = CssSelector(query = "div[itemprop=description] p", attr = "text")
    )

    override val episodeConfig = EpisodeConfig(
        container = "div.SeasonsEpisodesMain div.tabcontent ul a",
        title = CssSelector(query = "", attr = "text"),
        url = CssSelector(query = "", attr = "href"),
        episode = CssSelector(query = "", attr = "text")
    )

    // a.xtgo is an ad overlay on the current site; the actual sources are exposed as
    // iframes/video tags or as data-embed URLs on the player page.
    override val watchServersSelectors = WatchServerSelector(
        url = CssSelector(
            query = "[data-embed-url], [data-embed], video[src], video source[src]",
            attr = "data-embed-url, data-embed, src"
        ),
        iframe = CssSelector(
            query = "div.embeding iframe[src], #BiBplayer iframe[src], iframe[src]",
            attr = "src"
        )
    )
}
