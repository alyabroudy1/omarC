package com.movizland

import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.provider.BaseProvider
import com.lagradost.cloudstream3.*

class Movizland : BaseProvider() {
    override var name = "موفيز لاند"
    override val baseDomain get() = "movz.land"
    override val providerName get() = "Movizland"
    override val githubConfigUrl get() = "https://raw.githubusercontent.com/alyabroudy1/omarC/main/configs/movizland.json"
    override val paginationFormat get() = "page/%d/"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    // Note: every path must end with "/" so pagination ("page/%d/") appends cleanly.
    override val mainPage = mainPageOf(
        "/aflam/" to "احدث الاضافات",
        "/mosalsalat/" to "مسلسلات",
        "/mosalsalat/arabic/" to "مسلسلات عربية",
        "/aflam/foreign/" to "افلام اجنبي",
        "/aflam/arabic/" to "افلام عربي",
        "/aflam/turkish/" to "افلام تركية",
        "/aflam/indian/" to "افلام هندية",
        "/aflam/asian/" to "افلام اسيوي",
        "/aflam/anime/" to "افلام انمي",
        "/aflam/dubbed/" to "افلام مدبلجة",
        "/aflam/translated/" to "افلام مترجمة"
    )

    override fun getParser(): NewBaseParser = MovizlandParser()
}
