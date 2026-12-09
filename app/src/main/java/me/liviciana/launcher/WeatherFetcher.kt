package me.liviciana.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class WeatherFetcher(context: Context) {

    data class WeatherData(
        val temperatureC: Double,
        val weatherCode: Int,
        val description: String,
        val windSpeedKmh: Double,
        val cityName: String,
        val timestampMs: Long
    )

    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val pendingCallbacks = mutableListOf<(WeatherData?) -> Unit>()
    private var inFlight = false
    private var memoryCache: WeatherData? = loadPersistedCache()

    fun getCached(): WeatherData? = synchronized(lock) { memoryCache }

    fun fetch(forceRefresh: Boolean = false, callback: (WeatherData?) -> Unit) {
        val cached = synchronized(lock) {
            val current = memoryCache
            val now = System.currentTimeMillis()
            if (!forceRefresh && current != null && (now - current.timestampMs) < CACHE_TTL_MS) {
                current
            } else {
                pendingCallbacks.add(callback)
                if (inFlight) {
                    return
                }
                inFlight = true
                null
            }
        }

        if (cached != null) {
            mainHandler.post { callback(cached) }
            return
        }

        executor.execute {
            val fresh = fetchFromNetwork()
            val result: WeatherData?
            val callbacks: List<(WeatherData?) -> Unit>
            synchronized(lock) {
                if (fresh != null) {
                    memoryCache = fresh
                    persistCache(fresh)
                    result = fresh
                } else {
                    result = memoryCache
                }
                inFlight = false
                callbacks = pendingCallbacks.toList()
                pendingCallbacks.clear()
            }
            mainHandler.post {
                for (cb in callbacks) {
                    cb(result)
                }
            }
        }
    }

    private fun fetchFromNetwork(): WeatherData? {
        val location = resolveLocation()
        val lat = location?.latitude ?: DEFAULT_LAT
        val lon = location?.longitude ?: DEFAULT_LON
        val city = if (location != null) resolveCityName(lat, lon) else DEFAULT_CITY

        val urlStr = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,wind_speed_10m",
            lat,
            lon
        )

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) {
                return null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val current = JSONObject(body).getJSONObject("current")
            val temp = current.getDouble("temperature_2m")
            val code = current.getInt("weather_code")
            val wind = current.getDouble("wind_speed_10m")
            WeatherData(
                temperatureC = temp,
                weatherCode = code,
                description = describeWeatherCode(code),
                windSpeedKmh = wind,
                cityName = city,
                timestampMs = System.currentTimeMillis()
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun resolveLocation(): Location? {
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCoarse && !hasFine) return null

        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null

        val providers = linkedSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            providers.add(LocationManager.FUSED_PROVIDER)
        }
        providers.add(LocationManager.NETWORK_PROVIDER)
        providers.add(LocationManager.GPS_PROVIDER)
        providers.add(LocationManager.PASSIVE_PROVIDER)
        try {
            providers.addAll(lm.getProviders(true))
        } catch (_: Exception) {
        }

        var best: Location? = null
        for (provider in providers) {
            val candidate = try {
                lm.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            } ?: continue

            if (best == null || candidate.time > best.time) {
                best = candidate
            }
        }
        return best
    }

    private fun resolveCityName(lat: Double, lon: Double): String {
        if (!Geocoder.isPresent()) return DEFAULT_CITY
        val geocoder = Geocoder(appContext, Locale("tr", "TR"))
        val address: Address? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val ref = AtomicReference<Address?>()
                val latch = CountDownLatch(1)
                geocoder.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        ref.set(addresses.firstOrNull())
                        latch.countDown()
                    }

                    override fun onError(errorMessage: String?) {
                        latch.countDown()
                    }
                })
                latch.await(3, TimeUnit.SECONDS)
                ref.get()
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
            }
        } catch (_: Exception) {
            null
        }

        if (address == null) return DEFAULT_CITY
        val locality = address.locality?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Merkez", ignoreCase = true) }
        val admin = address.adminArea?.trim()?.takeIf { it.isNotEmpty() }
        val subAdmin = address.subAdminArea?.trim()?.takeIf { it.isNotEmpty() }
        return locality ?: admin ?: subAdmin ?: DEFAULT_CITY
    }

    private fun loadPersistedCache(): WeatherData? {
        if (!sp.contains(KEY_WEATHER_TS)) return null
        val ts = sp.getLong(KEY_WEATHER_TS, 0L)
        if (ts <= 0L) return null
        val temp = java.lang.Double.longBitsToDouble(sp.getLong(KEY_WEATHER_TEMP, 0L))
        val wind = java.lang.Double.longBitsToDouble(sp.getLong(KEY_WEATHER_WIND, 0L))
        val code = sp.getInt(KEY_WEATHER_CODE, 0)
        val city = sp.getString(KEY_WEATHER_CITY, DEFAULT_CITY)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_CITY
        return WeatherData(
            temperatureC = temp,
            weatherCode = code,
            description = describeWeatherCode(code),
            windSpeedKmh = wind,
            cityName = city,
            timestampMs = ts
        )
    }

    private fun persistCache(data: WeatherData) {
        sp.edit()
            .putLong(KEY_WEATHER_TEMP, java.lang.Double.doubleToRawLongBits(data.temperatureC))
            .putLong(KEY_WEATHER_WIND, java.lang.Double.doubleToRawLongBits(data.windSpeedKmh))
            .putInt(KEY_WEATHER_CODE, data.weatherCode)
            .putString(KEY_WEATHER_CITY, data.cityName)
            .putLong(KEY_WEATHER_TS, data.timestampMs)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "glance"
        private const val KEY_WEATHER_TEMP = "weather_temp_bits"
        private const val KEY_WEATHER_WIND = "weather_wind_bits"
        private const val KEY_WEATHER_CODE = "weather_code"
        private const val KEY_WEATHER_CITY = "weather_city"
        private const val KEY_WEATHER_TS = "weather_ts"

        private const val DEFAULT_LAT = 41.2061
        private const val DEFAULT_LON = 32.6204
        private const val DEFAULT_CITY = "Karabük"
        private const val CACHE_TTL_MS = 30L * 60L * 1000L

        private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "glance-weather").apply { isDaemon = true }
        }

        fun describeWeatherCode(code: Int): String = when (code) {
            0 -> "Açık"
            1, 2 -> "Parçalı bulutlu"
            3 -> "Bulutlu"
            45, 48 -> "Sisli"
            51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> "Yağmurlu"
            71, 73, 75, 77, 85, 86 -> "Karlı"
            95, 96, 99 -> "Gök gürültülü"
            else -> "Parçalı bulutlu"
        }

        fun iconResForWeatherCode(code: Int): Int = when (code) {
            0 -> R.drawable.ic_glance_weather_sun
            1, 2 -> R.drawable.ic_glance_weather_partly
            3 -> R.drawable.ic_glance_weather_cloud
            45, 48 -> R.drawable.ic_glance_weather_fog
            51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> R.drawable.ic_glance_weather_rain
            71, 73, 75, 77, 85, 86 -> R.drawable.ic_glance_weather_snow
            95, 96, 99 -> R.drawable.ic_glance_weather_storm
            else -> R.drawable.ic_glance_weather_partly
        }
    }
}
