package com.praxis.orbit.modelmanager

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

enum class NetworkType {
    WIFI_UNMETERED,
    METERED_OR_CELLULAR,
    OFFLINE
}

interface NetworkMonitor {
    fun currentNetworkType(): NetworkType
}

/**
 * Inspects Android network state so Orbit can warn users before downloading large model weights
 * over cellular/metered connections or fail gracefully when offline.
 */
class AndroidNetworkMonitor(private val context: Context) : NetworkMonitor {

    override fun currentNetworkType(): NetworkType {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkType.OFFLINE
        val network = cm.activeNetwork ?: return NetworkType.OFFLINE
        val caps = cm.getNetworkCapabilities(network) ?: return NetworkType.OFFLINE

        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (!hasInternet) return NetworkType.OFFLINE

        val isUnmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return if (isUnmetered) NetworkType.WIFI_UNMETERED else NetworkType.METERED_OR_CELLULAR
    }
}
