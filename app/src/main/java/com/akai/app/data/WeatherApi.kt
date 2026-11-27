package com.akai.app.data

import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query

// ---------------------------------------------------------------------------
// Open-Meteo — free, keyless weather API (https://open-meteo.com).
// No API key exists anywhere in this app; the weather feature works
// out of the box with an internet connection.
// ---------------------------------------------------------------------------

data class GeocodingResponse(
    @SerializedName("results") val results: List<GeoPlace>?
)

data class GeoPlace(
    @SerializedName("name") val name: String,
    @SerializedName("country") val country: String?,
    @SerializedName("latitude") val latitude: Double,
    @SerializedName("longitude") val longitude: Double
)

data class ForecastResponse(
    @SerializedName("current") val current: CurrentWeather?
)

data class CurrentWeather(
    @SerializedName("temperature_2m") val temperature: Double?,
    @SerializedName("relative_humidity_2m") val humidity: Int?,
    @SerializedName("weather_code") val weatherCode: Int?,
    @SerializedName("wind_speed_10m") val windSpeed: Double?
)

data class WeatherInfo(
    val placeName: String,
    val country: String?,
    val temperatureC: Double?,
    val humidity: Int?,
    val condition: String,
    val windKmh: Double?
)

interface GeocodingService {
    @GET("v1/search")
    suspend fun search(
        @Query("name") name: String,
        @Query("count") count: Int = 1,
        @Query("language") language: String = "en",
        @Query("format") format: String = "json"
    ): GeocodingResponse
}

interface ForecastService {
    @GET("v1/forecast")
    suspend fun forecast(
        @Query("latitude") latitude: Double,
        @Query("longitude") longitude: Double,
        @Query("current") current: String = "temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m",
        @Query("timezone") timezone: String = "auto"
    ): ForecastResponse
}

/** WMO weather codes (https://open-meteo.com/en/docs#weathervariables). */
fun weatherCodeDescription(code: Int?): String = when (code) {
    0 -> "clear sky"
    1 -> "mainly clear"
    2 -> "partly cloudy"
    3 -> "overcast"
    45, 48 -> "foggy"
    51, 53, 55 -> "light drizzle"
    56, 57 -> "freezing drizzle"
    61 -> "light rain"
    63 -> "rain"
    65 -> "heavy rain"
    66, 67 -> "freezing rain"
    71 -> "light snow"
    73 -> "snow"
    75 -> "heavy snow"
    77 -> "snow grains"
    80 -> "light rain showers"
    81 -> "rain showers"
    82 -> "violent rain showers"
    85, 86 -> "snow showers"
    95 -> "thunderstorm"
    96, 99 -> "thunderstorm with hail"
    else -> "unknown conditions"
}

class WeatherRepository {
    private val geocoding: GeocodingService = Retrofit.Builder()
        .baseUrl("https://geocoding-api.open-meteo.com/")
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(GeocodingService::class.java)

    private val forecast: ForecastService = Retrofit.Builder()
        .baseUrl("https://api.open-meteo.com/")
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(ForecastService::class.java)

    /** Returns a Result: success with WeatherInfo, failure with the cause. */
    suspend fun getWeather(city: String): Result<WeatherInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val place = geocoding.search(city.trim()).results?.firstOrNull()
                ?: throw IllegalArgumentException("I could not find a place called $city.")
            val current = forecast.forecast(place.latitude, place.longitude).current
            WeatherInfo(
                placeName = place.name,
                country = place.country,
                temperatureC = current?.temperature,
                humidity = current?.humidity,
                condition = weatherCodeDescription(current?.weatherCode),
                windKmh = current?.windSpeed
            )
        }
    }
}
