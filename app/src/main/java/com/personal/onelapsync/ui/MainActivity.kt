package com.personal.onelapsync.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.personal.onelapsync.data.onelap.OnelapClient
import com.personal.onelapsync.data.store.SyncStore
import com.personal.onelapsync.data.strava.StravaClient
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var store: SyncStore
    private lateinit var onelapClient: OnelapClient
    private lateinit var stravaClient: StravaClient

    private val authMessage = mutableStateOf<String?>(null)
    private val authVersion = mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SyncStore(applicationContext)
        onelapClient = OnelapClient()
        stravaClient = StravaClient(store)

        handleOAuthIntent(intent)

        setContent {
            MaterialTheme {
                MainScreen(
                    context = this,
                    store = store,
                    onelapClient = onelapClient,
                    stravaClient = stravaClient,
                    externalMessage = authMessage.value,
                    authVersion = authVersion.value,
                    onConsumeExternalMessage = { authMessage.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOAuthIntent(intent)
    }

    private fun handleOAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "onelapsync" || data.host != "oauth") return

        val error = data.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            authMessage.value = "Strava 授权取消/失败: $error"
            return
        }

        val code = data.getQueryParameter("code") ?: return
        authMessage.value = "正在换取 Strava Token..."
        lifecycleScope.launch {
            stravaClient.exchangeCode(code)
                .onSuccess {
                    authMessage.value = "Strava 授权成功！"
                    authVersion.value++
                }
                .onFailure {
                    authMessage.value = "Strava Token 换取失败: ${it.message}"
                }
        }
    }
}
