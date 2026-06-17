package com.example.flask_kadai

import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

class MainActivity : AppCompatActivity() {

    private val client = OkHttpClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val etIpAddress = findViewById<EditText>(R.id.etIpAddress)
        val etPort = findViewById<EditText>(R.id.etPort)
        val btnSend = findViewById<Button>(R.id.btnSend)


        val wvResult = findViewById<WebView>(R.id.wvResult)

        btnSend.setOnClickListener {
            val ip = etIpAddress.text.toString().trim()
            val port = etPort.text.toString().trim()

            if (ip.isEmpty() || port.isEmpty()) {
                // WebViewに簡易的なエラーメッセージを表示
                wvResult.loadDataWithBaseURL(null, "<p style='color:red;'>IPアドレスとポート番号を入力してください</p>", "text/html", "utf-8", null)
                return@setOnClickListener
            }

            wvResult.loadDataWithBaseURL(null, "<p>通信中...</p>", "text/html", "utf-8", null)

            sendGetRequest(ip, port, wvResult)
        }
    }

    private fun sendGetRequest(ip: String, port: String, wvResult: WebView) {
        val endpoint = "/"
        val url = "http://$ip:$port$endpoint"

        val request = Request.Builder()
            .url(url)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("FlaskClient", "通信失敗: ${e.message}")

                runOnUiThread {
                    // 通信失敗時もWebViewに表示
                    val errorHtml = "<h3>通信失敗しました。</h3><p>エラー: ${e.message}</p>"
                    wvResult.loadDataWithBaseURL(null, errorHtml, "text/html", "utf-8", null)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val responseBody = response.body?.string() ?: "データが空です"

                    runOnUiThread {
                        if (response.isSuccessful) {
                            Log.d("FlaskClient", "通信成功")

                            wvResult.loadDataWithBaseURL(null, responseBody, "text/html", "utf-8", null)

                        } else {
                            Log.e("FlaskClient", "エラーコード: ${response.code}")
                            val serverErrorHtml = "<h3>サーバーエラーが発生しました。</h3><p>ステータスコード: ${response.code}</p>"
                            wvResult.loadDataWithBaseURL(null, serverErrorHtml, "text/html", "utf-8", null)
                        }
                    }
                }
            }
        })
    }
}