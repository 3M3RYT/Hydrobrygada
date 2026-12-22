package pl.hydrobrygada.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            createNotificationChannel(this)
        } catch (_: Exception) {}

        setContent {
            val isNightTime = LocalTime.now().hour !in 6..19
            val useDark = isSystemInDarkTheme() || isNightTime
            MaterialTheme(colorScheme = if (useDark) DarkColors else LightColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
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
    var currentWater by remember { mutableIntStateOf(prefs.getInt("current_water", 0)) }
    var scheduleString by remember { mutableStateOf(prefs.getString("schedule", "1,1,2,2,3,3,W,W") ?: "1,1,2,2,3,3,W,W") }

    if (!isOnboarded) {
        OnboardingScreen { goal, sched, s1, s2, s3 ->
            dailyGoal = goal
            scheduleString = sched
            prefs.edit()
                .putBoolean("onboarded", true)
                .putInt("daily_goal", goal)
                .putString("schedule", sched)
                .putInt("s1_start", s1)
                .putInt("s2_start", s2)
                .putInt("s3_start", s3)
                .putString("start_date", LocalDate.now().toString())
                .apply()
            try {
                scheduleNotifications(context)
            } catch (_: Exception) {}
            isOnboarded = true
        }
    } else {
        DashboardScreen(
            dailyGoal = dailyGoal,
            currentWater = currentWater,
            scheduleString = scheduleString,
            onAddWater = { amount ->
                currentWater = (currentWater + amount).coerceAtLeast(0)
                prefs.edit().putInt("current_water", currentWater).apply()
            },
            onResetWater = {
                currentWater = 0
                prefs.edit().putInt("current_water", 0).apply()
            },
            onReconfigure = { isOnboarded = false }
        )
    }
}

@Composable
fun OnboardingScreen(onFinish: (Int, String, Int, Int, Int) -> Unit) {
    val context = LocalContext.current
    var weightSlider by remember { mutableFloatStateOf(80f) }
    var ageSlider by remember { mutableFloatStateOf(30f) }
    var isMale by remember { mutableStateOf(true) }
    var workIntensity by remember { mutableIntStateOf(1) }
    var hotEnvironment by remember { mutableStateOf(false) }
    var caffeineCups by remember { mutableIntStateOf(2) }

    var shift1 by remember { mutableStateOf("6") }
    var shift2 by remember { mutableStateOf("14") }
    var shift3 by remember { mutableStateOf("22") }
    var scheduleList by remember { mutableStateOf(listOf("1", "1", "2", "2", "3", "3", "W", "W")) }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
        if (bitmap != null) {
            try {
                val image = InputImage.fromBitmap(bitmap, 0)
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                recognizer.process(image)
                    .addOnSuccessListener { visionText ->
                        val detected = parseScheduleFromOcr(visionText.text)
                        if (detected.isNotEmpty()) {
                            scheduleList = detected
                            Toast.makeText(context, "Odczytano ${detected.size} dni!", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Nie wykryto zmian (1,2,3,W). Ustaw poniżej.", Toast.LENGTH_LONG).show()
                        }
                    }
                    .addOnFailureListener {
                        Toast.makeText(context, "Błąd skanowania.", Toast.LENGTH_SHORT).show()
                    }
            } catch (_: Exception) {}
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
        if (perms[Manifest.permission.CAMERA] == true) {
            cameraLauncher.launch(null)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 24.dp)
    ) {
        item {
            Text("Twój Profil", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "Ustaw parametry, aby aplikacja precyzyjnie dopasowała cel do Twojego organizmu i pracy.",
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
                            label = { Text("Mężczyzna", modifier = Modifier.padding(vertical = 6.dp)) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !isMale,
                            onClick = { isMale = false },
                            label = { Text("Kobieta", modifier = Modifier.padding(vertical = 6.dp)) },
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
fun scheduleNotifications(context: Context) {
val request = PeriodicWorkRequestBuilder(90, TimeUnit.MINUTES).build()
WorkManager.getInstance(context).enqueueUniquePeriodicWork(
"hydro_reminder",
ExistingPeriodicWorkPolicy.UPDATE,
request
)
}
class WaterReminderWorker(val ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
override fun doWork(): Result {
val prefs = ctx.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE)
val schedule = (prefs.getString("schedule", "1,1,2,2,3,3,W,W") ?: "W").split(",")
val startDate = LocalDate.parse(prefs.getString("start_date", LocalDate.now().toString()))
val days = java.time.temporal.ChronoUnit.DAYS.between(startDate, LocalDate.now()).toInt().coerceAtLeast(0)
val todayShift = schedule[days % schedule.size]
val hour = LocalTime.now().hour
val isSleeping = when (todayShift) {
"3" -> hour in 7..14
"1" -> hour in 22..23 || hour in 0..4
else -> hour in 0..7
}
if (isSleeping) return Result.success()
val addIntent = Intent(ctx, WaterActionReceiver::class.java).apply { action = "ADD_250" }
val pendingAdd = PendingIntent.getBroadcast(ctx, 0, addIntent, PendingIntent.FLAG_IMMUTABLE)
val notification = NotificationCompat.Builder(ctx, "hydro_channel")
.setSmallIcon(android.R.drawable.ic_dialog_info)
.setContentTitle("Czas na wodę! (Zmiana: $todayShift)")
.setContentText("Wypij szklankę wody, aby utrzymać formę na zmianie.")
.addAction(android.R.drawable.ic_input_add, "Wypiłem +250 ml", pendingAdd)
.setAutoCancel(true)
.build()
val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
manager.notify(101, notification)
return Result.success()
}
}
class WaterActionReceiver : BroadcastReceiver() {
override fun onReceive(context: Context, intent: Intent) {
if (intent.action == "ADD_250") {
val prefs = context.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE)
val current = prefs.getInt("current_water", 0)
prefs.edit().putInt("current_water", current + 250).apply()
val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
manager.cancel(101)
Toast.makeText(context, "Dodano +250 ml wody!", Toast.LENGTH_SHORT).show()
}
}
}
fun createNotificationChannel(context: Context) {
val channel = NotificationChannel("hydro_channel", "Przypomnienia o wodzie", NotificationManager.IMPORTANCE_DEFAULT)
val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
manager.createNotificationChannel(channel)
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

fun getSmartTipForShift(shift: String): String {
    val hour = LocalTime.now().hour
    return when (shift) {
        "3" -> if (hour in 21..23 || hour in 0..5) "Nocka w toku: pij małymi łykami co 60–90 min, unikaj cukru przed snem."
        else "Po nocce: uzupełnij płyny zaraz po przebudzeniu."
        "1" -> "I zmiana: wypij szklankę wody po pobudce, zanim sięgniesz po kawę."
        "2" -> "II zmiana: największą część celu zrealizuj między 12:00 a 20:00."
        else -> "Dzień wolny: pij regularnie co 2 godziny, aby utrzymać rytm."
    }
}

fun scheduleNotifications(context: Context) {
    val request = PeriodicWorkRequestBuilder<WaterReminderWorker>(90, TimeUnit.MINUTES).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "hydro_reminder",
        ExistingPeriodicWorkPolicy.UPDATE,
        request
    )
}

class WaterReminderWorker(val ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val prefs = ctx.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE)
        val schedule = (prefs.getString("schedule", "1,1,2,2,3,3,W,W") ?: "W").split(",")
        val startDate = LocalDate.parse(prefs.getString("start_date", LocalDate.now().toString()))
        val days = java.time.temporal.ChronoUnit.DAYS.between(startDate, LocalDate.now()).toInt().coerceAtLeast(0)
        val todayShift = schedule[days % schedule.size]
        val hour = LocalTime.now().hour

        val isSleeping = when (todayShift) {
            "3" -> hour in 7..14
            "1" -> hour in 22..23 || hour in 0..4
            else -> hour in 0..7
        }
        if (isSleeping) return Result.success()

        val addIntent = Intent(ctx, WaterActionReceiver::class.java).apply { action = "ADD_250" }
        val pendingAdd = PendingIntent.getBroadcast(ctx, 0, addIntent, PendingIntent.FLAG_IMMUTABLE)

        val notification = NotificationCompat.Builder(ctx, "hydro_channel")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Czas na wodę! (Zmiana: $todayShift)")
            .setContentText("Wypij szklankę wody, aby utrzymać formę na zmianie.")
            .addAction(android.R.drawable.ic_input_add, "Wypiłem +250 ml", pendingAdd)
            .setAutoCancel(true)
            .build()

        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(101, notification)
        return Result.success()
    }
}

class WaterActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "ADD_250") {
            val prefs = context.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE)
            val current = prefs.getInt("current_water", 0)
            prefs.edit().putInt("current_water", current + 250).apply()
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(101)
            Toast.makeText(context, "Dodano +250 ml wody!", Toast.LENGTH_SHORT).show()
        }
    }
}

fun createNotificationChannel(context: Context) {
    val channel = NotificationChannel("hydro_channel", "Przypomnienia o wodzie", NotificationManager.IMPORTANCE_DEFAULT)
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    manager.createNotificationChannel(channel)
}
