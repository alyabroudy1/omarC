package com.movizland

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context
import com.cloudstream.shared.android.PluginContext
import com.cloudstream.shared.android.ActivityProvider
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

        // Register shared extractors (includes Bysesukior, MP4Plus, Anafast, Voe, Vidara, Hgcloud, ...)
        registerSharedExtractors()

        // Register provider
        registerMainAPI(Movizland())
    }
}
