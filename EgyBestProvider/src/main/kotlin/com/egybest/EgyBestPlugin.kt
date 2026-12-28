package com.egybest

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context
import com.cloudstream.shared.android.PluginContext
import com.cloudstream.shared.android.ActivityProvider
import com.cloudstream.shared.extractors.registerPluginExtractor
import com.cloudstream.shared.extractors.registerSharedExtractors

@CloudstreamPlugin
class EgyBestPlugin : Plugin() {
    override fun load(context: Context) {
        PluginContext.init(context)

        // Initialize ActivityProvider safely
        ActivityProvider.initCompat(context)
        if (context is android.app.Activity) {
            ActivityProvider.setActivity(context)
        }

        // Register extractors
        registerSharedExtractors()
        registerPluginExtractor(EdnPlayerExtractor())

        // Register provider
        registerMainAPI(EgyBest())
    }
}
