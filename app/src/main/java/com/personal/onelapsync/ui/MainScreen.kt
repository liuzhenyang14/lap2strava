package com.personal.onelapsync.ui

import android.content.Context
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.personal.onelapsync.data.model.OnelapActivity
import com.personal.onelapsync.data.onelap.OnelapClient
import com.personal.onelapsync.data.store.SyncStore
import com.personal.onelapsync.data.strava.StravaClient
import com.personal.onelapsync.work.SyncWorker
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    context: Context,
    store: SyncStore,
    onelapClient: OnelapClient,
    stravaClient: StravaClient,
    externalMessage: String?,
    authVersion: Int,
    onConsumeExternalMessage: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf("就绪") }
    var isBusy by remember { mutableStateOf(false) }

    var settings by remember(authVersion) { mutableStateOf(store.loadSettings()) }
    var activities by remember { mutableStateOf<List<OnelapActivity>>(emptyList()) }
    var syncedKeys by remember { mutableStateOf(store.getSyncedKeys()) }
    var stravaMatchedIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var stravaHistory by remember { mutableStateOf<List<com.personal.onelapsync.data.model.StravaActivitySummary>>(emptyList()) }
    var currentPage by remember { mutableIntStateOf(1) }
    var onlyMissing by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    LaunchedEffect(externalMessage) {
        if (!externalMessage.isNullOrBlank()) {
            statusText = externalMessage
            settings = store.loadSettings()
            onConsumeExternalMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Lap2Strava") })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("同步") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("设置") }
                )
            }

            if (statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
                HorizontalDivider()
            }

            if (selectedTab == 0) {
                SyncTab(
                    activities = activities,
                    syncedKeys = syncedKeys,
                    stravaMatchedIds = stravaMatchedIds,
                    onlyMissing = onlyMissing,
                    onToggleOnlyMissing = { onlyMissing = it },
                    isBusy = isBusy,
                    isStravaReady = settings.isStravaAuthorized,
                    onRefresh = {
                        scope.launch {
                            isBusy = true
                            val s = store.loadSettings()
                            if (s.onelapAccount.isBlank() || s.onelapPassword.isBlank()) {
                                statusText = "请先到「设置」填写顽鹿账号密码"
                                isBusy = false
                                return@launch
                            }
                            statusText = "正在登录顽鹿..."
                            onelapClient.login(s.onelapAccount, s.onelapPassword)
                                .onSuccess { session ->
                                    statusText = "登录成功 (${session.rawSummary})，正在拉取第 1 页记录..."
                                    onelapClient.fetchRecentActivities(apiKey = s.onelapApiKey, page = 1)
                                        .onSuccess { list ->
                                            currentPage = 1
                                            activities = list
                                            syncedKeys = store.getSyncedKeys()
                                            if (s.isStravaAuthorized) {
                                                statusText = "已拉取 ${list.size} 条顽鹿记录，正在通过 Strava API 比对..."
                                                stravaClient.fetchRecentActivities(perPage = 100, maxPages = 2)
                                                    .onSuccess { stravaList ->
                                                        stravaHistory = stravaList
                                                        val matched = mutableMapOf<String, String>()
                                                        list.forEach { act ->
                                                            stravaClient.matchesAnyStravaActivity(act, stravaList)?.let { m ->
                                                                matched[act.fileKey] = m.name.ifBlank { "id=${m.id}" }
                                                            }
                                                        }
                                                        stravaMatchedIds = matched
                                                        val missingCount = list.count { it.fileKey !in matched && it.fileKey !in syncedKeys }
                                                        statusText = "已比对 Strava (${stravaList.size} 条)：本页 ${list.size} 条中有 $missingCount 条未上传"
                                                    }
                                                    .onFailure { err ->
                                                        statusText = "已拉取 ${list.size} 条顽鹿记录（Strava 比对失败，可重新授权: ${err.message}）"
                                                    }
                                            } else {
                                                statusText = "拉取到 ${list.size} 条记录（授权 Strava 后可自动比对未上传项）"
                                            }
                                        }
                                        .onFailure { statusText = it.message ?: "拉取失败" }
                                }
                                .onFailure { statusText = it.message ?: "登录失败" }
                            isBusy = false
                        }
                    },
                    onLoadNextPage = {
                        scope.launch {
                            isBusy = true
                            val s = store.loadSettings()
                            val nextPage = currentPage + 1
                            statusText = "正在加载第 $nextPage 页..."
                            onelapClient.fetchRecentActivities(apiKey = s.onelapApiKey, page = nextPage)
                                .onSuccess { more ->
                                    if (more.isEmpty()) {
                                        statusText = "没有更多记录了"
                                    } else {
                                        currentPage = nextPage
                                        val existingIds = activities.map { it.fileKey }.toSet()
                                        val merged = activities + more.filter { it.fileKey !in existingIds }
                                        activities = merged
                                        if (stravaHistory.isNotEmpty()) {
                                            val matched = stravaMatchedIds.toMutableMap()
                                            more.forEach { act ->
                                                stravaClient.matchesAnyStravaActivity(act, stravaHistory)?.let { m ->
                                                    matched[act.fileKey] = m.name.ifBlank { "id=${m.id}" }
                                                }
                                            }
                                            stravaMatchedIds = matched
                                        }
                                        val missingCount = merged.count { it.fileKey !in stravaMatchedIds && it.fileKey !in syncedKeys }
                                        statusText = "已加载到第 $nextPage 页，共 ${merged.size} 条（未上传 $missingCount 条）"
                                    }
                                }
                                .onFailure { statusText = it.message ?: "加载下一页失败" }
                            isBusy = false
                        }
                    },
                    onTestDownload = { activity ->
                        scope.launch {
                            isBusy = true
                            statusText = "正在测试下载 ${activity.title} FIT..."
                            onelapClient.downloadFitFile(activity)
                                .onSuccess { bytes ->
                                    statusText = "FIT 下载成功！大小 ${bytes.size / 1024} KB（已校验 .FIT 文件头）"
                                }
                                .onFailure { statusText = it.message ?: "下载失败" }
                            isBusy = false
                        }
                    },
                    onSyncSingle = { activity ->
                        scope.launch {
                            isBusy = true
                            statusText = "正在下载 ${activity.title} FIT..."
                            onelapClient.downloadFitFile(activity)
                                .onSuccess { bytes ->
                                    statusText = "已下载 ${bytes.size / 1024} KB，正在上传 Strava..."
                                    stravaClient.uploadFit(
                                        fitBytes = bytes,
                                        fileName = "${activity.fileKey}.fit",
                                        activityName = activity.title
                                    ).onSuccess { res ->
                                        val dup = res.error?.contains("duplicate", ignoreCase = true) == true
                                        if (res.activityId != null || dup) {
                                            store.markSynced(activity.fileKey)
                                            syncedKeys = store.getSyncedKeys()
                                            statusText = if (dup) {
                                                "Strava 已存在该记录，已标记同步"
                                            } else {
                                                "上传成功！activity_id=${res.activityId}"
                                            }
                                        } else {
                                            statusText = "上传状态: ${res.status} / ${res.error ?: "处理中"}"
                                        }
                                    }.onFailure { statusText = it.message ?: "上传失败" }
                                }
                                .onFailure { statusText = it.message ?: "下载失败" }
                            isBusy = false
                        }
                    }
                )
            } else {
                SettingsTab(
                    initialAccount = settings.onelapAccount,
                    initialPassword = settings.onelapPassword,
                    initialApiKey = settings.onelapApiKey,
                    initialClientId = settings.stravaClientId,
                    initialClientSecret = settings.stravaClientSecret,
                    isStravaAuthorized = settings.isStravaAuthorized,
                    autoSyncEnabled = settings.autoSyncEnabled,
                    onSave = { account, password, apiKey, clientId, clientSecret ->
                        store.saveAccountSettings(account, password, apiKey, clientId, clientSecret)
                        settings = store.loadSettings()
                        statusText = "设置已保存"
                    },
                    onAuthorizeStrava = { clientId, clientSecret, account, password, apiKey ->
                        store.saveAccountSettings(account, password, apiKey, clientId, clientSecret)
                        settings = store.loadSettings()
                        if (clientId.isBlank()) {
                            statusText = "请先填写 Strava Client ID"
                        } else {
                            val url = stravaClient.buildAuthorizeUrl(clientId)
                            CustomTabsIntent.Builder().build().launchUrl(context, url)
                        }
                    },
                    onDisconnectStrava = {
                        store.clearStravaTokens()
                        settings = store.loadSettings()
                        statusText = "已清除 Strava 授权"
                    },
                    onToggleAutoSync = { enabled ->
                        store.setAutoSyncEnabled(enabled)
                        SyncWorker.schedule(context, enabled)
                        settings = store.loadSettings()
                        statusText = if (enabled) "已开启每小时后台同步" else "已关闭后台同步"
                    }
                )
            }
        }
    }
}

@Composable
private fun SyncTab(
    activities: List<OnelapActivity>,
    syncedKeys: Set<String>,
    stravaMatchedIds: Map<String, String>,
    onlyMissing: Boolean,
    onToggleOnlyMissing: (Boolean) -> Unit,
    isBusy: Boolean,
    isStravaReady: Boolean,
    onRefresh: () -> Unit,
    onLoadNextPage: () -> Unit,
    onTestDownload: (OnelapActivity) -> Unit,
    onSyncSingle: (OnelapActivity) -> Unit
) {
    val displayed = if (onlyMissing) {
        activities.filter { it.fileKey !in syncedKeys && it.fileKey !in stravaMatchedIds }
    } else {
        activities
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(onClick = onRefresh, enabled = !isBusy) {
                Text(if (isBusy) "处理中..." else "拉取并比对")
            }
            if (activities.isNotEmpty()) {
                OutlinedButton(onClick = onLoadNextPage, enabled = !isBusy) {
                    Text("加载下一页")
                }
            }
        }

        if (activities.isNotEmpty() && isStravaReady) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            ) {
                Text("只看 Strava 未上传的记录", style = MaterialTheme.typography.bodySmall)
                Switch(checked = onlyMissing, onCheckedChange = onToggleOnlyMissing)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (activities.isEmpty()) {
            Text(
                text = "暂无记录。先在「设置」中填入顽鹿账号密码和 Strava 应用信息，再点击上方按钮。",
                style = MaterialTheme.typography.bodyMedium
            )
            return
        }

        if (displayed.isEmpty()) {
            Text(
                text = "当前已加载的 ${activities.size} 条记录在 Strava 里都已存在！点「加载下一页」可继续往前查。",
                style = MaterialTheme.typography.bodyMedium
            )
            return
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(displayed, key = { it.fileKey }) { item ->
                val isSynced = item.fileKey in syncedKeys
                val matchedStravaName = stravaMatchedIds[item.fileKey]
                val alreadyExists = isSynced || matchedStravaName != null
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        val metrics = buildList {
                            add(formatTime(item.startTimeEpochSec))
                            add("%.2f km".format(item.distanceMeters / 1000.0))
                            add(formatDuration(item.durationSec))
                            if (item.avgSpeedKmh > 0.0) add("均速 %.1f".format(item.avgSpeedKmh))
                            if (item.avgHeartBpm > 0) add("心率 ${item.avgHeartBpm}")
                            if (item.avgPowerW > 0) add("功率 ${item.avgPowerW}W")
                        }.joinToString(" · ")
                        Text(
                            text = metrics,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = when {
                                    isSynced -> "已上传"
                                    matchedStravaName != null -> "Strava 已有: $matchedStravaName"
                                    else -> "未上传"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { onTestDownload(item) },
                                    enabled = !isBusy
                                ) {
                                    Text("测试下载")
                                }
                                Button(
                                    onClick = { onSyncSingle(item) },
                                    enabled = !isBusy && !alreadyExists && isStravaReady
                                ) {
                                    Text(if (alreadyExists) "已有" else "上传 Strava")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    initialAccount: String,
    initialPassword: String,
    initialApiKey: String,
    initialClientId: String,
    initialClientSecret: String,
    isStravaAuthorized: Boolean,
    autoSyncEnabled: Boolean,
    onSave: (String, String, String, String, String) -> Unit,
    onAuthorizeStrava: (String, String, String, String, String) -> Unit,
    onDisconnectStrava: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit
) {
    var account by remember(initialAccount) { mutableStateOf(initialAccount) }
    var password by remember(initialPassword) { mutableStateOf(initialPassword) }
    var apiKey by remember(initialApiKey) { mutableStateOf(initialApiKey) }
    var clientId by remember(initialClientId) { mutableStateOf(initialClientId) }
    var clientSecret by remember(initialClientSecret) { mutableStateOf(initialClientSecret) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("顽鹿运动账号", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = account,
            onValueChange = { account = it },
            label = { Text("手机号 / 邮箱") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("密码") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text("顽鹿 API Key（用于接口签名）") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        Text("Strava API 应用", style = MaterialTheme.typography.titleMedium)
        Text(
            text = "授权回调域 (Authorization Callback Domain) 填: oauth",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = clientId,
            onValueChange = { clientId = it },
            label = { Text("Client ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = clientSecret,
            onValueChange = { clientSecret = it },
            label = { Text("Client Secret") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { onSave(account, password, apiKey, clientId, clientSecret) }) {
                Text("保存设置")
            }
            if (!isStravaAuthorized) {
                OutlinedButton(
                    onClick = { onAuthorizeStrava(clientId, clientSecret, account, password, apiKey) }
                ) {
                    Text("授权 Strava")
                }
            } else {
                OutlinedButton(onClick = onDisconnectStrava) {
                    Text("断开 Strava")
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("后台自动同步", style = MaterialTheme.typography.titleSmall)
                Text("每小时在有网络时检查并上传新记录", style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = autoSyncEnabled,
                onCheckedChange = onToggleAutoSync
            )
        }
    }
}

private fun formatTime(epochSec: Long): String {
    if (epochSec <= 0L) return "未知时间"
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    return fmt.format(Date(epochSec * 1000L))
}

private fun formatDuration(sec: Long): String {
    if (sec <= 0L) return "--"
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
