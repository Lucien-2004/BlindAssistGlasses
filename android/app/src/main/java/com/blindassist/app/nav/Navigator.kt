package com.blindassist.app.nav

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import com.blindassist.app.speech.Speaker
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Outdoor walking guidance (功能一 route thread): find the spoken destination, plan a walking
 * route, then follow GPS and announce each step. Call from the main thread.
 */
class Navigator(
    context: Context,
    private val maps: MapsClient,
    private val speaker: Speaker,
    private val scope: CoroutineScope,
    /** Places saved on the family dashboard, checked before Google; null to skip. */
    private val savedPlaces: SavedPlaceResolver? = null,
    private val onStatus: (String) -> Unit,
) {
    private val fused = LocationServices.getFusedLocationProviderClient(context.applicationContext)
    private var progress: RouteProgress? = null
    private var destination: Place? = null
    private var job: Job? = null
    private var rerouting = false
    private var updatesActive = false

    val isNavigating get() = progress != null

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let(::onLocation)
        }
    }

    fun navigateTo(query: String, nearest: Boolean) {
        stop(announce = false)
        job = scope.launch {
            if (!maps.hasKey) return@launch say("尚未設定 Google Maps 金鑰，無法導航")
            say("正在搜尋$query")
            val here = currentLocation() ?: return@launch say("無法取得目前位置，請確認定位已開啟")
            try {
                // A place the family saved ("home", "學校") wins over a Google search. "附近的…"
                // means the closest one of a kind, which only Google can answer.
                var searchQuery = query
                if (!nearest && savedPlaces != null) {
                    when (val saved = withContext(Dispatchers.IO) { savedPlaces.resolve(query) }) {
                        is SavedPlaceResult.Match -> {
                            destination = saved.place
                            startRoute(saved.place, here, announce = true)
                            return@launch
                        }
                        is SavedPlaceResult.Ambiguous ->
                            return@launch say(SavedPlaceResolver.ambiguousPrompt(saved.candidates))
                        is SavedPlaceResult.NotFound -> saved.query?.let { searchQuery = it }
                        null -> {}   // no server / unreachable: Google only
                    }
                }
                val place = withContext(Dispatchers.IO) { maps.searchPlace(searchQuery, here, nearest) }
                    ?: return@launch say("找不到$query")
                destination = place
                startRoute(place, here, announce = true)
            } catch (e: Exception) {
                say("導航失敗：${e.message}")
            }
        }
    }

    fun stop(announce: Boolean = true) {
        job?.cancel()
        progress = null
        destination = null
        if (updatesActive) {
            fused.removeLocationUpdates(callback)
            updatesActive = false
        }
        onStatus("未導航")
        if (announce) say("已停止導航")
    }

    fun repeatInstruction() {
        val p = progress ?: return say("目前沒有在導航")
        say(p.currentStep.instruction)
    }

    private suspend fun startRoute(place: Place, from: LatLng, announce: Boolean) {
        val route = withContext(Dispatchers.IO) { maps.walkingRoute(from, place.location) }
        progress = RouteProgress(route)
        val first = route.steps.first().instruction
        if (announce) {
            say("開始導航到${place.name}，全程約${route.distanceMeters}公尺。$first")
        } else {
            say("已重新規劃路線。$first")
        }
        onStatus("導航中：${place.name}（${route.distanceMeters} 公尺）\n$first")
        requestUpdates()
    }

    private fun onLocation(location: Location) {
        val p = progress ?: return
        when (val event = p.update(LatLng(location.latitude, location.longitude))) {
            is RouteProgress.Event.NextStep -> {
                say("接下來，${event.step.instruction}")
                onStatus("導航中：${destination?.name}\n${event.step.instruction}")
            }
            RouteProgress.Event.Arrived -> {
                say("已抵達${destination?.name ?: "目的地"}附近")
                stop(announce = false)
            }
            RouteProgress.Event.OffRoute -> reroute(location)
            null -> {}
        }
    }

    private fun reroute(location: Location) {
        val place = destination ?: return
        if (rerouting) return
        rerouting = true
        say("偏離路線，重新規劃中")
        job = scope.launch {
            try {
                startRoute(place, LatLng(location.latitude, location.longitude), announce = false)
            } catch (e: Exception) {
                say("重新規劃失敗：${e.message}")
            } finally {
                rerouting = false
            }
        }
    }

    @SuppressLint("MissingPermission") // location permission is requested at startup
    private fun requestUpdates() {
        if (updatesActive) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000)
            .setMinUpdateIntervalMillis(1000)
            .build()
        fused.requestLocationUpdates(request, callback, Looper.getMainLooper())
        updatesActive = true
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentLocation(): LatLng? = suspendCancellableCoroutine { cont ->
        try {
            fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc -> cont.resume(loc?.let { LatLng(it.latitude, it.longitude) }) }
                .addOnFailureListener { cont.resume(null) }
        } catch (_: SecurityException) {
            cont.resume(null)
        }
    }

    private fun say(text: String) {
        speaker.speak(text, Speaker.Priority.NORMAL)
        onStatus(text)
    }
}
