package com.blindassist.app.nav

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import android.os.SystemClock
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
    /** The glasses' compass (0 = north), or null; turns 「往南」 into 「往前／右／後／左」. */
    private val heading: () -> Float? = { null },
    private val onStatus: (String) -> Unit,
) {
    /** What to say for [step]: compass words replaced by directions relative to the wearer. */
    private fun spoken(step: RouteStep) = RelativeDirection.localize(step.instruction, step, heading())

    private val fused = LocationServices.getFusedLocationProviderClient(context.applicationContext)
    private var progress: RouteProgress? = null
    private var destination: Place? = null
    private var job: Job? = null
    private var rerouting = false
    private var updatesActive = false
    private var lastHere: LatLng? = null
    private var reminderJob: Job? = null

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

    /**
     * Walks to a fixed place (the home button). Its coordinates are known, so there is no place
     * search, and a recent GPS fix is used instead of waiting for a new one: only the route request
     * is left between the press and the first instruction. Saved places are not consulted.
     */
    fun navigateToFixed(place: Place) {
        stop(announce = false)
        job = scope.launch {
            if (!maps.hasKey) return@launch say("尚未設定 Google Maps 金鑰，無法導航")
            say("正在規劃回${place.name}的路線")
            val here = recentLocation() ?: currentLocation()
                ?: return@launch say("無法取得目前位置，請確認定位已開啟")
            try {
                destination = place
                startRoute(place, here, announce = true)
            } catch (e: Exception) {
                say("導航失敗：${e.message}")
            }
        }
    }

    fun stop(announce: Boolean = true) {
        job?.cancel()
        reminderJob?.cancel()
        reminderJob = null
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
        say(spoken(p.currentStep))
    }

    private suspend fun startRoute(place: Place, from: LatLng, announce: Boolean) {
        val route = withContext(Dispatchers.IO) { maps.walkingRoute(from, place.location) }
        progress = RouteProgress(route)
        val first = spoken(route.steps.first())
        if (announce) {
            say("開始導航到${place.name}，全程約${route.distanceMeters}公尺。$first")
        } else {
            say("已重新規劃路線。$first")
        }
        onStatus("導航中：${place.name}（${route.distanceMeters} 公尺）\n$first")
        lastHere = from
        requestUpdates()
        startReminders()
    }

    /**
     * Every [REMINDER_EVERY_MS] while navigating: which way to walk now, relative to where the
     * glasses face (「往前走，還有80公尺」). Low priority, so it never cuts off other speech and is
     * skipped while the microphone is open. Needs the glasses' heading; silent without it.
     */
    private fun startReminders() {
        reminderJob?.cancel()
        reminderJob = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(REMINDER_EVERY_MS)
                val p = progress ?: break
                val here = lastHere ?: continue
                val step = p.currentStep
                val left = Geo.distanceM(here, step.end).toInt()
                RelativeDirection.reminder(here, step, heading(), left)?.let {
                    speaker.speak(it, Speaker.Priority.LOW)
                }
            }
        }
    }

    private fun onLocation(location: Location) {
        lastHere = LatLng(location.latitude, location.longitude)
        val p = progress ?: return
        when (val event = p.update(LatLng(location.latitude, location.longitude))) {
            is RouteProgress.Event.NextStep -> {
                val text = spoken(event.step)
                say("接下來，$text")
                onStatus("導航中：${destination?.name}\n$text")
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

    /** The last fix if it is under [RECENT_FIX_MAX_AGE_MS] old and good to [RECENT_FIX_MAX_ERROR_M]; else null. */
    @SuppressLint("MissingPermission")
    private suspend fun recentLocation(): LatLng? = suspendCancellableCoroutine { cont ->
        try {
            fused.lastLocation
                .addOnSuccessListener { loc ->
                    val ageMs = loc?.let { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000 }
                    val fresh = loc != null && ageMs!! in 0..RECENT_FIX_MAX_AGE_MS &&
                        (!loc.hasAccuracy() || loc.accuracy <= RECENT_FIX_MAX_ERROR_M)
                    cont.resume(if (fresh) LatLng(loc!!.latitude, loc.longitude) else null)
                }
                .addOnFailureListener { cont.resume(null) }
        } catch (_: SecurityException) {
            cont.resume(null)
        }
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

    private companion object {
        const val REMINDER_EVERY_MS = 5_000L
        // A fix this recent is good enough to start from; walking off course from there is
        // caught by the normal reroute once live GPS updates arrive.
        const val RECENT_FIX_MAX_AGE_MS = 120_000L
        const val RECENT_FIX_MAX_ERROR_M = 100f
    }

    private fun say(text: String) {
        speaker.speak(text, Speaker.Priority.NORMAL)
        onStatus(text)
    }
}
