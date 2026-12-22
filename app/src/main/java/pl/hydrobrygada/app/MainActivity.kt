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
import java.time.temporal.ChronoUnit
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
        } catch (_: Exception) {
        }
        setContent {
            val useDark = isSystemInDarkTheme() || (LocalTime.now().hour !in 6..19)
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
    var scheduleString by remember {
        mutableStateOf(prefs.getString("schedule", "1,1,2,2,3,3,W,W") ?: "1,1,2,2,3,3,W,W")
    }

    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
            when (key) {
                "current_water" -> currentWater = shared.getInt("current_water", 0)
                "daily_goal" -> dailyGoal = shared.getInt("daily_goal", 2500)
                "schedule" -> scheduleString = shared.getString("schedule", "1,1,2,2,3,3,W,W") ?: "W"
                "onboarded" -> isOnboarded = shared.getBoolean("onboarded", false)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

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
            } catch (_: Exception) {
            }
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
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { scheduleList = scheduleList + "W" },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("+ Dodaj dzień") }
                if (scheduleList.size > 1) {
                    OutlinedButton(
                        onClick = { scheduleList = scheduleList.dropLast(1) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("- Usuń dzień") }
                }
            }
        }

        item {
            Button(
                onClick = {
                    val w = weightSlider
                    val a = ageSlider.roundToInt()
                    var goal = (w * (if (isMale) 35f else 31f)).toInt()
                    if (a > 55) goal -= 200
                    goal += when (workIntensity) {
                        1 -> 400
                        2 -> 800
                        else -> 0
                    }
                    if (hotEnvironment) goal += 500
                    goal += caffeineCups * 150
                    onFinish(
                        goal,
                        scheduleList.joinToString(","),
                        shift1.toIntOrNull() ?: 6,
                        shift2.toIntOrNull() ?: 14,
                        shift3.toIntOrNull() ?: 22
                    )
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Zapisz i przejdź dalej", fontSize = 17.sp, fontWeight = FontWeight.Bold)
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
    onReconfigure: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE) }
    val startDateStr = prefs.getString("start_date", LocalDate.now().toString()) ?: LocalDate.now().toString()
    val daysPassed = runCatching {
        ChronoUnit.DAYS.between(LocalDate.parse(startDateStr), LocalDate.now()).toInt().coerceAtLeast(0)
    }.getOrDefault(0)

    val cycle = scheduleString.split(",").ifEmpty { listOf("W") }
    val todayShift = cycle[daysPassed % cycle.size]
    val rawProgress = (currentWater.toFloat() / dailyGoal.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = tween(700),
        label = "ring"
    )
    val remaining = (dailyGoal - currentWater).coerceAtLeast(0)
    val shiftColor = when (todayShift) {
        "1" -> Color(0xFF0284C7)
        "2" -> Color(0xFFD97706)
        "3" -> Color(0xFF8B5CF6)
        else -> Color(0xFF10B981)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("HydroBrygada", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(4.dp))
                Surface(
                    color = shiftColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = when (todayShift) {
                            "1" -> "I Zmiana • Rano"
                            "2" -> "II Zmiana • Popołudnie"
                            "3" -> "III Zmiana • Nocka"
                            else -> "Dzień Wolny"
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        color = shiftColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }
            FilledTonalIconButton(onClick = onReconfigure, shape = CircleShape) {
                Icon(Icons.Rounded.Tune, contentDescription = "Ustawienia")
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(210.dp)) {
                    val trackColor = MaterialTheme.colorScheme.surfaceVariant
                    val primaryColor = MaterialTheme.colorScheme.primary
                    val secondaryColor = MaterialTheme.colorScheme.secondary
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawArc(
                            color = trackColor,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = 20.dp.toPx(), cap = StrokeCap.Round)
                        )
                        drawArc(
                            brush = Brush.sweepGradient(listOf(primaryColor, secondaryColor, primaryColor)),
                            startAngle = -90f,
                            sweepAngle = 360f * animatedProgress,
                            useCenter = false,
                            style = Stroke(width = 20.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${(rawProgress * 100).roundToInt()}%",
                            fontSize = 38.sp,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "$currentWater / $dailyGoal ml",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (remaining > 0) "Zostało: $remaining ml" else "Cel osiągnięty!",
                            fontSize = 12.sp,
                            color = if (remaining > 0) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f) else Color(0xFF10B981),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = getSmartTipForShift(todayShift),
                        modifier = Modifier.padding(14.dp),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Dodaj porcję", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { onAddWater(-250) }) {
                        Icon(Icons.Rounded.Undo, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cofnij", fontSize = 13.sp)
                    }
                    TextButton(onClick = onResetWater) {
                        Text("Nowa doba", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                DrinkTile("Szklanka", "+250 ml", Icons.Rounded.LocalDrink, Modifier.weight(1f)) { onAddWater(250) }
                DrinkTile("Butelka", "+500 ml", Icons.Rounded.WaterDrop, Modifier.weight(1f)) { onAddWater(500) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                DrinkTile("Izotonik", "+330 ml", Icons.Rounded.Bolt, Modifier.weight(1f)) { onAddWater(330) }
                DrinkTile("Kawa/Herb.", "+150 ml", Icons.Rounded.Coffee, Modifier.weight(1f)) { onAddWater(150) }
            }
        }
    }
}

@Composable
fun DrinkTile(
    title: String,
    amount: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(74.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Column {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(amount, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
        }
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

fun getSmartTipForShift(shift: String): String {
    val hour = LocalTime.now().hour
    return when (shift) {
        "3" -> if (hour in 21..23 || hour in 0..5) {
            "Nocka w toku: pij małymi łykami co 60–90 min, unikaj cukru przed snem."
        } else {
            "Po nocce: uzupełnij płyny zaraz po przebudzeniu."
        }
        "1" -> "I zmiana: wypij szklankę wody po pobudce, zanim sięgniesz po kawę."
        "2" -> "II zmiana: największą część celu zrealizuj między 12:00 a 20:00."
        else -> "Dzień wolny: pij regularnie co 2 godziny, aby utrzymać rytm."
    }
}

fun scheduleNotifications(context: Context) {
    val request = PeriodicWorkRequestBuilder<WaterReminderWorker>(90, TimeUnit.MINUTES).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "hydro_reminder",
        ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
        request
    )
}

class WaterReminderWorker(val ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val prefs = ctx.getSharedPreferences("hydro_prefs", Context.MODE_PRIVATE)
        val schedule = (prefs.getString("schedule", "1,1,2,2,3,3,W,W") ?: "W").split(",")
        val startDate = runCatching {
            LocalDate.parse(prefs.getString("start_date", LocalDate.now().toString()))
        }.getOrDefault(LocalDate.now())

        val days = ChronoUnit.DAYS.between(startDate, LocalDate.now()).toInt().coerceAtLeast(0)
        val todayShift = schedule[days % schedule.size]
        val hour = LocalTime.now().hour
        val isSleeping = when (todayShift) {
            "3" -> hour in 7..14
            "1" -> hour in 22..23 || hour in 0..4
            else -> hour in 0..7
        }
        if (isSleeping) return Result.success()

        val addIntent = Intent(ctx, WaterActionReceiver::class.java).apply { action = "ADD_250" }
        val pendingAdd = PendingIntent.getBroadcast(
            ctx,
            0,
            addIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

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
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
            "hydro_channel",
            "Przypomnienia o wodzie",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }
}
