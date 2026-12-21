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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.LocalDrink
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createNotificationChannel(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF0288D1))) {
                HydroBrygadaApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HydroBrygadaApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE) }

    var isOnboarded by remember { mutableStateOf(prefs.getBoolean("onboarded", false)) }
    var dailyGoal by remember { mutableIntStateOf(prefs.getInt("daily_goal", 2500)) }
    var currentWater by remember { mutableIntStateOf(prefs.getInt("current_water", 0)) }
    var scheduleString by remember { mutableStateOf(prefs.getString("schedule", "1,1,2,2,3,3,W,W") ?: "1,1,2,2,3,3,W,W") }
    var shift1Start by remember { mutableIntStateOf(prefs.getInt("s1_start", 6)) }
    var shift2Start by remember { mutableIntStateOf(prefs.getInt("s2_start", 14)) }
    var shift3Start by remember { mutableIntStateOf(prefs.getInt("s3_start", 22)) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LaunchedEffect(Unit) {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(perms.toTypedArray())
    }

    if (!isOnboarded) {
        OnboardingScreen { goal, sched, s1, s2, s3 ->
            dailyGoal = goal
            scheduleString = sched
            shift1Start = s1
            shift2Start = s2
            shift3Start = s3
            prefs.edit()
                .putBoolean("onboarded", true)
                .putInt("daily_goal", goal)
                .putString("schedule", sched)
                .putInt("s1_start", s1)
                .putInt("s2_start", s2)
                .putInt("s3_start", s3)
                .putString("start_date", LocalDate.now().toString())
                .apply()
            scheduleNotifications(context)
            isOnboarded = true
        }
    } else {
        DashboardScreen(
            dailyGoal = dailyGoal,
            currentWater = currentWater,
            scheduleString = scheduleString,
            onAddWater = { amount ->
                currentWater += amount
                prefs.edit().putInt("current_water", currentWater).apply()
            },
            onResetWater = {
                currentWater = 0
                prefs.edit().putInt("current_water", 0).apply()
            },
            onUpdateSchedule = { newSched ->
                scheduleString = newSched
                prefs.edit().putString("schedule", newSched).apply()
            },
            onReconfigure = { isOnboarded = false }
        )
    }
}

@Composable
fun OnboardingScreen(onFinish: (Int, String, Int, Int, Int) -> Unit) {
    val context = LocalContext.current
    var weight by remember { mutableStateOf("80") }
    var age by remember { mutableStateOf("30") }
    var isMale by remember { mutableStateOf(true) }
    var workIntensity by remember { mutableIntStateOf(1) } // 0: lekka, 1: umiarkowana, 2: ciężka/fizyczna
    var hotEnvironment by remember { mutableStateOf(false) }
    var caffeineCups by remember { mutableStateOf("2") }

    var shift1 by remember { mutableStateOf("6") }
    var shift2 by remember { mutableStateOf("14") }
    var shift3 by remember { mutableStateOf("22") }
    var scheduleList by remember { mutableStateOf(listOf("1", "1", "2", "2", "3", "3", "W", "W")) }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
        if (bitmap != null) {
            val image = InputImage.fromBitmap(bitmap, 0)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    val detected = parseScheduleFromOcr(visionText.text)
                    if (detected.isNotEmpty()) {
                        scheduleList = detected
                        Toast.makeText(context, "Odczytano ${detected.size} dni z grafiku!", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(context, "Nie wykryto symboli zmian (1, 2, 3, W). Ustaw ręcznie poniżej.", Toast.LENGTH_LONG).show()
                    }
                }
                .addOnFailureListener {
                    Toast.makeText(context, "Błąd skanowania zdjęcia.", Toast.LENGTH_SHORT).show()
                }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Konfiguracja Profilu i Grafiku", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Wypełnij dane, aby wyliczyć precyzyjne zapotrzebowanie na wodę.", fontSize = 14.sp, color = Color.Gray)
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = isMale, onClick = { isMale = true }, label = { Text("Mężczyzna") })
                FilterChip(selected = !isMale, onClick = { isMale = false }, label = { Text("Kobieta") })
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = weight, onValueChange = { weight = it }, label = { Text("Waga (kg)") }, modifier = Modifier.weight(1f))
                OutlinedTextField(value = age, onValueChange = { age = it }, label = { Text("Wiek") }, modifier = Modifier.weight(1f))
            }
        }

        item {
            Text("Charakter pracy:", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Lekka", "Umiarkowana", "Ciężka fizyczna").forEachIndexed { index, label ->
                    FilterChip(
                        selected = workIntensity == index,
                        onClick = { workIntensity = index },
                        label = { Text(label) }
                    )
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = hotEnvironment, onCheckedChange = { hotEnvironment = it })
                Text("Praca w wysokiej temperaturze / na gorącej hali")
            }
            OutlinedTextField(
                value = caffeineCups,
                onValueChange = { caffeineCups = it },
                label = { Text("Ilość kaw / energetyków dziennie") },
                modifier = Modifier.fillMaxWidth()
            )
        }

        item {
            HorizontalDivider()
            Text("Godziny rozpoczęcia zmian (np. 6, 14, 22):", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = shift1, onValueChange = { shift1 = it }, label = { Text("I zm.") }, modifier = Modifier.weight(1f))
                OutlinedTextField(value = shift2, onValueChange = { shift2 = it }, label = { Text("II zm.") }, modifier = Modifier.weight(1f))
                OutlinedTextField(value = shift3, onValueChange = { shift3 = it }, label = { Text("III zm.") }, modifier = Modifier.weight(1f))
            }
        }

        item {
            Text("Twój Grafik (zeskanuj aparatem lub kliknij dzień, aby zmienić):", fontWeight = FontWeight.SemiBold)
            Button(
                onClick = { cameraLauncher.launch(null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.CameraAlt, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Zeskanuj grafik aparatem (OCR)")
            }
        }

        itemsIndexed(scheduleList) { index, shift ->
            Row(
modifier = Modifier
.fillMaxWidth()
.background(Color(0xFFF0F4F8), RoundedCornerShape(8.dp))
.clickable {
val next = when (shift) {
"1" -> "2"
"2" -> "3"
"3" -> "W"
else -> "1"
}
scheduleList = scheduleList.toMutableList().also { it[index] = next }
}
.padding(12.dp),
horizontalArrangement = Arrangement.SpaceBetween
) {
Text("Dzień cyklu #${index + 1}", fontWeight = FontWeight.Medium)
Text(
text = when (shift) {
"1" -> "I Zmiana (${shift1}:00)"
"2" -> "II Zmiana (${shift2}:00)"
"3" -> "III Zmiana (${shift3}:00)"
else -> "Dzień Wolny"
},
fontWeight = FontWeight.Bold,
color = Color(0xFF0288D1)
)
}
}
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
OutlinedButton(
onClick = { scheduleList = scheduleList + "W" },
modifier = Modifier.weight(1f)
) { Text("+ Dodaj dzień") }
if (scheduleList.size > 1) {
OutlinedButton(
onClick = { scheduleList = scheduleList.dropLast(1) },
modifier = Modifier.weight(1f)
) { Text("- Usuń dzień") }
}
}
}
item {
Button(
onClick = {
val w = weight.toFloatOrNull() ?: 75f
val a = age.toIntOrNull() ?: 30
val c = caffeineCups.toIntOrNull() ?: 0
var goal = (w * (if (isMale) 35f else 31f)).toInt()
if (a > 55) goal -= 200
goal += when (workIntensity) {
1 -> 400
2 -> 800
else -> 0
}
if (hotEnvironment) goal += 500
goal += c * 150
onFinish(
goal,
scheduleList.joinToString(","),
shift1.toIntOrNull() ?: 6,
shift2.toIntOrNull() ?: 14,
shift3.toIntOrNull() ?: 22
)
},
modifier = Modifier.fillMaxWidth().height(54.dp)
) {
Text("Zapisz i uruchom aplikację", fontSize = 16.sp)
}
}
}
}
@Composable
fun DashboardScreen(
dailyGoal: Int,
currentWater: Int,
scheduleString: String,
onAddWater: (Int) -> Unit,
onResetWater: () -> Unit,
onUpdateSchedule: (String) -> Unit,
onReconfigure: () -> Unit
) {
val context = LocalContext.current
val prefs = remember { context.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE) }
val startDateStr = prefs.getString("start_date", LocalDate.now().toString()) ?: LocalDate.now().toString()
val daysPassed = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(startDateStr), LocalDate.now()).toInt().coerceAtLeast(0)
val cycle = scheduleString.split(",")
val todayShift = cycle[daysPassed % cycle.size]
val progress = (currentWater.toFloat() / dailyGoal.toFloat()).coerceIn(0f, 1f)
Column(
modifier = Modifier.fillMaxSize().padding(20.dp),
horizontalAlignment = Alignment.CenterHorizontally,
verticalArrangement = Arrangement.SpaceBetween
) {
Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
Column {
Text("HydroBrygada", fontSize = 24.sp, fontWeight = FontWeight.Bold)
Text(
text = "Dzisiejsza zmiana: " + when (todayShift) {
"1" -> "I Zmiana (Rano)"
"2" -> "II Zmiana (Popołudnie)"
"3" -> "III Zmiana (Nocka)"
else -> "Dzień Wolny"
},
color = Color(0xFF0288D1),
fontWeight = FontWeight.SemiBold
)
}
IconButton(onClick = onReconfigure) {
Icon(Icons.Default.Settings, contentDescription = "Ustawienia")
}
}
Card(
modifier = Modifier.fillMaxWidth(),
colors = CardDefaults.cardColors(containerColor = Color(0xFFE1F5FE))
) {
Column(modifier = Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
Text("$currentWater / $dailyGoal ml", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color(0xFF01579B))
Spacer(Modifier.height(12.dp))
LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(12.dp))
Spacer(Modifier.height(12.dp))
Text(
text = getSmartTipForShift(todayShift),
fontSize = 14.sp,
color = Color(0xFF0277BD)
)
}
}
Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
Text("Dodaj wypity napój:", fontWeight = FontWeight.SemiBold)
Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
Button(onClick = { onAddWater(250) }, modifier = Modifier.weight(1f)) {
Icon(Icons.Default.LocalDrink, null)
Spacer(Modifier.width(4.dp))
Text("+250 ml")
}
Button(onClick = { onAddWater(500) }, modifier = Modifier.weight(1f)) {
Text("+500 ml")
}
}
Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
OutlinedButton(onClick = { onAddWater(150) }, modifier = Modifier.weight(1f)) {
Text("Kawa/Herbata (+150 ml)")
}
OutlinedButton(onClick = onResetWater, modifier = Modifier.weight(1f)) {
Text("Resetuj dobę")
}
}
}
}
}
fun parseScheduleFromOcr(rawText: String): List {
val tokens = rawText.uppercase().split(Regex("[\s,;|/\-]+"))
val result = mutableListOf()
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
"3" -> if (hour in 21..23 || hour in 0..5) "Trwa nocka: pij małymi łykami co 60-90 min, unikaj słodkich napojów przed snem."
else "Po nocce: nawodnij się po przebudzeniu, zanim wypijesz pierwszą kawę."
"1" -> "I zmiana: wypij szklankę wody zaraz po pobudce, aby pobudzić metabolizm."
"2" -> "II zmiana: największą część wody wypij między 12:00 a 20:00."
else -> "Dzień wolny: utrzymuj regularne nawodnienie co 2 godziny."
}
}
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
// Nie wysyłaj powiadomień, gdy użytkownik śpi (np. po nocce między 7:00 a 14:00)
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
.setContentTitle("Czas na nawodnienie! (Zmiana: $todayShift)")
.setContentText("Wypij szklankę wody, aby utrzymać koncentrację na zmianie.")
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
