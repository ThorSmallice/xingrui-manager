package com.xingrui.manager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.*
import com.xingrui.manager.ui.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val pageRequests = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private var permissionVersion by mutableIntStateOf(0)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionVersion++ }
    private val singlePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { permissionVersion++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        immersive()
        val prefs = getSharedPreferences("xingrui", MODE_PRIVATE)
        val savedMode = ThemeMode.fromPreference(prefs.getString(ThemeMode.PREFERENCE_KEY, null))
        val systemDark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (savedMode.isDark(systemDark)) android.graphics.Color.BLACK else android.graphics.Color.WHITE))
        val initial = intent.getStringExtra("page")?.takeIf { page -> destinations.any { it.route == page } }
            ?: destinations.getOrElse(prefs.getInt("tab", 0)) { destinations.first() }.route
        setContent {
            val appearance: AppearanceViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
            val mode by appearance.mode.collectAsStateWithLifecycle()
            ManagerTheme(mode) {
                val dark = LocalDarkAppearance.current
                val background = Alive.Background
                SideEffect {
                    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(background.toArgb()))
                    WindowInsetsControllerCompat(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                CompositionLocalProvider(
                    LocalStoragePermissionsVersion provides permissionVersion,
                    LocalThemeMode provides mode,
                    LocalSelectThemeMode provides appearance::select,
                    LocalRequestRuntimePermission provides { singlePermission.launch(it) },
                ) { ManagerApp(initial, pageRequests) }
            }
        }
        val requested = if (applicationInfo.targetSdkVersion >= 33 && Build.VERSION.SDK_INT >= 33)
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val missing = requested.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty() && savedInstanceState == null) permissions.launch(missing.toTypedArray())
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("page")?.let { pageRequests.tryEmit(it) }
    }
    override fun onResume() { super.onResume(); immersive() }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) immersive() }
    private fun immersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

private data class Destination(val route: String, val label: String, val icon: Int)
private val destinations = listOf(
    Destination("dashboard", "仪表盘", R.drawable.ic_speed),
    Destination("apps", "应用", R.drawable.ic_apps),
    Destination("transfer", "传输", R.drawable.ic_transfer),
    Destination("files", "文件", R.drawable.ic_folder),
    Destination("wallpaper", "壁纸", R.drawable.ic_wallpaper),
    Destination("system", "系统", R.drawable.ic_settings),
)

@Composable
private fun ManagerApp(initial: String, requests: MutableSharedFlow<String>) {
    val context = LocalContext.current
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: initial
    fun navigate(page: String) {
        if (destinations.none { it.route == page }) return
        nav.navigate(page) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    LaunchedEffect(nav) { requests.collect { navigate(it) } }
    LaunchedEffect(route) {
        context.getSharedPreferences("xingrui", 0).edit().putInt("tab", destinations.indexOfFirst { it.route == route }.coerceAtLeast(0)).apply()
    }
    var clock by remember { mutableStateOf("") }
    var ip by remember { mutableStateOf("—") }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { while (true) { clock = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")); delay(20_000) } }
            launch { while (true) { ip = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WifiTransfer.localIp() }; delay(20_000) } }
        }
    }
    val dark = LocalDarkAppearance.current
    Box(Modifier.fillMaxSize().background(Alive.Background).testTag(if (dark) "manager-night" else "manager-day")) {
        Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.ic_brand_car), contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                Text("星瑞管家", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("/", color = Alive.Dim)
                Text(destinations.firstOrNull { it.route == route }?.label.orEmpty(), color = Alive.Muted)
                Spacer(Modifier.weight(1f))
                LineIcon(R.drawable.ic_wifi, tint = Alive.Muted)
                Text(ip, style = MaterialTheme.typography.bodyMedium, color = Alive.Muted, maxLines = 1)
                AppearanceButton()
                Text(clock, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            }
            NavHost(nav, startDestination = initial, modifier = Modifier.weight(1f).fillMaxWidth()) {
                composable("dashboard") { DashboardScreen() }
                composable("apps") { AppsScreen() }
                composable("transfer") { TransferScreen() }
                composable("files") { FilesScreen() }
                composable("wallpaper") { WallpaperScreen() }
                composable("system") { SystemScreen(onApps = { navigate("apps") }) }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.background(Alive.Card, RoundedCornerShape(12.dp)).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    destinations.forEach { destination ->
                        val selected = route == destination.route
                        Row(Modifier.background(if (selected) Alive.Selection else Color.Transparent, RoundedCornerShape(8.dp))
                            .testTag("nav-${destination.route}")
                            .selectable(selected = selected, role = Role.Tab, onClick = { navigate(destination.route) })
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LineIcon(destination.icon, tint = if (selected) Alive.Blue else Alive.Muted)
                            Text(destination.label, color = if (selected) Alive.Blue else Alive.Muted,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }
}
