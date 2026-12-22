package pl.hydrobrygada.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.work.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private const val CHANNEL_ID = "hydro_reminders"
private const val WORK_TAG = "hydro_hydration_worker"

private val LightColors = lightColorScheme(
    primary = Color(0xFF0077B6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCAF0F8),
    onPrimaryContainer = Color(0xFF03045E),
    secondary = Color(0xFF00B4D8),
    background = Color(0xFFF4F8FB),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF082F49),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF22D3EE),
    background = Color(0xFF090D16),
    surface = Color(0xFF111827),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E293B)
)

data class DrinkOption(
    val id: String,
    val name: String,
    val defaultMl: Int,
    val hydrationFactor: Float,
    val icon: ImageVector
)

data class DrinkEntry(
    val rawMl: Int,
    val factor: Float,
    val label: String = "Napój",
    val time: String = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
) {
    val effectiveMl: Int get() = (rawMl * factor).roundToInt()
}

data class GitHubReleaseInfo(
    val tagName: String,
    val apkUrl: String?,
    val notes: String
)

private val defaultDrinks = listOf(
    DrinkOption("water", "Szklanka wody", 250, 1.0f, Icons.Rounded.LocalDrink),
    DrinkOption("bottle", "Butelka", 500, 1.0f, Icons.Rounded.WaterDrop),
    DrinkOption("electro", "Elektrolity", 500, 1.0f, Icons.Rounded.Science),
    DrinkOption("iso", "Izotonik", 330, 0.9f, Icons.Rounded.Bolt),
    DrinkOption("juice", "Sok", 200, 0.9f, Icons.Rounded.LocalBar),
    DrinkOption("tea", "Herbata", 250, 0.85f, Icons.Rounded.EmojiFoodBeverage),
    DrinkOption("coffee", "Kawa", 150, 0.8f, Icons.Rounded.Coffee),
    DrinkOption("energy", "Energetyk", 250, 0.8f, Icons.Rounded.BatteryChargingFull)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        try {
            createNotificationChannel(this)
        } catch (_: Exception) {
        }
        setContent {
            val useDark = isSystemInDarkTheme() || (LocalTime.now().hour !in 6..19)
            MaterialTheme(colorScheme = if (useDark) DarkColors else LightColors) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    HydroBrygadaApp()
                }
            }
        }
    }
}

@Composable
fun HydroBrygadaApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE) }

    var isOnboarded by remember { mutableStateOf(prefs.getBoolean("onboarded", false)) }
    var dailyGoal by remember { mutableIntStateOf(prefs.getInt("daily_goal", 2500)) }
    var scheduleString by remember {
        mutableStateOf(prefs.getString("schedule", "1,1,2,2,3,3,W,W") ?: "1,1,2,2,3,3,W,W")
    }
    var drinkVolumes by remember {
        mutableStateOf(
            defaultDrinks.associate { d ->
                d.id to prefs.getInt("drink_ml_${d.id}", d.defaultMl)
            }
        )
    }
    var entries by remember {
        mutableStateOf(parseDrinkHistory(prefs.getString("drink_history", "")))
    }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
            when (key) {
                "daily_goal" -> dailyGoal = shared.getInt("daily_goal", 2500)
                "schedule" -> scheduleString = shared.getString("schedule", "1,1,2,2,3,3,W,W") ?: "W"
                "onboarded" -> isOnboarded = shared.getBoolean("onboarded", false)
                "drink_history" -> entries = parseDrinkHistory(shared.getString("drink_history", ""))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun persistEntries(updated: List<DrinkEntry>) {
        entries = updated
        saveDrinkHistoryToPrefs(prefs, updated)
    }

    if (!isOnboarded) {
        OnboardingScreen(
            initialWeight = prefs.getFloat("user_weight", 80f),
            initialAge = prefs.getInt("user_age", 30).toFloat(),
            initialIsMale = prefs.getBoolean("user_is_male", true),
            initialWorkIntensity = prefs.getInt("work_intensity", 1),
            initialHotEnv = prefs.getBoolean("hot_env", false),
            initialCaffeine = prefs.getInt("caffeine_cups", 2),
            initialShift1 = prefs.getInt("s1_start", 6).toString(),
            initialShift2 = prefs.getInt("s2_start", 14).toString(),
            initialShift3 = prefs.getInt("s3_start", 22).toString(),
            initialSchedule = scheduleString.split(",").filter { it.isNotBlank() }
                .ifEmpty { listOf("1", "1", "2", "2", "3", "3", "W", "W") }
        ) { goal, sched, s1, s2, s3, weight, age, isMale, workIntensity, hotEnv, caffeine ->
            dailyGoal = goal
            scheduleString = sched
            prefs.edit()
                .putBoolean("onboarded", true)
                .putInt("daily_goal", goal)
                .putString("schedule", sched)
                .putInt("s1_start", s1)
                .putInt("s2_start", s2)
                .putInt("s3_start", s3)
                .putFloat("user_weight", weight)
                .putInt("user_age", age)
                .putBoolean("user_is_male", isMale)
                .putInt("work_intensity", workIntensity)
                .putBoolean("hot_env", hotEnv)
                .putInt("caffeine_cups", caffeine)
                .putString("start_date", LocalDate.now().toString())
                .apply()
            try {
                scheduleNotifications(context)
            } catch (_: Exception) {
            }
            isOnboarded = true
        }
    } else {
        DashboardScreen(
            dailyGoal = dailyGoal,
            entries = entries,
            drinkVolumes = drinkVolumes,
            scheduleString = scheduleString,
            onAddDrink = { drink ->
                val ml = drinkVolumes[drink.id] ?: drink.defaultMl
                val nextList = entries.toMutableList().apply {
                    add(DrinkEntry(rawMl = ml, factor = drink.hydrationFactor, label = drink.name))
                }
                persistEntries(nextList)
            },
            onUpdateDrinkVolume = { drinkId, newMl ->
                val safeMl = newMl.coerceIn(50, 2500)
                drinkVolumes = drinkVolumes.toMutableMap().apply { put(drinkId, safeMl) }
                prefs.edit().putInt("drink_ml_$drinkId", safeMl).apply()
            },
            onUndoLast = {
                if (entries.isNotEmpty()) {
                    persistEntries(entries.dropLast(1))
                }
            },
            onRemoveEntry = { index ->
                if (index in entries.indices) {
                    persistEntries(entries.filterIndexed { i, _ -> i != index })
                }
            },
            onResetWater = {
                persistEntries(emptyList())
            },
            onReconfigure = { isOnboarded = false }
        )
    }
}

@Composable
fun OnboardingScreen(
    initialWeight: Float = 80f,
    initialAge: Float = 30f,
    initialIsMale: Boolean = true,
    initialWorkIntensity: Int = 1,
    initialHotEnv: Boolean = false,
    initialCaffeine: Int = 2,
    initialShift1: String = "6",
    initialShift2: String = "14",
    initialShift3: String = "22",
    initialSchedule: List<String> = listOf("1", "1", "2", "2", "3", "3", "W", "W"),
    onFinish: (
        goal: Int,
        sched: String,
        s1: Int,
        s2: Int,
        s3: Int,
        weight: Float,
        age: Int,
        isMale: Boolean,
        workIntensity: Int,
        hotEnv: Boolean,
        caffeine: Int
    ) -> Unit
) {
    val context = LocalContext.current
    var weightSlider by remember { mutableFloatStateOf(initialWeight.coerceIn(45f, 150f)) }
    var ageSlider by remember { mutableFloatStateOf(initialAge.coerceIn(18f, 75f)) }
    var isMale by remember { mutableStateOf(initialIsMale) }
    var workIntensity by remember { mutableIntStateOf(initialWorkIntensity.coerceIn(0, 2)) }
    var hotEnvironment by remember { mutableStateOf(initialHotEnv) }
    var caffeineCups by remember { mutableIntStateOf(initialCaffeine.coerceIn(0, 10)) }
    var shift1 by remember { mutableStateOf(initialShift1) }
    var shift2 by remember { mutableStateOf(initialShift2) }
    var shift3 by remember { mutableStateOf(initialShift3) }
    var scheduleList by remember { mutableStateOf(initialSchedule) }

    val previewGoal = calculateDailyWaterGoalMl(
        weightKg = weightSlider,
        ageYears = ageSlider.roundToInt(),
        isMale = isMale,
        workIntensity = workIntensity,
        hotEnvironment = hotEnvironment,
        caffeineCups = caffeineCups
    )

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bitmap: Bitmap? ->
        if (bitmap != null) {
            try {
                val image = InputImage.fromBitmap(bitmap, 0)
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    .process(image)
                    .addOnSuccessListener { visionText ->
                        val detected = parseScheduleFromOcr(visionText.text)
                        if (detected.isNotEmpty()) {
                            scheduleList = detected
                            Toast.makeText(context, "Odczytano ${detected.size} dni!", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Nie wykryto zmian (1,2,3,W). Ustaw poniżej.", Toast.LENGTH_LONG).show()
                        }
                    }
            } catch (_: Exception) {
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.CAMERA] == true) {
            cameraLauncher.launch(null)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 24.dp)
    ) {
        item {
            Text("Twój Profil", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "Dopasuj cel do swojego organizmu i pracy zmianowej.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        FilterChip(
                            selected = isMale,
                            onClick = { isMale = true },
                            label = { Text("Mężczyzna") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !isMale,
                            onClick = { isMale = false },
                            label = { Text("Kobieta") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text("Waga: ${weightSlider.roundToInt()} kg", fontWeight = FontWeight.Bold)
                    Slider(value = weightSlider, onValueChange = { weightSlider = it }, valueRange = 45f..150f)
                    Text("Wiek: ${ageSlider.roundToInt()} lat", fontWeight = FontWeight.Bold)
                    Slider(value = ageSlider, onValueChange = { ageSlider = it }, valueRange = 18f..75f)
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Warunki w pracy", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Lekka", "Średnia", "Fizyczna").forEachIndexed { index, label ->
                            FilterChip(
                                selected = workIntensity == index,
                                onClick = { workIntensity = index },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { hotEnvironment = !hotEnvironment }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Switch(checked = hotEnvironment, onCheckedChange = { hotEnvironment = it })
                        Spacer(Modifier.width(12.dp))
                        Text("Gorąca hala / wysoka temperatura")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Kawy / energetyki dziennie:")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (caffeineCups > 0) caffeineCups-- }) {
                                Icon(Icons.Rounded.RemoveCircleOutline, null)
                            }
                            Text("$caffeineCups", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            IconButton(onClick = { if (caffeineCups < 10) caffeineCups++ }) {
                                Icon(Icons.Rounded.AddCircleOutline, null)
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("System 4-brygadowy", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = shift1,
                            onValueChange = { shift1 = it },
                            label = { Text("I zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = shift2,
                            onValueChange = { shift2 = it },
                            label = { Text("II zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = shift3,
                            onValueChange = { shift3 = it },
                            label = { Text("III zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                    Button(
                        onClick = {
                            val toRequest = mutableListOf(Manifest.permission.CAMERA)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                toRequest.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permLauncher.launch(toRequest.toTypedArray())
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = null)
  List<String> = listOf("1", "1", "2", "2", "3", "3", "W", "W"),
    onFinish: (
        goal: Int,
        sched: String,
        s1: Int,
        s2: Int,
        s3: Int,
        weight: Float,
        age: Int,
        isMale: Boolean,
        workIntensity: Int,
        hotEnv: Boolean,
        caffeine: Int
    ) -> Unit
) {
    val context = LocalContext.current
    var weightSlider by remember { mutableFloatStateOf(initialWeight.coerceIn(45f, 150f)) }
    var ageSlider by remember { mutableFloatStateOf(initialAge.coerceIn(18f, 75f)) }
    var isMale by remember { mutableStateOf(initialIsMale) }
    var workIntensity by remember { mutableIntStateOf(initialWorkIntensity.coerceIn(0, 2)) }
    var hotEnvironment by remember { mutableStateOf(initialHotEnv) }
    var caffeineCups by remember { mutableIntStateOf(initialCaffeine.coerceIn(0, 10)) }
    var shift1 by remember { mutableStateOf(initialShift1) }
    var shift2 by remember { mutableStateOf(initialShift2) }
    var shift3 by remember { mutableStateOf(initialShift3) }
    var scheduleList by remember { mutableStateOf(initialSchedule) }

    val previewGoal = calculateDailyWaterGoalMl(
        weightKg = weightSlider,
        ageYears = ageSlider.roundToInt(),
        isMale = isMale,
        workIntensity = workIntensity,
        hotEnvironment = hotEnvironment,
        caffeineCups = caffeineCups
    )

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bitmap: Bitmap? ->
        if (bitmap != null) {
            try {
                val image = InputImage.fromBitmap(bitmap, 0)
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    .process(image)
                    .addOnSuccessListener { visionText ->
                        val detected = parseScheduleFromOcr(visionText.text)
                        if (detected.isNotEmpty()) {
                            scheduleList = detected
                            Toast.makeText(context, "Odczytano ${detected.size} dni!", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Nie wykryto zmian (1,2,3,W). Ustaw poniżej.", Toast.LENGTH_LONG).show()
                        }
                    }
            } catch (_: Exception) {
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.CAMERA] == true) {
            cameraLauncher.launch(null)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 24.dp)
    ) {
        item {
            Text("Twój Profil", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "Dopasuj cel do swojego organizmu i pracy zmianowej.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        FilterChip(
                            selected = isMale,
                            onClick = { isMale = true },
                            label = { Text("Mężczyzna") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !isMale,
                            onClick = { isMale = false },
                            label = { Text("Kobieta") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text("Waga: ${weightSlider.roundToInt()} kg", fontWeight = FontWeight.Bold)
                    Slider(value = weightSlider, onValueChange = { weightSlider = it }, valueRange = 45f..150f)
                    Text("Wiek: ${ageSlider.roundToInt()} lat", fontWeight = FontWeight.Bold)
                    Slider(value = ageSlider, onValueChange = { ageSlider = it }, valueRange = 18f..75f)
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Warunki w pracy", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Lekka", "Średnia", "Fizyczna").forEachIndexed { index, label ->
                            FilterChip(
                                selected = workIntensity == index,
                                onClick = { workIntensity = index },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { hotEnvironment = !hotEnvironment }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Switch(checked = hotEnvironment, onCheckedChange = { hotEnvironment = it })
                        Spacer(Modifier.width(12.dp))
                        Text("Gorąca hala / wysoka temperatura")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Kawy / energetyki dziennie:")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (caffeineCups > 0) caffeineCups-- }) {
                                Icon(Icons.Rounded.RemoveCircleOutline, null)
                            }
                            Text("$caffeineCups", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            IconButton(onClick = { if (caffeineCups < 10) caffeineCups++ }) {
                                Icon(Icons.Rounded.AddCircleOutline, null)
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("System 4-brygadowy", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = shift1,
                            onValueChange = { shift1 = it },
                            label = { Text("I zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = shift2,
                            onValueChange = { shift2 = it },
                            label = { Text("II zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = shift3,
                            onValueChange = { shift3 = it },
                            label = { Text("III zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                    Button(
                        onClick = {
                            val toRequest = mutableListOf(Manifest.permission.CAMERA)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                toRequest.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permLauncher.launch(toRequest.toTypedArray())
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Zeskanuj grafik aparatem")
                    }
                    Text(
                        "Lub dotknij dzień, aby zmienić:",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }
        }

        itemsIndexed(scheduleList) { index, shift ->
            val badgeColor = when (shift) {
NG).show()
                        } else {
                            Toast.makeText(context, "Nie wykryto zmian (1,2,3,W). Ustaw poniżej.", Toast.LENGTH_LONG).show()
                        }
                    }
            } catch (_: Exception) {
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.CAMERA] == true) {
            cameraLauncher.launch(null)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 24.dp)
    ) {
        item {
            Text("Twój Profil", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "Dopasuj cel do swojego organizmu i pracy zmianowej.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        FilterChip(
                            selected = isMale,
                            onClick = { isMale = true },
                            label = { Text("Mężczyzna") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !isMale,
                            onClick = { isMale = false },
                            label = { Text("Kobieta") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text("Waga: ${weightSlider.roundToInt()} kg", fontWeight = FontWeight.Bold)
                    Slider(value = weightSlider, onValueChange = { weightSlider = it }, valueRange = 45f..150f)
                    Text("Wiek: ${ageSlider.roundToInt()} lat", fontWeight = FontWeight.Bold)
                    Slider(value = ageSlider, onValueChange = { ageSlider = it }, valueRange = 18f..75f)
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Warunki w pracy", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Lekka", "Średnia", "Fizyczna").forEachIndexed { index, label ->
                            FilterChip(
                                selected = workIntensity == index,
                                onClick = { workIntensity = index },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { hotEnvironment = !hotEnvironment }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Switch(checked = hotEnvironment, onCheckedChange = { hotEnvironment = it })
                        Spacer(Modifier.width(12.dp))
                        Text("Gorąca hala / wysoka temperatura")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Kawy / energetyki dziennie:")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (caffeineCups > 0) caffeineCups-- }) {
                                Icon(Icons.Rounded.RemoveCircleOutline, null)
                            }
                            Text("$caffeineCups", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            IconButton(onClick = { if (caffeineCups < 10) caffeineCups++ }) {
                                Icon(Icons.Rounded.AddCircleOutline, null)
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("System 4-brygadowy", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = shift1,
                            onValueChange = { shift1 = it },
                            label = { Text("I zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = shift2,
                            onValueChange = { shift2 = it },
                            label = { Text("II zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = shift3,
                            onValueChange = { shift3 = it },
                            label = { Text("III zm.") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                    Button(
                        onClick = {
                            val toRequest = mutableListOf(Manifest.permission.CAMERA)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                toRequest.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permLauncher.launch(toRequest.toTypedArray())
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Zeskanuj grafik aparatem")
                    }
                    Text(
                        "Lub dotknij dzień, aby zmienić:",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }
        }

        itemsIndexed(scheduleList) { index, shift ->
            val badgeColor = when (shift) {
                "1" -> Color(0xFF0284C7)
                "2" -> Color(0xFFD97706)
                "3" -> Color(0xFF7C3AED)
                else -> Color(0xFF059669)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable {
                        val next = when (shift) {
                            "1" -> "2"
                            "2" -> "3"
                            "3" -> "W"
                            else -> "1"
                        }
                        scheduleList = scheduleList.toMutableList().also { it[index] = next }
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Dzień cyklu #${index + 1}", fontWeight = FontWeight.SemiBold)
                Surface(
                    color = badgeColor.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = when (shift) {
                            "1" -> "I Zmiana ($shift1:00)"
                            "2" -> "II Zmiana ($shift2:00)"
                            "3" -> "III Zmiana ($shift3:00)"
                            else -> "Dzień Wolny"
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        fontWeight = FontWeight.Bold,
                        color = badgeColor
                    )
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        if (scheduleList.size < 31) {
                            scheduleList = scheduleList.toMutableList().apply { add("W") }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("+ Dzień wolny")
                }
                Button(
                    onClick = {
                        val baseMl = (weightSlider * 33f).roundToInt()
                        val workBonus = workIntensity * 350
                        val heatBonus = if (hotEnvironment) 500 else 0
                        val sexBonus = if (isMale) 200 else 0
                        val goal = (baseMl + workBonus + heatBonus + sexBonus).coerceIn(1800, 5000)
                        val s1 = shift1.trim().toIntOrNull()?.coerceIn(0, 23) ?: 6
                        val s2 = shift2.trim().toIntOrNull()?.coerceIn(0, 23) ?: 14
                        val s3 = shift3.trim().toIntOrNull()?.coerceIn(0, 23) ?: 22
                        val sched = scheduleList.joinToString(",").ifBlank { "1,1,2,2,3,3,W,W" }
                        onFinish(goal, sched, s1, s2, s3)
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Zapisz")
                }
            }
        }
    }
}

@Composable
fun DashboardScreen(
    dailyGoal: Int,
    entries: List<DrinkEntry>,
    drinkVolumes: Map<String, Int>,
    scheduleString: String,
    onAddDrink: (DrinkOption) -> Unit,
    onUpdateDrinkVolume: (String, Int) -> Unit,
    onUndoLast: () -> Unit,
    onRemoveEntry: (Int) -> Unit,
    onResetWater: () -> Unit,
    onReconfigure: () -> Unit
) {
    val totalEffectiveMl = entries.sumOf { it.effectiveMl }
    val progress = if (dailyGoal > 0) (totalEffectiveMl.toFloat() / dailyGoal).coerceIn(0f, 1.5f) else 0f
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 500),
        label = "hydration_progress"
    )

    var selectedDrinkForEdit by remember { mutableStateOf<DrinkOption?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 18.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("HydroBrygada", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        "Grafik: $scheduleString",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onReconfigure) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Konfiguracja")
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val ringColor = MaterialTheme.colorScheme.primary
                    val trackColor = MaterialTheme.colorScheme.surfaceVariant
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(160.dp)) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val stroke = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Round)
                            drawArc(trackColor, 0f, 360f, false, style = stroke)
                            drawArc(ringColor, -90f, animatedProgress * 360f, false, style = stroke)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "$totalEffectiveMl ml",
                                fontSize = 24.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                "cel: $dailyGoal ml",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = onUndoLast, enabled = entries.isNotEmpty()) {
                            Icon(Icons.Rounded.Undo, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Cofnij")
                        }
                        OutlinedButton(onClick = onResetWater, enabled = entries.isNotEmpty()) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Reset")
                        }
                    }
                }
            }
        }

        item {
            Text("Szybki wpis", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }

        itemsIndexed(defaultDrinks.chunked(2)) { _, rowDrinks ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                rowDrinks.forEach { drink ->
                    val currentMl = drinkVolumes[drink.id] ?: drink.defaultMl
                    Card(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onAddDrink(drink) },
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(drink.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                IconButton(
                                    onClick = { selectedDrinkForEdit = drink },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Zmień pojemność", modifier = Modifier.size(16.dp))
                                }
                            }
                            Text(drink.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("$currentMl ml", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                        }
                    }
                }
                if (rowDrinks.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }

        if (entries.isNotEmpty()) {
            item {
                Text("Dzisiejsza historia", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            itemsIndexed(entries.reversed()) { revIndex, entry ->
                val actualIndex = entries.lastIndex - revIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("${entry.label} • ${entry.time}", fontWeight = FontWeight.SemiBold)
                        Text("${entry.rawMl} ml (efektywnie ${entry.effectiveMl} ml)", fontSize = 12.sp)
                    }
                    IconButton(onClick = { onRemoveEntry(actualIndex) }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Usuń wpis")
                    }
                }
            }
        }
    }

    selectedDrinkForEdit?.let { drink ->
        var mlInput by remember(drink.id) {
            mutableStateOf((drinkVolumes[drink.id] ?: drink.defaultMl).toString())
        }
        AlertDialog(
            onDismissRequest = { selectedDrinkForEdit = null },
            title = { Text("Pojemność: ${drink.name}") },
            text = {
                OutlinedTextField(
                    value = mlInput,
                    onValueChange = { mlInput = it.filter(Char::isDigit) },
                    label = { Text("Mililitry (50–2500)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = mlInput.toIntOrNull()
                        if (parsed != null) {
                            onUpdateDrinkVolume(drink.id, parsed)
                        }
                        selectedDrinkForEdit = null
                    }
                ) {
                    Text("Zapisz")
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedDrinkForEdit = null }) {
                    Text("Anuluj")
                }
            }
        )
    }
}

private fun parseDrinkHistory(raw: String?): List<DrinkEntry> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.split(";").mapNotNull { part ->
        val cols = part.split("|")
        if (cols.size < 4) return@mapNotNull null
        val rawMl = cols[0].toIntOrNull() ?: return@mapNotNull null
        val factor = cols[1].toFloatOrNull() ?: 1.0f
        DrinkEntry(rawMl = rawMl, factor = factor, label = cols[2], time = cols[3])
    }
}

private fun saveDrinkHistoryToPrefs(prefs: SharedPreferences, entries: List<DrinkEntry>) {
    val serialized = entries.joinToString(";") { e ->
        "${e.rawMl}|${e.factor}|${e.label.replace("|", "/")}|${e.time}"
    }
    prefs.edit().putString("drink_history", serialized).apply()
}

private fun createNotificationChannel(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Przypomnienia o nawodnieniu",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }
}

private fun scheduleNotifications(context: Context) {
    val request = PeriodicWorkRequestBuilder<HydrationWorker>(2, TimeUnit.HOURS)
        .addTag(WORK_TAG)
        .build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        WORK_TAG,
        ExistingPeriodicWorkPolicy.UPDATE,
        request
    )
}

class HydrationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {
    override fun doWork(): Result {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("HydroBrygada")
            .setContentText("Czas na szklankę wody na zmianie!")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(1001, notification)
        return Result.success()
    }
}

fun parseScheduleFromOcr(rawText: String): List<String> {
    val tokens = rawText.uppercase().split(Regex("[\\s,;|/\\-]+"))
    val result = mutableListOf<String>()
    for (token in tokens) {
        when (token.trim()) {
            "1", "I", "R", "RANO" -> result.add("1")
            "2", "II", "P", "POP" -> result.add("2")
            "3", "III", "N", "NOC" -> result.add("3")
            "W", "WOLNE", "X", "0", "U" -> result.add("W")
        }
    }
    return result.take(31)
}
