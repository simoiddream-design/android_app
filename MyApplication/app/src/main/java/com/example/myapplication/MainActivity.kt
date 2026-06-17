package com.example.myapplication

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private val client = OkHttpClient()
    private val apiKey = "1YMJK4PDYNFO92AD"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val countryEdit: EditText = findViewById(R.id.fromCurrencyEdit) // 国名入力
        val toCurrencyEdit: EditText = findViewById(R.id.toCurrencyEdit) // 変換先通貨入力
        val fetchButton: Button = findViewById(R.id.fetchButton)
        val resultText: TextView = findViewById(R.id.exchangeRateText)

        fetchButton.setOnClickListener {
            val countryName = countryEdit.text.toString()
            val toCurrency = toCurrencyEdit.text.toString().uppercase()

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    // ① 国名から通貨コードを取得
                    val countryUrl = "https://restcountries.com/v3.1/name/$countryName"
                    val countryReq = Request.Builder().url(countryUrl).build()
                    val countryRes = client.newCall(countryReq).execute()
                    val countryBody = countryRes.body?.string()

                    if (countryBody != null) {
                        val jsonArray = JSONArray(countryBody)
                        val country = jsonArray.getJSONObject(0)
                        val currencies = country.getJSONObject("currencies")
                        val fromCurrency = currencies.keys().next() // 最初の通貨コードを取得

                        // ② 通貨コードで為替レートを取得
                        val rateUrl = "https://www.alphavantage.co/query?function=CURRENCY_EXCHANGE_RATE" +
                                "&from_currency=$fromCurrency&to_currency=$toCurrency&apikey=$apiKey"

                        val rateReq = Request.Builder().url(rateUrl).build()
                        val rateRes = client.newCall(rateReq).execute()
                        val rateBody = rateRes.body?.string()

                        if (rateBody != null) {
                            val json = JSONObject(rateBody)
                            if (json.has("Realtime Currency Exchange Rate")) {
                                val rateInfo = json.getJSONObject("Realtime Currency Exchange Rate")
                                val rate = rateInfo.getString("5. Exchange Rate")

                                runOnUiThread {
                                    resultText.text = "$countryName ($fromCurrency) → $toCurrency: $rate"
                                }
                            } else {
                                runOnUiThread {
                                    resultText.text = "為替情報が取得できませんでした"
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        resultText.text = "取得エラー: ${e.message}"
                    }
                }
            }
        }
    }
}