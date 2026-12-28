package com.cloudstream.shared.extractors

import com.lagradost.cloudstream3.extractors.MixDrop
import com.lagradost.cloudstream3.extractors.Uqload
import com.lagradost.cloudstream3.plugins.Plugin

class MixDropTop : MixDrop() {
    override var mainUrl = "https://mixdrop.top"
}

class MixDropPs : MixDrop() {
    override var mainUrl = "https://mixdrop.ps"
}

class UqloadIs : Uqload() {
    override var mainUrl = "https://uqload.is"
}

class UqloadVc : Uqload() {
    override var mainUrl = "https://uqload.vc"
}

/**
 * An extension function to easily register all shared extractors at once
 * inside the respective Provider's Plugin.kt file.
 */
fun Plugin.registerSharedExtractors() {
    registerExtractorAPI(ReviewRateExtractor())
    registerExtractorAPI(GameHubExtractor())
    registerExtractorAPI(SavefilesExtractor())
    registerExtractorAPI(OkPrimeExtractor())
    registerExtractorAPI(Up4FunExtractor())
    registerExtractorAPI(FaselHDExtractor())
    android.util.Log.d("SharedExtractors", "Registering VidobaExtractor...")
    registerExtractorAPI(VidobaExtractor())
    android.util.Log.d("SharedExtractors", "VidobaExtractor registered successfully")
    registerExtractorAPI(VertyuzExtractor())
    registerExtractorAPI(CswruExtractor())
    
    // Videa.hu extractor (moved from Animerco)
    registerExtractorAPI(VideaExtractor())
    
    // Mail.ru extractor (moved from Animerco)
    registerExtractorAPI(MailruExtractor())
    
    // Bysezejataos (API-based extraction with AES decryption)
    registerExtractorAPI(ByseExtractor("bysezejataos.com", "Bysezejataos"))
    registerExtractorAPI(ByseExtractor("bysezezj.com", "Bysezezj"))
    registerExtractorAPI(ByseExtractor("bysejetz.com", "Bysejetz"))
    registerExtractorAPI(ByseExtractor("bysezataos.com", "Bysezataos"))
    registerExtractorAPI(ByseExtractor("byseztajaos.com", "Byseztajaos"))
    registerExtractorAPI(ByseExtractor("byseztajos.com", "Byseztajos"))
    registerExtractorAPI(ByseExtractor("bysetayico.com", "Bysetayico"))
    // Byse clones seen on EgyDead (same /e/ + api/videos AES-GCM backend)
    registerExtractorAPI(ByseExtractor("bysekoze.com", "Bysekoze"))
    registerExtractorAPI(ByseExtractor("byseraguci.com", "Byseraguci"))
    // Byse clone seen on Wecima / Movizland (same scheme)
    registerExtractorAPI(ByseExtractor("byselapuix.com", "Byselapuix"))
    registerExtractorAPI(ByseExtractor("bysesukior.com", "Bysesukior"))

    // Video hosts used by the Arabic VOD providers (Cima4u, Fushaar, Movizland, Qfilm, ...)
    // Registered here so they take priority over the built-in raw-app versions and
    // route all requests through ProviderHttpService (host-isolated cookies + CF).
    registerExtractorAPI(VinovoExtractor())
    registerExtractorAPI(ContentStExtractor())
    registerExtractorAPI(VoeExtractor())
    registerExtractorAPI(VoeExtractor("https://brittanytotalunder.com", "Voe"))
    registerExtractorAPI(PlaymogoExtractor())
    registerExtractorAPI(HotcimaExtractor())
    registerExtractorAPI(AnafastExtractor())
    registerExtractorAPI(Mp4PlusExtractor())
    registerExtractorAPI(VidSpeedExtractor())

    // EarnVids and its proxies
    registerExtractorAPI(EarnVidsExtractor())
    registerExtractorAPI(EarnVidsExtractor("domdomtk.cyou", "DomDomTk"))
    registerExtractorAPI(EarnVidsExtractor("m1xdrop.bz", "M1xDrop"))
    registerExtractorAPI(EarnVidsExtractor("mixdroop.net", "MixDroop"))
    registerExtractorAPI(EarnVidsExtractor("dingtezuni.com"))
    registerExtractorAPI(EarnVidsExtractor("fsdcmo.sbs", "StreamGH"))
    registerExtractorAPI(EarnVidsExtractor("govid.live", "GoVid"))
    registerExtractorAPI(EarnVidsExtractor("1vid1shar.space", "Vid1Shar"))
    registerExtractorAPI(EarnVidsExtractor("mycima.page", "MyCima"))
    // EarnVids/VidHide-family clones seen on EgyDead (same eval-packed jwplayer)
    registerExtractorAPI(EarnVidsExtractor("vidhidevip.com", "VidhideVip"))
    registerExtractorAPI(EarnVidsExtractor("morencius.com", "Morencius"))
    registerExtractorAPI(EarnVidsExtractor("rubyvidhub.com", "Rubyvidhub"))
    registerExtractorAPI(EarnVidsExtractor("streamruby.com", "StreamRuby"))
    registerExtractorAPI(EarnVidsExtractor("stmruby.com", "StmRuby"))
    registerExtractorAPI(EarnVidsExtractor("lolololu.website", "Lolololu"))
    // Same player family (verified identical packed jwplayer + var-links):
    // Wecima's dhcplay + rotating mirrors, and the hgcloud twin.
    registerExtractorAPI(EarnVidsExtractor("dhcplay.com", "Dhcplay"))
    registerExtractorAPI(EarnVidsExtractor("hanerix.com", "Hanerix"))
    registerExtractorAPI(EarnVidsExtractor("vibuxer.com", "Vibuxer"))
    registerExtractorAPI(EarnVidsExtractor("hgcloud.to", "Hgcloud"))
    
    val sniffer = SnifferExtractor()
    sniffer.videoSnifferEngine = com.cloudstream.shared.webview.VideoSnifferEngine { com.cloudstream.shared.android.ActivityProvider.currentActivity }
    registerExtractorAPI(sniffer)
    // Vidmoly Proxies
    registerExtractorAPI(VidmolyExtractor("vidmoly.net", "VidmolyNet"))
    registerExtractorAPI(VidmolyExtractor("vidmoly.biz", "VidmolyBiz"))

    // MixDrop proxies (built-in MixDrop covers .co/.bz/.ag/.ch/.to, but not .top/.ps)
    registerExtractorAPI(MixDropTop())
    registerExtractorAPI(MixDropPs())

    // Uqload and proxies (built-in covers uqload.com / uqload.co)
    registerExtractorAPI(UqloadIs())
    registerExtractorAPI(UqloadVc())

    // Vidara (vidaraa.cc / vidara.to /e/ embeds -> POST /api/stream -> m3u8)
    registerExtractorAPI(VidaraExtractor())
    registerExtractorAPI(VidaraExtractor("vidara.to", "VidaraTo"))

    // Luluvid
    registerExtractorAPI(LuluvidExtractor())

    // Arab HD / estream (eval-packed JS extraction from eseek/qeseh)
    registerExtractorAPI(ArabHdExtractor())
    registerExtractorAPI(EstreamExtractor())

    // Odnoklassniki API extractor (videoPlayerMetadata API + fallback to embed scraping)
    registerExtractorAPI(OdnoklassnikiApiExtractor())

    // Laroza embed domains (CF-protected — uses httpService CF bypass)
    registerExtractorAPI(LarozaExtractor("https://mp4.okhd.site", "OkhdSite"))
    registerExtractorAPI(LarozaExtractor("https://rty1.film77.xyz", "Film77"))
    registerExtractorAPI(LarozaExtractor("https://vidspeed.org:2096", "Vidspeed"))

    // AlbaPlayer (AlbaPlayerControl base64 / Clappr.Player M3U8 extraction)
    registerExtractorAPI(AlbaPlayerExtractor())

    // Liiivideo (Playerjs HLS extraction from vipserver.liiivideo.com & liiivideo.com)
    registerExtractorAPI(LiiivideoExtractor())
    registerExtractorAPI(LiiivideoExtractor("https://liiivideo.com", "Liiivideo"))
}
