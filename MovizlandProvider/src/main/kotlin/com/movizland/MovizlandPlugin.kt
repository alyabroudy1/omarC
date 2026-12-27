package com.movizland

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context
import com.cloudstream.shared.android.PluginContext
import com.cloudstream.shared.android.ActivityProvider
import com.cloudstream.shared.extractors.ByseExtractor
import com.cloudstream.shared.extractors.SnifferExtractor
import com.cloudstream.shared.extractors.registerSharedExtractors

@CloudstreamPlugin
class MovizlandPlugin : Plugin() {
    override fun load(context: Context) {
        PluginContext.init(context)

        // Initialize ActivityProvider safely
        ActivityProvider.initCompat(context)
        if (context is android.app.Activity) {
            ActivityProvider.setActivity(context)
        }

        // Register extractors
        registerSharedExtractors()
        // Movizland server hosts not covered by the shared list
        registerExtractorAPI(ByseExtractor("bysesukior.com", "Bysesukior"))
        registerExtractorAPI(Mp4PlusLandExtractor())

        val sniffer = SnifferExtractor()
        sniffer.videoSnifferEngine = com.cloudstream.shared.webview.VideoSnifferEngine { ActivityProvider.currentActivity }
        registerExtractorAPI(sniffer) // Handles sniffer:// URLs (video sniffing fallback)

        // Register provider
        registerMainAPI(Movizland())
    }
}
