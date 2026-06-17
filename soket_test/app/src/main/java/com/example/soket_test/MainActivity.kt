package com.example.soket_test

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column // 追加: 縦に並べるため
import androidx.compose.foundation.layout.Spacer // 追加: 余白のため
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height // 追加
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button // 追加: ボタンを使うため
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment // 追加
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp // 追加
import com.example.soket_test.ui.theme.Soket_testTheme
import java.io.PrintWriter
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Soket_testTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    // ここで画面を作っています
                    Greeting(
                        name = "Android",
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}

// 通信処理の関数
fun sendSocketMessage() {
    // GlobalScopeは推奨ではありませんが、テスト用としてはOKです
    GlobalScope.launch(Dispatchers.IO) {
        try {
            // 【重要】ここのIPアドレスをラズパイのもの（例: 192.168.11.5 など）に変えてください！
            val ipAddress = "10.192.118.155"
            val port = 12345

            val socket = Socket(ipAddress, port)

            // データ送信
            val output = PrintWriter(socket.getOutputStream(), true)
            output.println("Hello from Socket!")

            socket.close()
            println("送信完了") // Logcatで確認用
        } catch (e: Exception) {
            e.printStackTrace()
            println("送信エラー: ${e.message}")
        }
    }
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    // Columnを使って、テキストとボタンを縦に並べます
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = "Hello $name!")

        Spacer(modifier = Modifier.height(20.dp)) // 少し隙間を空ける

        // ここにボタンを追加
        Button(onClick = {
            // ボタンが押されたら通信関数を実行！
            sendSocketMessage()
        }) {
            Text(text = "ラズパイに送信")
        }
    }
}

@Preview(showBackground = true)
@Composable
fun GreetingPreview() {
    Soket_testTheme {
        Greeting("Android")
    }
}