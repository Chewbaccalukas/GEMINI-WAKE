package com.example.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NetworkConnectionState(
    val displayLabel: String,
    val shortLabel: String,
    val isConnected: Boolean
) {
    ONLINE_WIFI("Online (Wi-Fi)", "Wi-Fi", true),
    ONLINE_CELLULAR("Online (Cellular)", "Cellular", true),
    ONLINE_ETHERNET("Online (Ethernet)", "Ethernet", true),
    ONLINE_USB("Online (USB / Tethered)", "USB", true),
    OFFLINE("Offline (No Connection)", "Offline", false)
}

/**
 * Monitors real-time device network connectivity via ConnectivityManager
 * and exposes a reactive StateFlow<NetworkConnectionState> for the bottom bar indicator.
 */
class NetworkStatusTracker(
    context: Context,
    asyncStart: Boolean = false
) {

    private val appContext = context.applicationContext
    private val connectivityManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    private val _networkState = MutableStateFlow(
        if (asyncStart) NetworkConnectionState.ONLINE_WIFI else resolveCurrentState(appContext)
    )
    val networkState: StateFlow<NetworkConnectionState> = _networkState.asStateFlow()

    @Volatile
    private var isRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            try {
                val availableState = connectivityManager
                    ?.let { cm -> mapCapabilities(cm.getNetworkCapabilities(network)) }
                    ?: NetworkConnectionState.OFFLINE
                val resolved = resolveCurrentState(appContext)
                _networkState.value = if (resolved.isConnected) resolved else availableState
            } catch (_: Throwable) {
                _networkState.value = NetworkConnectionState.OFFLINE
            }
        }

        override fun onLost(network: Network) {
            try {
                _networkState.value = resolveCurrentState(appContext, lostNetwork = network)
            } catch (_: Throwable) {
                _networkState.value = NetworkConnectionState.OFFLINE
            }
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            try {
                val cm = connectivityManager
                val activeNetwork = cm?.activeNetwork
                val changedState = mapCapabilities(networkCapabilities)
                _networkState.value = when {
                    activeNetwork == null -> changedState
                    activeNetwork == network && changedState.isConnected -> changedState
                    else -> {
                        val resolved = resolveCurrentState(appContext)
                        if (resolved.isConnected) resolved else changedState
                    }
                }
            } catch (_: Throwable) {
                _networkState.value = NetworkConnectionState.OFFLINE
            }
        }
    }

    init {
        if (!asyncStart) {
            startTracking()
        }
    }

    fun startTracking() {
        val cm = connectivityManager
        if (isRegistered || cm == null) return
        try {
            val requestBuilder = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                requestBuilder.addTransportType(NetworkCapabilities.TRANSPORT_USB)
            }
            cm.registerNetworkCallback(requestBuilder.build(), networkCallback)
            isRegistered = true
            _networkState.value = resolveCurrentState(appContext)
        } catch (_: Exception) {
            _networkState.value = resolveCurrentState(appContext)
        }
    }

    fun refresh() {
        _networkState.value = resolveCurrentState(appContext)
    }

    fun stopTracking() {
        if (!isRegistered) return
        val cm = connectivityManager ?: run {
            isRegistered = false
            return
        }
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        } finally {
            isRegistered = false
        }
    }

    companion object {
        fun resolveCurrentState(
            context: Context,
            lostNetwork: Network? = null
        ): NetworkConnectionState {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return NetworkConnectionState.OFFLINE

                val activeNetwork = cm.activeNetwork
                if (activeNetwork != null && activeNetwork != lostNetwork) {
                    val activeState = mapCapabilities(cm.getNetworkCapabilities(activeNetwork))
                    if (activeState.isConnected) {
                        return activeState
                    }
                }

                @Suppress("DEPRECATION")
                val candidateNetworks = cm.allNetworks
                var fallbackState = NetworkConnectionState.OFFLINE
                for (candidate in candidateNetworks) {
                    if (candidate == lostNetwork) continue
                    val mapped = mapCapabilities(cm.getNetworkCapabilities(candidate))
                    if (mapped.isConnected) {
                        // Prefer wired/USB/Wi-Fi over cellular when multiple validated adapters exist
                        when (mapped) {
                            NetworkConnectionState.ONLINE_ETHERNET,
                            NetworkConnectionState.ONLINE_USB,
                            NetworkConnectionState.ONLINE_WIFI -> return mapped
                            NetworkConnectionState.ONLINE_CELLULAR -> fallbackState = mapped
                            NetworkConnectionState.OFFLINE -> Unit
                        }
                    }
                }
                fallbackState
            } catch (_: Exception) {
                NetworkConnectionState.OFFLINE
            }
        }

        fun mapCapabilities(caps: NetworkCapabilities?): NetworkConnectionState {
            if (caps == null) return NetworkConnectionState.OFFLINE
            val hasValidatedInternet =
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (!hasValidatedInternet) return NetworkConnectionState.OFFLINE

            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_USB) -> NetworkConnectionState.ONLINE_USB
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkConnectionState.ONLINE_ETHERNET
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkConnectionState.ONLINE_WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkConnectionState.ONLINE_CELLULAR
                else -> NetworkConnectionState.OFFLINE
            }
        }
    }
}
