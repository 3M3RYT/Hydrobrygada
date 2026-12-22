package pl.hydrobrygada.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class GitHubReleaseInfo(
    val tagName: String,
    val apkUrl: String?,
    val notes: String
)

private fun normalizeVersionTag(tag: String): List<Int> =
    tag.removePrefix("v").removePrefix("V")
        .split(".", "-", "_")
        .mapNotNull { it.toIntOrNull() }

private fun isNewerVersion(remoteTag: String, currentVersionName: String): Boolean {
    val remote = normalizeVersionTag(remoteTag)
    val current = normalizeVersionTag(currentVersionName)
    val maxLen = maxOf(remote.size, current.size)
    for (i in 0 until maxLen) {
        val r = remote.getOrElse(i) { 0 }
        val c = current.getOrElse(i) { 0 }
        if (r != c) return r > c
    }
    return false
}

suspend fun fetchLatestGitHubRelease(owner: String, repo: String): GitHubReleaseInfo? =
    withContext(Dispatchers.IO) {
        val url = URL("https://api.github.com/repos/$owner/$repo/releases/latest")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "HydroBrygada-App")
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        try {
            if (conn.responseCode !in 200..299) return@withContext null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "")
            val notes = json.optString("body", "")
            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", null)
                        break
                    }
                }
            }
            if (tag.isBlank()) null else GitHubReleaseInfo(tag, apkUrl, notes)
        } finally {
            conn.disconnect()
        }
    }

suspend fun downloadAndInstallApk(
    context: Context,
    apkUrl: String,
    onProgress: (Int) -> Unit
): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        val outDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apkFile = File(outDir, "hydrobrygada-update.apk")
        val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "HydroBrygada-App")
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("Błąd pobierania APK (HTTP ${conn.responseCode})")
            }
            val total = conn.contentLength.coerceAtLeast(1)
            conn.inputStream.use { input ->
                apkFile.outputStream().use { output ->
                    val buffer = ByteArray(8 * 1024)
                    var readTotal = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        readTotal += read
                        val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                        withContext(Dispatchers.Main) { onProgress(pct) }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }

        val authority = "${context.packageName}.fileprovider"
        val apkUri: Uri = FileProvider.getUriForFile(context, authority, apkFile)

        withContext(Dispatchers.Main) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
                error("Zezwól na instalację z tego źródła i kliknij ponownie.")
            }

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
        }
    }
}

@Composable
fun GitHubUpdateCard(
    modifier: Modifier = Modifier,
    owner: String = "3M3RYT",
    repo: String = "Hydrobrygada"
) {
    val context = LocalContext.current
    var updatesExpanded by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var latestRelease by remember { mutableStateOf<GitHubReleaseInfo?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    val currentVersion = remember(context) {
        try {
            val pInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            pInfo.versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    val hasUpdate = latestRelease?.let { isNewerVersion(it.tagName, currentVersion) } == true

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (hasUpdate) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { updatesExpanded = !updatesExpanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        if (hasUpdate) "Dostępna aktualizacja (${latestRelease?.tagName})" else "Aktualizacje GitHub",
                        fontWeight = FontWeight.Bold
                    )
                }
                Icon(
                    if (updatesExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = "Rozwiń"
                )
            }

            AnimatedVisibility(visible = updatesExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Obecna wersja: $currentVersion", fontSize = 13.sp)
                    updateStatus?.let { Text(it, fontSize = 13.sp) }
                    downloadProgress?.let { pct ->
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                       OutlinedButton(
                enabled = !checkingUpdate && downloadProgress == null,
                onClick = {
                    checkingUpdate = true
                    updateStatus = "Sprawdzanie GitHuba..."
                    scope.launch {
                        val rel = fetchLatestGitHubRelease(owner, repo)
                        latestRelease = rel
                        checkingUpdate = false
                        updateStatus = when {
                            rel == null -> "Nie udało się pobrać informacji o release."
                            isNewerVersion(rel.tagName, currentVersion) ->
                                "Nowa wersja ${rel.tagName} jest gotowa do pobrania."
                            else -> "Masz najnowszą wersję (${rel.tagName})."
                        }
                    }
                }
            ) {
                Text("Sprawdź")
         }

                        if (hasUpdate && latestRelease?.apkUrl != null) {
                            Button(
                                enabled = downloadProgress == null,
                                onClick = {
                                    val url = latestRelease!!.apkUrl!!
                                    downloadProgress = 0
                                    updateStatus = "Pobieranie APK..."
                                    scope.launch {
                                        val res = downloadAndInstallApk(context, url) { pct ->
                                            downloadProgress = pct
                                        }
                                        downloadProgress = null
                                        updateStatus = res.fold(
                                            onSuccess = { "Otwarto instalator pakietu." },
                                            onFailure = { it.message ?: "Błąd instalacji." }
                                        )
                                    }
                                }
                            ) {
                                Text("Zainstaluj")
                            }
                        }
                    }
                }
            }
        }
    }
}
private enum class AppScreen {
    Home,
    Settings
}

@Composable
private fun HydroBrygadaApp() {
    var currentScreen by remember { mutableStateOf(AppScreen.Home) }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (currentScreen) {
                AppScreen.Home -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "HydroBrygada",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedButton(onClick = { currentScreen = AppScreen.Settings }) {
                            Text("Ustawienia")
                        }
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Pulpit główny", fontWeight = FontWeight.Bold)
                            Text(
                                "Tutaj podepniesz swój właściwy ekran roboczy. Aktualizacje są schowane w Ustawieniach.",
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                AppScreen.Settings -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Ustawienia",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedButton(onClick = { currentScreen = AppScreen.Home }) {
                            Text("Wróć")
                        }
                    }

                    GitHubUpdateCard(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                File(filesDir, "crash.txt").writeText(throwable.stackTraceToString())
            } catch (_: Exception) {
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        setContent {
            MaterialTheme {
                HydroBrygadaApp()
            }
        }
    }
}
