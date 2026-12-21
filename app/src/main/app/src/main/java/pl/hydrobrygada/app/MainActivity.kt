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
