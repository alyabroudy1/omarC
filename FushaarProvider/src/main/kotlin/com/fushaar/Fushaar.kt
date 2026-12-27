package com.fushaar

import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.provider.BaseProvider
import com.lagradost.cloudstream3.*

class Fushaar : BaseProvider() {
    override var name = "فشار"
    override val baseDomain get() = "fushaar.autos"
    override val providerName get() = "Fushaar"
    override val githubConfigUrl get() = "https://raw.githubusercontent.com/alyabroudy1/omarC/main/configs/fushaar.json"
    override val paginationFormat get() = "page/%d/"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    // Every path ends with "/" so pagination ("page/%d/") appends cleanly.
    override val mainPage = mainPageOf(
        "/" to "الرئيسية",
        "/category/%d8%a3%d9%81%d9%84%d8%a7%d9%85-2026/" to "أفلام 2026",
        "/category/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d8%a3%d9%86%d9%8a%d9%85%d9%8a%d8%b4%d9%86/" to "أفلام أنيميشن",
        "/category/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d9%85%d8%af%d8%a8%d9%84%d8%ac%d8%a9-%d8%a3%d9%88%d9%86%d9%84%d8%a7%d9%8a%d9%86/" to "أفلام مدبلجة أونلاين",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a3%d8%ac%d9%86%d8%a8%d9%8a/" to "أفلام أجنبي",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%b9%d8%b1%d8%a8%d9%8a/" to "أفلام عربي",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%87%d9%86%d8%af%d9%8a/" to "أفلام هندي",
        "/category/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d8%a2%d8%b3%d9%8a%d9%88%d9%8a%d8%a9/" to "أفلام آسيوية",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%aa%d8%b1%d9%83%d9%8a/" to "أفلام تركي",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a3%d9%83%d8%b4%d9%86/" to "أفلام أكشن",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a5%d8%ab%d8%a7%d8%b1%d8%a9/" to "أفلام إثارة",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%b1%d8%b9%d8%a8/" to "أفلام رعب",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%83%d9%88%d9%85%d9%8a%d8%af%d9%8a/" to "أفلام كوميدي",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%af%d8%b1%d8%a7%d9%85%d8%a7/" to "أفلام دراما",
        "/category/%d8%a7%d9%86%d9%85%d9%8a/" to "أنمي",
        "/category/%d9%88%d8%ab%d8%a7%d8%a6%d9%82%d9%8a/" to "وثائقي"
    )

    override fun getParser(): NewBaseParser = FushaarParser()
}
