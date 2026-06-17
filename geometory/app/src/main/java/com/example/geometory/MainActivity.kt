package com.example.geometory

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.location.Geocoder
import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit
import com.google.ai.client.generativeai.GenerativeModel

// ==========================================
// 1. Data Classes (Models)
// ==========================================


// ==========================================
// 2. API Interfaces
// ==========================================

interface OpenMeteoService {
    @GET("v1/forecast")
    suspend fun getForecast(
        @Query("latitude") lat: Double,
        @Query("longitude") lon: Double,
        // ★修正: precipitation をパラメータに明示
        @Query("hourly") hourly: String = "temperature_2m,relative_humidity_2m,precipitation,weathercode,wind_speed_10m,shortwave_radiation",
        @Query("daily") daily: String = "weathercode,temperature_2m_max,temperature_2m_min",
        @Query("forecast_days") days: Int = 7,
        @Query("timezone") timezone: String = "Asia/Tokyo"
    ): OpenMeteoResponse
}

interface RaspberryPiService {
    @GET("/history")
    suspend fun getHistory(@Query("limit") limit: Int = 168): List<ApiHistoryEntry>
}



// ==========================================
// 4. ViewModel
// ==========================================

class AgriViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("AgriPrefs", Context.MODE_PRIVATE)

    // 設定関連
    var targetIp by mutableStateOf(prefs.getString("ip", "192.168.1.15") ?: "192.168.1.15")
    var apiPort by mutableStateOf("8000")
    var mqttPort by mutableStateOf("1883")

    // ★場所設定
    var inputLat by mutableStateOf("35.6895") // 初期値: 東京
    var inputLon by mutableStateOf("139.6917")
    var inputAddress by mutableStateOf("")

    // 表示データ
    var weatherResponse by mutableStateOf<OpenMeteoResponse?>(null)
    var currentData by mutableStateOf<SensorData?>(null)
    var statusMessage by mutableStateOf("待機中...")
    var isDailyMode by mutableStateOf(true) // true=今日(24h), false=週間(7days)
    var isMqttConnected by mutableStateOf(false)


    var geminiApiKey by mutableStateOf(prefs.getString("gemini_key", "") ?: "")

    var adviceText by mutableStateOf("データ取得後にAIが診断します")
    var isAnalyzing by mutableStateOf(false)

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build()
    private var mqttClient: MqttClient? = null

    fun saveSettings() {
        prefs.edit()
            .putString("ip", targetIp)
            .putString("gemini_key", geminiApiKey) // ★追加
            .apply()
        connectMqttForUI()
        fetchData()
    }

    fun fetchData() {
        viewModelScope.launch {
            statusMessage = "データ取得中..."

            // ★修正: 入力された緯度経度を使用
            val lat = inputLat.toDoubleOrNull() ?: 35.6895
            val lon = inputLon.toDoubleOrNull() ?: 139.6917

            try {
                // 1. Open-Meteo API
                val weatherDeferred = async(Dispatchers.IO) {
                    try {
                        Retrofit.Builder().baseUrl("https://api.open-meteo.com/").client(client)
                            .addConverterFactory(MoshiConverterFactory.create(moshi)).build()
                            .create(OpenMeteoService::class.java)
                            .getForecast(lat, lon)
                    } catch (e: Exception) {
                        e.printStackTrace(); null
                    }
                }

                // 2. Raspberry Pi API
                val sensorDeferred = async(Dispatchers.IO) {
                    try {
                        val url = "http://$targetIp:$apiPort/"
                        Retrofit.Builder().baseUrl(url).client(client)
                            .addConverterFactory(MoshiConverterFactory.create(moshi)).build()
                            .create(RaspberryPiService::class.java)
                            .getHistory(limit = 168)
                    } catch (e: Exception) {
                        null
                    }
                }

                val weather = weatherDeferred.await()
                val history = sensorDeferred.await()

                if (weather != null) {
                    if (history != null && history.isNotEmpty()) {
                        weather.hourly.soil_moisture_history =
                            history.mapNotNull { it.soil_moist }.take(weather.hourly.time.size)
                        weather.hourly.soil_temperature_history =
                            history.mapNotNull { it.soil_temp }.take(weather.hourly.time.size)
                    }
                    weatherResponse = weather
                    statusMessage = "✅ データ更新完了 ($lat, $lon)"
                    askGeminiAdvice()
                } else {
                    statusMessage = "❌ 天気APIエラー"
                }
            } catch (e: Exception) {
                statusMessage = "エラー: ${e.message}"
            }
        }
    }
    fun askGeminiAdvice() {
        if (geminiApiKey.isBlank()) {
            adviceText = "設定画面でGemini APIキーを入力してください"
            return
        }
        val weather = weatherResponse?.hourly
        val sensor = currentData

        // データがまだない場合はスキップ
        if (weather == null) return

        viewModelScope.launch {
            isAnalyzing = true
            adviceText = "AIが思考中..."
            try {
                // プロンプト（命令文）の作成
                val currentTemp = weather.temperature_2m.firstOrNull() ?: 0f
                val currentRain = weather.precipitation.firstOrNull() ?: 0f
                val currentwind= weather.wind_speed_10m.firstOrNull() ?: 0f
                val sunwave=weather .shortwave_radiation.firstOrNull() ?: 0f  // 日射量
                val nono=weather.weathercode.firstOrNull() ?: 0f
                val soilMoist = sensor?.soil_moist ?: "不明"
                val soilTemp = sensor?.soil_temp ?: "不明"

                val prompt = """
                    あなたは農業の専門家だ。以下の環境データ、今農家が気を付けることを30文字以内の日本語でアドバイスして。
                    天気${nono}
                    気温${currentTemp}度
                    直近の降水量${currentRain}mm
                    日射量${sunwave}W/m^3
                    風速${currentwind}m/s
                    土壌水分: ${soilMoist}%
                    土壌温度: ${soilTemp}度
                    文体は簡潔に。挨拶は不要。
                """.trimIndent()

                // Gemini 1.5 Flash (高速・軽量モデル) を使用
                val generativeModel = GenerativeModel(
                    modelName = "gemini-2.5-flash",  // ← ここを修正
                    apiKey = geminiApiKey
                )

                val response = generativeModel.generateContent(prompt)
                adviceText = response.text?.trim() ?: "アドバイスを生成できませんでした"

            } catch (e: Exception) {
                // エラーの詳細を表示するように変更しておくとデバッグしやすいです
                adviceText = "AIエラー: ${e.message}"
                e.printStackTrace()
            } finally {
                isAnalyzing = false
            }
        }
    }
    // ★追加: 住所検索
    fun searchLocationFromAddress() {
        if (inputAddress.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val geocoder = Geocoder(getApplication(), Locale.getDefault())

                @Suppress("DEPRECATION")
                val addresses = geocoder.getFromLocationName(inputAddress, 1)

                if (!addresses.isNullOrEmpty()) {
                    val location = addresses[0]
                    withContext(Dispatchers.Main) {
                        inputLat = location.latitude.toString()
                        inputLon = location.longitude.toString()
                        fetchData() // 座標更新後に再取得
                    }
                } else {
                    withContext(Dispatchers.Main) { statusMessage = "住所が見つかりませんでした" }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { statusMessage = "住所検索エラー: ${e.message}" }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun useCurrentLocation(context: Context) {
        // 1. 実行時の権限チェック (Manifestに書いてあっても、ユーザーが許可していない場合があるため)
        val hasFinePermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val hasCoarsePermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFinePermission && !hasCoarsePermission) {
            statusMessage = "⚠️ 位置情報の権限が許可されていません"
            return
        }

        // 2. 位置情報の取得開始
        statusMessage = "🛰️ 現在地を取得中..."
        try {
            val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)

            // lastLocation は「最後に確認された位置情報」を取得します（省電力で高速）
            fusedLocationClient.lastLocation.addOnSuccessListener { location: Location? ->
                if (location != null) {
                    // 取得成功
                    inputLat = location.latitude.toString()
                    inputLon = location.longitude.toString()
                    statusMessage = "✅ 現在地を取得しました"

                    // 座標が入ったのでデータを更新
                    fetchData()
                } else {
                    // 権限はあるが、位置情報がまだない場合（エミュレータやGPSオフ直後など）
                    statusMessage = "⚠️ 位置情報を取得できませんでした (null)"
                }
            }.addOnFailureListener { e ->
                statusMessage = "❌ エラー: ${e.message}"
            }
        } catch (e: SecurityException) {
            statusMessage = "❌ 権限エラーが発生しました"
        } catch (e: Exception) {
            statusMessage = "❌ エラー: ${e.message}"
        }
    }

    fun connectMqttForUI() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (mqttClient?.isConnected == true) mqttClient?.disconnect()
                val brokerUrl = "tcp://$targetIp:$mqttPort"
                mqttClient = MqttClient(
                    brokerUrl,
                    "AndroidUI_${System.currentTimeMillis()}",
                    MemoryPersistence()
                )
                val options =
                    MqttConnectOptions().apply { isCleanSession = true; connectionTimeout = 5 }

                mqttClient?.connect(options)

                // ★追加: 接続成功したら true にする
                isMqttConnected = true
                statusMessage = "✅ ラズパイに接続しました"

                mqttClient?.subscribe("farm/+/data")

                mqttClient?.setCallback(object : MqttCallback {
                    override fun connectionLost(cause: Throwable?) {
                        // ★追加: 切断されたら false にする
                        isMqttConnected = false
                        // メインスレッドでUI更新が必要な場合があるため、statusMessageの更新などは注意
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        // ... (データ受信処理はそのまま) ...

                        // データが来たということは接続されている
                        isMqttConnected = true
                    }
                })
            } catch (e: Exception) {
                // ★追加: 接続失敗時
                isMqttConnected = false
                statusMessage = "❌ MQTT接続エラー: ${e.message}"
            }
        }
    }
}

// ==========================================
// 5. UI (Screens & Components)
// ==========================================

class MainActivity : ComponentActivity() {
    @RequiresApi(Build.VERSION_CODES.O)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { MainScreen() } }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: AgriViewModel = viewModel()) {
    val context = LocalContext.current

    // アプリ起動時にデータを取得
    LaunchedEffect(Unit) {
        viewModel.fetchData()
        viewModel.connectMqttForUI()
        try {
            val intent = Intent(context, AgriMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        } catch (e: Exception) { }
    }

    // 設定画面の表示切り替えフラグ
    var showSettings by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (showSettings) "設定" else "Agri Monitor Pro") },
                // 設定画面表示中は「戻る」、通常時は「設定ボタン」を表示
                navigationIcon = {
                    if (showSettings) {
                        IconButton(onClick = { showSettings = false }) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "戻る")
                        }
                    }
                },
                actions = {
                    if (!showSettings) {
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Default.Settings, contentDescription = "設定")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            )
        }
    ) { p ->
        // フラグに応じて画面を切り替え
        if (showSettings) {
            SettingsPanel(viewModel, Modifier.padding(p)) { showSettings = false }
        } else {
            Dashboard(viewModel, Modifier.padding(p))
        }
    }
}

// === 統合された設定画面 (IP設定機能を追加) ===
@Composable
fun SettingsPanel(viewModel: AgriViewModel, modifier: Modifier, onClose: () -> Unit) {
    val context = LocalContext.current

    // 権限リクエストのためのランチャー
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val isGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (isGranted) {
            viewModel.useCurrentLocation(context)
        } else {
            viewModel.statusMessage = "⚠️ 権限が拒否されました"
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        // --- 1. 場所の設定 ---
        Text("📍 場所の設定", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))

        // 住所検索
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = viewModel.inputAddress,
                onValueChange = { viewModel.inputAddress = it },
                label = { Text("住所・地名 (例: 京都)") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            Button(onClick = { viewModel.searchLocationFromAddress() }) { Text("検索") }
        }
        Spacer(Modifier.height(12.dp))

        // 座標入力
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = viewModel.inputLat,
                onValueChange = { viewModel.inputLat = it },
                label = { Text("緯度") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            OutlinedTextField(
                value = viewModel.inputLon,
                onValueChange = { viewModel.inputLon = it },
                label = { Text("経度") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
        }
        Spacer(Modifier.height(12.dp))

        // GPSボタン
        OutlinedButton(
            onClick = {
                val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

                if (hasFine || hasCoarse) {
                    viewModel.useCurrentLocation(context)
                } else {
                    locationPermissionLauncher.launch(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("📡 現在地 (GPS) を取得")
        }

        Divider(Modifier.padding(vertical = 24.dp))

        // --- 2. 接続設定 (★ここが今回の追加機能) ---
        Text("🔗 接続設定 (Raspberry Pi)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))

        // IPアドレス入力欄
        OutlinedTextField(
            value = viewModel.targetIp,
            onValueChange = { viewModel.targetIp = it },
            label = { Text("IPアドレス (例: 192.168.1.15)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Spacer(Modifier.height(8.dp))

        // ポート設定（必要であれば変更可能に）
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = viewModel.apiPort,
                onValueChange = { viewModel.apiPort = it },
                label = { Text("API Port") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            OutlinedTextField(
                value = viewModel.mqttPort,
                onValueChange = { viewModel.mqttPort = it },
                label = { Text("MQTT Port") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
        }

        Divider(Modifier.padding(vertical = 24.dp))

        // --- 3. AI設定 ---
        Text("🤖 AI設定 (Gemini API)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = viewModel.geminiApiKey,
            onValueChange = { viewModel.geminiApiKey = it },
            label = { Text("Gemini API Key") },
            placeholder = { Text("AIzaSy...") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Spacer(Modifier.height(32.dp))

        // --- 保存ボタン ---
        Button(
            onClick = {
                viewModel.saveSettings() // ここでIPなどの設定が保存され、再接続される
                onClose()
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) {
            Text("設定を保存して再接続", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.height(50.dp)) // スクロール余白
    }
}

// === メイン画面（グラフと天気のみ） ===
@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun Dashboard(viewModel: AgriViewModel, modifier: Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 16.dp)
    ) {
        // ★修正: AIアドバイスカード
        Card(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
        ) {
            Column(Modifier.padding(16.dp)) {
                // タイトルとボタンを横並びにする Row
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("🤖 AIアドバイス", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

                    // ボタン
                    Button(
                        onClick = { viewModel.askGeminiAdvice() },
                        enabled = !viewModel.isAnalyzing && viewModel.weatherResponse != null,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        if (viewModel.isAnalyzing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Geminiに聞く", fontSize = 12.sp)
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // アドバイス本文
                Text(
                    text = viewModel.adviceText,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // --- 期間切り替えボタン ---
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.Center) {
            FilterChip(
                selected = viewModel.isDailyMode,
                onClick = { viewModel.isDailyMode = true },
                label = { Text("今日 (24h)") },
                modifier = Modifier.padding(end = 8.dp)
            )
            FilterChip(
                selected = !viewModel.isDailyMode,
                onClick = { viewModel.isDailyMode = false },
                label = { Text("週間 (7days)") }
            )
        }

        // 天気予報
        if (viewModel.weatherResponse != null) {
            SectionTitle("天気予報")
            WeatherForecastList(viewModel.weatherResponse!!, viewModel.isDailyMode)
            Spacer(Modifier.height(24.dp))
        }

        // リアルタイムデータ
        if (viewModel.currentData != null) {
            SectionTitle("現在値 (Realtime)")
            val d = viewModel.currentData!!
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusCard("水分", "${d.soil_moist}%", Color(0xFF4CAF50), Modifier.weight(1f))
                StatusCard("地温", "${d.soil_temp}°C", Color(0xFFFF9800), Modifier.weight(1f))
            }
            Spacer(Modifier.height(24.dp))
        }

        // グラフ描画
        if (viewModel.weatherResponse != null) {
            val hourly = viewModel.weatherResponse!!.hourly
            val limit = if (viewModel.isDailyMode) 24 else hourly.time.size
            val timeLabels = hourly.time.take(limit)
            fun <T> slice(list: List<T>) = list.take(limit)

            SectionTitle("環境・気象グラフ")
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val cardWidth = Modifier.width(340.dp)
                GraphCard("🌡️ 気温", slice(hourly.temperature_2m), timeLabels, "°C", Color.Red, viewModel.isDailyMode, cardWidth)
                GraphCard("💧 湿度", slice(hourly.relative_humidity_2m), timeLabels, "%", Color.Blue, viewModel.isDailyMode, cardWidth)
                GraphCard("🌧️ 降水量", slice(hourly.precipitation), timeLabels, "mm", Color.Cyan, viewModel.isDailyMode, cardWidth)
                GraphCard("🍃 風速", slice(hourly.wind_speed_10m), timeLabels, "m/s", Color.Green, viewModel.isDailyMode, cardWidth)
                GraphCard("☀️ 日射量", slice(hourly.shortwave_radiation), timeLabels, "W/m²", Color(0xFFFFD700), viewModel.isDailyMode, cardWidth)
            }

            // センサー履歴グラフ
            if (hourly.soil_moisture_history.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                SectionTitle("センサー履歴")
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val cardWidth = Modifier.width(340.dp)
                    GraphCard("🌱 土壌水分", slice(hourly.soil_moisture_history), timeLabels, "%", Color(0xFF4CAF50), viewModel.isDailyMode, cardWidth)
                    GraphCard("🌡️ 土壌温度", slice(hourly.soil_temperature_history), timeLabels, "°C", Color(0xFFFF9800), viewModel.isDailyMode, cardWidth)
                }
            }
            Spacer(Modifier.height(48.dp))

        } else {
            // ローディング中
            Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(8.dp))
                    Text(viewModel.statusMessage)
                }
            }
        }
    }
}
// === 以下、共通コンポーネント（変更なし） ===

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp)
    )
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun GraphCard(
    title: String,
    data: List<Float>,
    timeLabels: List<String>,
    unit: String,
    color: Color,
    isDailyMode: Boolean,
    modifier: Modifier
) {
    Card(
        modifier = modifier,
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("単位: $unit", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            Spacer(Modifier.height(12.dp))

            if (data.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth().height(150.dp).background(Color(0xFFEEEEEE), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text("⚠️ データ取得失敗", color = Color.Gray)
                }
            } else {
                ChartCanvas(data, timeLabels, unit, color, isDailyMode)
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun ChartCanvas(
    data: List<Float>,
    timeLabels: List<String>,
    unit: String,
    color: Color,
    isDailyMode: Boolean
) {
    val maxVal = (data.maxOrNull() ?: 10f)
    val minVal = (data.minOrNull() ?: 0f)
    val yRange = maxVal - minVal
    val yMax = maxVal + (if(yRange==0f) 1f else yRange) * 0.1f
    val yMin = minVal - (if(yRange==0f) 1f else yRange) * 0.1f
    val range = yMax - yMin

    Box(Modifier.fillMaxWidth().height(150.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val graphBottom = h - 40f

            val textPaint = Paint().apply {
                this.color = android.graphics.Color.DKGRAY
                this.textSize = 24f
                this.typeface = Typeface.DEFAULT
                this.textAlign = Paint.Align.CENTER
            }
            val path = Path()
            val stepX = w / (data.size - 1).coerceAtLeast(1)

            data.forEachIndexed { i, v ->
                val x = i * stepX
                val y = graphBottom - ((v - yMin) / range * graphBottom)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)

                val interval = if (isDailyMode) 4 else 24
                if (i % interval == 0 && i < timeLabels.size) {
                    val rawTime = timeLabels[i]
                    val label = try {
                        val dt = LocalDateTime.parse(rawTime)
                        if (isDailyMode) "${dt.hour}:00" else "${dt.monthValue}/${dt.dayOfMonth}"
                    } catch(e: Exception) { "" }

                    drawLine(color = Color.LightGray.copy(alpha=0.5f), start = Offset(x, 0f), end = Offset(x, graphBottom), strokeWidth = 2f)
                    drawContext.canvas.nativeCanvas.drawText(label, x, h - 5f, textPaint)
                }
            }
            drawPath(path, color, style = Stroke(5f))
        }
        Column(Modifier.padding(4.dp)) {
            Text("Max: ${String.format("%.1f", maxVal)}", fontSize = 10.sp, color = Color.Gray)
            Text("Min: ${String.format("%.1f", minVal)}", fontSize = 10.sp, color = Color.Gray)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun WeatherForecastList(data: OpenMeteoResponse, isDailyMode: Boolean) {
    val now = LocalDateTime.now()
    val currentHourIndex = if (isDailyMode) {
        data.hourly.time.indexOfFirst {
            try { LocalDateTime.parse(it).isAfter(now.minusHours(1)) } catch (e: Exception) { false }
        }.coerceAtLeast(0)
    } else { 0 }

    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Text(
                text = if (isDailyMode) "時間ごとの予報 (24h)" else "週間予報 (7days)",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
            )

            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                val loopCount = if (isDailyMode) 24 else 7

                for (i in 0 until loopCount) {
                    val index = if (isDailyMode) currentHourIndex + i else i
                    val maxIndex = if (isDailyMode) data.hourly.time.size else data.daily.time.size
                    if (index >= maxIndex) break

                    var timeLabel = ""
                    var iconCode = 0
                    var mainText = ""
                    var subText = ""

                    if (isDailyMode) {
                        val dateStr = data.hourly.time[index]
                        iconCode = data.hourly.weathercode.getOrNull(index) ?: 0
                        val temp = data.hourly.temperature_2m.getOrNull(index) ?: 0f
                        val precip = data.hourly.precipitation.getOrNull(index) ?: 0f

                        timeLabel = try {
                            val dt = LocalDateTime.parse(dateStr)
                            if (dt.hour == 0) "${dt.dayOfMonth}日" else "${dt.hour}:00"
                        } catch (e: Exception) { "" }
                        mainText = "${temp.toInt()}°"
                        subText = if (precip > 0) "☔${precip}mm" else ""
                    } else {
                        val dateStr = data.daily.time[index]
                        iconCode = data.daily.weathercode.getOrNull(index) ?: 0
                        val maxT = data.daily.temperature_2m_max.getOrNull(index) ?: 0f
                        val minT = data.daily.temperature_2m_min.getOrNull(index) ?: 0f

                        timeLabel = try {
                            val date = LocalDate.parse(dateStr)
                            "${date.monthValue}/${date.dayOfMonth}"
                        } catch (e: Exception) { "" }
                        mainText = "${maxT.toInt()}°/${minT.toInt()}°"
                    }

                    Column(Modifier.padding(end = 16.dp).width(if (isDailyMode) 60.dp else 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(timeLabel, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text(getWeatherIcon(iconCode), fontSize = 28.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(mainText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        if (subText.isNotEmpty()) {
                            Text(subText, style = MaterialTheme.typography.labelSmall, color = Color.Blue, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

fun getWeatherIcon(code: Int): String {
    return when (code) {
        0 -> "☀️" ; 1, 2, 3 -> "⛅" ; 45, 48 -> "🌫️" ; 51, 53, 55 -> "🌦️"
        61, 63, 65 -> "☔" ; 80, 81, 82 -> "⛈️" ; 95, 96, 99 -> "⚡" ; 71, 73, 75, 77 -> "☃️"
        else -> "❓"
    }
}

@Composable
fun StatusCard(label: String, value: String, color: Color, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.1f))) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            Text(value, style = MaterialTheme.typography.titleMedium, color = color, fontWeight = FontWeight.Bold)
        }
    }
}