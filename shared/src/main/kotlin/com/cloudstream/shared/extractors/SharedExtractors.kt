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
    registerPluginExtractor(ReviewRateExtractor())
    registerPluginExtractor(GameHubExtractor())
    registerPluginExtractor(SavefilesExtractor())
    registerPluginExtractor(OkPrimeExtractor())
    registerPluginExtractor(Up4FunExtractor())
    registerPluginExtractor(FaselHDExtractor())
    android.util.Log.d("SharedExtractors", "Registering VidobaExtractor...")
    registerPluginExtractor(VidobaExtractor())
    android.util.Log.d("SharedExtractors", "VidobaExtractor registered successfully")
    registerPluginExtractor(VertyuzExtractor())
    registerPluginExtractor(CswruExtractor())
    
    // Videa.hu extractor (moved from Animerco)
    registerPluginExtractor(VideaExtractor())
    
    // Mail.ru extractor (moved from Animerco)
    registerPluginExtractor(MailruExtractor())
    
    // Bysezejataos (API-based extraction with AES decryption)
    registerPluginExtractor(ByseExtractor("bysezejataos.com", "Bysezejataos"))
    registerPluginExtractor(ByseExtractor("bysezezj.com", "Bysezezj"))
    registerPluginExtractor(ByseExtractor("bysejetz.com", "Bysejetz"))
    registerPluginExtractor(ByseExtractor("bysezataos.com", "Bysezataos"))
    registerPluginExtractor(ByseExtractor("byseztajaos.com", "Byseztajaos"))
    registerPluginExtractor(ByseExtractor("byseztajos.com", "Byseztajos"))
    registerPluginExtractor(ByseExtractor("bysetayico.com", "Bysetayico"))
    // Byse clones seen on EgyDead (same /e/ + api/videos AES-GCM backend)
    registerPluginExtractor(ByseExtractor("bysekoze.com", "Bysekoze"))
    registerPluginExtractor(ByseExtractor("byseraguci.com", "Byseraguci"))
    // Byse clone seen on Wecima / Movizland (same scheme)
    registerPluginExtractor(ByseExtractor("byselapuix.com", "Byselapuix"))
    registerPluginExtractor(ByseExtractor("bysesukior.com", "Bysesukior"))

    // Video hosts used by the Arabic VOD providers (Cima4u, Fushaar, Movizland, Qfilm, ...)
    // Registered here so they take priority over the built-in raw-app versions and
    // route all requests through ProviderHttpService (host-isolated cookies + CF).
    registerPluginExtractor(VinovoExtractor())
    registerPluginExtractor(ContentStExtractor())
    registerPluginExtractor(VoeExtractor())
    registerPluginExtractor(VoeExtractor("https://brittanytotalunder.com", "Voe"))
    registerPluginExtractor(PlaymogoExtractor())
    registerPluginExtractor(HotcimaExtractor())
    registerPluginExtractor(AnafastExtractor())
    registerPluginExtractor(Mp4PlusExtractor())
    registerPluginExtractor(VidSpeedExtractor())

    // EarnVids and its proxies
    registerPluginExtractor(EarnVidsExtractor())
    registerPluginExtractor(EarnVidsExtractor("domdomtk.cyou", "DomDomTk"))
    registerPluginExtractor(EarnVidsExtractor("m1xdrop.bz", "M1xDrop"))
    registerPluginExtractor(EarnVidsExtractor("mixdroop.net", "MixDroop"))
    registerPluginExtractor(EarnVidsExtractor("dingtezuni.com"))
    registerPluginExtractor(EarnVidsExtractor("fsdcmo.sbs", "StreamGH"))
    registerPluginExtractor(EarnVidsExtractor("govid.live", "GoVid"))
    registerPluginExtractor(EarnVidsExtractor("1vid1shar.space", "Vid1Shar"))
    registerPluginExtractor(EarnVidsExtractor("mycima.page", "MyCima"))
    // EarnVids/VidHide-family clones seen on EgyDead (same eval-packed jwplayer)
    registerPluginExtractor(EarnVidsExtractor("vidhidevip.com", "VidhideVip"))
    registerPluginExtractor(EarnVidsExtractor("morencius.com", "Morencius"))
    registerPluginExtractor(EarnVidsExtractor("rubyvidhub.com", "Rubyvidhub"))
    registerPluginExtractor(EarnVidsExtractor("streamruby.com", "StreamRuby"))
    registerPluginExtractor(EarnVidsExtractor("stmruby.com", "StmRuby"))
    registerPluginExtractor(EarnVidsExtractor("lolololu.website", "Lolololu"))
    // Same player family (verified identical packed jwplayer + var-links):
    // Wecima's dhcplay + rotating mirrors, and the hgcloud twin.
    registerPluginExtractor(EarnVidsExtractor("dhcplay.com", "Dhcplay"))
    registerPluginExtractor(EarnVidsExtractor("hanerix.com", "Hanerix"))
    registerPluginExtractor(EarnVidsExtractor("vibuxer.com", "Vibuxer"))
    registerPluginExtractor(EarnVidsExtractor("hgcloud.to", "Hgcloud"))
    
    val sniffer = SnifferExtractor()
    sniffer.videoSnifferEngine = com.cloudstream.shared.webview.VideoSnifferEngine { com.cloudstream.shared.android.ActivityProvider.currentActivity }
    registerPluginExtractor(sniffer)
    // Vidmoly Proxies
    registerPluginExtractor(VidmolyExtractor("vidmoly.net", "VidmolyNet"))
    registerPluginExtractor(VidmolyExtractor("vidmoly.biz", "VidmolyBiz"))

    // MixDrop proxies (built-in MixDrop covers .co/.bz/.ag/.ch/.to, but not .top/.ps)
    registerPluginExtractor(MixDropTop())
    registerPluginExtractor(MixDropPs())

    // Uqload and proxies (built-in covers uqload.com / uqload.co)
    registerPluginExtractor(UqloadIs())
    registerPluginExtractor(UqloadVc())

    // Vidara (vidaraa.cc / vidara.to /e/ embeds -> POST /api/stream -> m3u8)
    registerPluginExtractor(VidaraExtractor())
    registerPluginExtractor(VidaraExtractor("vidara.to", "VidaraTo"))

    // Luluvid
    registerPluginExtractor(LuluvidExtractor())

    // Arab HD / estream (eval-packed JS extraction from eseek/qeseh)
    registerPluginExtractor(ArabHdExtractor())
    registerPluginExtractor(EstreamExtractor())

    // Odnoklassniki API extractor (videoPlayerMetadata API + fallback to embed scraping)
    registerPluginExtractor(OdnoklassnikiApiExtractor())

    // Laroza embed domains (CF-protected — uses httpService CF bypass)
    registerPluginExtractor(LarozaExtractor("https://mp4.okhd.site", "OkhdSite"))
    registerPluginExtractor(LarozaExtractor("https://rty1.film77.xyz", "Film77"))
    registerPluginExtractor(LarozaExtractor("https://vidspeed.org:2096", "Vidspeed"))

    // AlbaPlayer (AlbaPlayerControl base64 / Clappr.Player M3U8 extraction)
    registerPluginExtractor(AlbaPlayerExtractor())

    // Liiivideo (Playerjs HLS extraction from vipserver.liiivideo.com & liiivideo.com)
    registerPluginExtractor(LiiivideoExtractor())
    registerPluginExtractor(LiiivideoExtractor("https://liiivideo.com", "Liiivideo"))
}
