package com.qfilm

import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.provider.BaseProvider
import com.lagradost.cloudstream3.*

class Qfilm : BaseProvider() {
    override var name = "كيو فيلم"
    override val baseDomain get() = "a.qfilm.tv"
    override val providerName get() = "Qfilm"
    override val githubConfigUrl get() = "https://raw.githubusercontent.com/alyabroudy1/omarC/main/configs/qfilm.json"
    override val paginationFormat get() = "?page=%d"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "/movies" to "الأفلام",
        "/movieseries" to "سلاسل الأفلام",
        "/arabic-movies" to "أفلام عربية",
        "/egyptian-movies" to "أفلام مصرية",
        "/english-movies" to "أفلام أجنبية",
        "/indian-movies" to "أفلام هندية",
        "/asian-movies" to "أفلام آسيوية",
        "/turkish-movies" to "أفلام تركية",
        "/anime-movies" to "أفلام أنمي",
        "/dubbed-movies" to "أفلام مدبلجة",
        "/action-movies" to "أكشن",
        "/comedy-movies" to "كوميدي",
        "/horror-movies" to "رعب",
        "/romance-movies" to "رومانسي",
        "/drama-movies" to "دراما",
        "/sci-fi-movies" to "خيال علمي",
        "/fantasy-movies" to "فانتازيا",
        "/adventure-movies" to "مغامرات",
        "/crime-movies" to "جريمة"
    )

    override fun getParser(): NewBaseParser = QfilmParser()
}
