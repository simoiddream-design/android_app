package com.example.geometory

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.*
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence

class AgriMonitorService : Service() {

    private var mqttClient: MqttClient? = null
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    companion object {
        const val CHANNEL_ID = "AgriMonitorChannel"
        const val NOTIFICATION_ID = 1
        const val ALERT_ID = 2
        var isForeground = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Agri Monitor")
            .setContentText("センサー監視中...")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        startForeground(NOTIFICATION_ID, notification)

        val prefs = getSharedPreferences("AgriPrefs", Context.MODE_PRIVATE)
        val targetIp = prefs.getString("ip", "192.168.1.15") ?: "192.168.1.15"
        val mqttPort = prefs.getString("mqtt_port", "1883") ?: "1883"

        connectMqtt(targetIp, mqttPort)

        return START_STICKY
    }

    override fun onDestroy() {
        try {
            mqttClient?.disconnect()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        serviceJob.cancel()
        super.onDestroy()
    }

    private fun connectMqtt(ip: String, port: String) {
        serviceScope.launch {
            try {
                val brokerUrl = "tcp://$ip:$port"
                val clientId = "AndroidService_${System.currentTimeMillis()}"

                mqttClient = MqttClient(brokerUrl, clientId, MemoryPersistence())
                val options = MqttConnectOptions().apply {
                    isCleanSession = true
                    connectionTimeout = 10
                    keepAliveInterval = 20
                    isAutomaticReconnect = true
                }

                mqttClient?.connect(options)
                mqttClient?.subscribe("farm/+/data")

                mqttClient?.setCallback(object : MqttCallback {
                    override fun connectionLost(cause: Throwable?) {}
                    override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        message?.let {
                            val json = String(it.payload)
                            checkSensorData(json)
                        }
                    }
                })

            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun checkSensorData(json: String) {
        try {
            val adapter = moshi.adapter(SensorData::class.java)
            val data = adapter.fromJson(json)

            if (data != null) {
                val moisture = data.soil_moist ?: 0f
                if (moisture > 0 && moisture < 30.0f && !isForeground) {
                    sendAlertNotification("⚠️ 水切れ注意！", "土壌水分が低下しています: ${moisture}%")
                }

                val temp = data.air_temp ?: 0f
                if (temp > 35.0f && !isForeground) {
                    sendAlertNotification("🥵 高温警報", "気温が危険なレベルです: ${temp}°C")
                }
            }
        } catch (e: Exception) {
            // パースエラー無視
        }
    }

    private fun sendAlertNotification(title: String, content: String) {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(ALERT_ID, notification)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Agri Monitor Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }
}