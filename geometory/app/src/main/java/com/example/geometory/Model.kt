package com.example.geometory

import com.squareup.moshi.JsonClass

// === 1. MQTT用 (変更なし) ===
@JsonClass(generateAdapter = true)
data class SensorData(
    val sensor_id: String? = null,
    val ph: Float? = null,
    val pf: Float? = null,
    val soil_moist: Float? = null,
    val soil_temp: Float? = null,
    val ec: Float? = null,
    val air_temp: Float? = null,
    val air_humid: Float? = null
)

// === 2. API履歴用 (変更なし) ===
@JsonClass(generateAdapter = true)
data class ApiHistoryEntry(
    val timestamp: String,
    val sensor_id: String,
    val ph: Float?,
    val pf: Float?,
    val soil_moist: Float?,
    val soil_temp: Float?,
    val ec: Float?,
    val air_temp: Float?,
    val air_humid: Float?
)

// === 3. Open-Meteo用 (大幅追加) ===
@JsonClass(generateAdapter = true)
data class OpenMeteoResponse(
    val hourly: HourlyForecastData,
    val daily: DailyForecastData // 週間予報用に追加
)

@JsonClass(generateAdapter = true)
data class HourlyForecastData(
    val time: List<String>,
    val temperature_2m: List<Float>,
    val relative_humidity_2m: List<Float>, // 湿度
    val precipitation: List<Float>,        // 降水量
    val wind_speed_10m: List<Float>,       // 風速
    val shortwave_radiation: List<Float>,  // 日射量
    val weathercode: List<Int>,

    // ラズパイ履歴用 (アプリ内で結合)
    var soil_moisture_history: List<Float> = emptyList(),
    var soil_temperature_history: List<Float> = emptyList(),
    var ph_history: List<Float> = emptyList(),
    var ec_history: List<Float> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DailyForecastData(
    val time: List<String>,
    val weathercode: List<Int>,
    val temperature_2m_max: List<Float>,
    val temperature_2m_min: List<Float>
)