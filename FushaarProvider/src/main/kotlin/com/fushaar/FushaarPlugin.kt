package com.fushaar

import android.content.Context
import com.cloudstream.shared.android.ActivityProvider
import com.cloudstream.shared.android.PluginContext
import com.cloudstream.shared.extractors.registerSharedExtractors
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FushaarPlugin : Plugin() {
    override fun load(context: Context) {
        PluginContext.init(context)

        // Initialize ActivityProvider safely
        ActivityProvider.initCompat(context)
        if (context is android.app.Activity) {
            ActivityProvider.setActivity(context)
        }

        // Register shared extractors (includes Liiivideo, MP4Plus, VidSpeed, Anafast, Voe, ...)
        registerSharedExtractors()

        // Register provider
        registerMainAPI(Fushaar())
    }
}
