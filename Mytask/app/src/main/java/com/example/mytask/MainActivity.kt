package com.example.mytask

import android.os.Bundle
import android.os.StrictMode
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private val apiKey = "1YMJK4PDYNFO92AD" // Alpha VantageのAPIキー

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val fromCurrencyEdit: EditText = findViewById(R.id.fromCurrencyEdit)
        val toCurrencyEdit: EditText = findViewById(R.id.toCurrencyEdit)
        val fetchButton: Button = findViewById(R.id.fetchButton)
        val resultText: TextView = findViewById(R.id.exchangeRateText)

        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)

        fetchButton.setOnClickListener {
            val fromCurrency = fromCurrencyEdit.text.toString().uppercase()
            val toCurrency = toCurrencyEdit.text.toString().uppercase()

            val urlStr = "https://www.alphavantage.co/query?function=CURRENCY_EXCHANGE_RATE" +
                    "&from_currency=$fromCurrency&to_currency=$toCurrency&apikey=$apiKey"

            try {
                val url = URL(urlStr)
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"

                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()

                val json = JSONObject(response)
                val rateInfo = json.getJSONObject("Realtime Currency Exchange Rate")
                val rate = rateInfo.getString("5. Exchange Rate")

                resultText.text = "$fromCurrency → $toCurrency: $rate"

            } catch (e: Exception) {
                resultText.text = "取得エラー: ${e.message}"
            }
        }
    }
