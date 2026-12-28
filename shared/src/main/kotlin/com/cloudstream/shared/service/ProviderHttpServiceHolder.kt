package com.cloudstream.shared.service

import com.cloudstream.shared.android.ActivityProvider
import com.cloudstream.shared.android.PluginContext
import com.cloudstream.shared.logging.ProviderLogger

/**
 * SINGLETON: Global access to ProviderHttpService
 * 
 * This allows extractors and other components to access the HTTP service
 * without needing a reference to the provider instance.
 * 
 * Critical for:
 * - Extractors making authenticated requests with CF session
 * - Avoiding 403 errors by using shared session cookies
 * - Centralized session management across the app
 *
 * Cross-plugin ClassLoader resilience:
 * Every `.cs3` plugin loads in its own ClassLoader and registers shared extractors into
 * CloudStream's global `extractorApis` list. `loadExtractor()` invokes the last-registered
 * copy — which often belongs to a plugin whose `BaseProvider.httpService` has never been
 * accessed in this session. When [instance] is still null, [getInstance] lazily creates a
 * WebView-disabled extractor service from [PluginContext.context] (initialized at plugin
 * load time) so shared extractors never silently return 0 links.
 */
object ProviderHttpServiceHolder {
    private const val TAG = "ProviderHttpServiceHolder"
    
    @Volatile
    private var instance: ProviderHttpService? = null

    @Volatile
    private var fallbackExtractorInstance: ProviderHttpService? = null
    
    /**
     * Initialize the singleton with a ProviderHttpService instance.
     * Should be called once during provider initialization.
     */
    fun initialize(service: ProviderHttpService) {
        ProviderLogger.i(TAG, "initialize", "HTTP Service singleton initialized")
        instance = service
    }
    
    /**
     * Get the singleton instance.
     * Falls back to a lazily-created extractor [ProviderHttpService] if this plugin's own
     * provider has not been opened yet (cross-plugin extractor dispatch).
     */
    fun getInstance(): ProviderHttpService? {
        instance?.let { return it }
        fallbackExtractorInstance?.let { return it }
        val ctx = PluginContext.context ?: return null
        return synchronized(this) {
            instance ?: fallbackExtractorInstance ?: try {
                ProviderLogger.i(TAG, "getInstance", "Lazily creating fallback extractor ProviderHttpService")
                ProviderHttpService.createForExtractors(ctx) { ActivityProvider.currentActivity }
                    .also { fallbackExtractorInstance = it }
            } catch (e: Exception) {
                ProviderLogger.e(TAG, "getInstance", "Failed to create fallback extractor service", e)
                null
            }
        }
    }
    
    /**
     * Check if the service is initialized.
     */
    fun isInitialized(): Boolean {
        return instance != null || fallbackExtractorInstance != null
    }
    
    /**
     * Clear the instance (for testing or logout).
     */
    fun clear() {
        ProviderLogger.i(TAG, "clear", "HTTP Service singleton cleared")
        instance = null
        fallbackExtractorInstance = null
    }
}
