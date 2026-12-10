package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.pm.ActivityInfo
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.AppPasswordLockScreen
import com.example.ui.screens.ChannelSettingsScreen
import com.example.ui.screens.PcSoftwareScreen
import com.example.ui.screens.SavedProjectsScreen
import com.example.ui.screens.StudioScreen
import com.example.ui.screens.TemplatesScreen
import com.example.util.AppLockManager
import kotlinx.coroutines.launch
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.NewsAmber
import com.example.ui.theme.NewsDeepNavy
import com.example.ui.theme.NewsGold
import com.example.ui.theme.NewsRedDark
import com.example.ui.theme.NewsRedPrimary
import com.example.viewmodel.NewsStudioViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                val context = LocalContext.current
                var isAppUnlocked by remember {
                    mutableStateOf(AppLockManager.isAppUnlocked(context))
                }
                if (!isAppUnlocked) {
                    AppPasswordLockScreen(
                        onUnlocked = { isAppUnlocked = true }
                    )
                } else {
                    NewsStudioApp(
                        onLockApp = {
                            AppLockManager.lockNow(context)
                            isAppUnlocked = false
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewsStudioApp(
    viewModel: NewsStudioViewModel = viewModel(),
    onLockApp: () -> Unit = {}
) {
    var selectedScreenIndex by remember { mutableIntStateOf(0) }
    var isDesktopLayoutForced by remember { mutableStateOf(false) }
    var showAppMenuDialog by remember { mutableStateOf(false) }
    var rotationModeState by remember { mutableIntStateOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) }
    val snackbarHostState = remember { SnackbarHostState() }
    val userMessage by viewModel.userMessage.collectAsState()
    val uiScope = rememberCoroutineScope()

    LaunchedEffect(userMessage) {
        userMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearUserMessage()
        }
    }

    // BackHandler to always navigate back to Studio (screen 0) if user presses system back
    if (selectedScreenIndex != 0) {
        BackHandler {
            selectedScreenIndex = 0
        }
    }

    val currentProject by viewModel.currentProject.collectAsState()
    val context = LocalContext.current

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useDesktopRail = maxWidth >= 840.dp || isDesktopLayoutForced

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Channel / App Emblem
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, NewsGold, CircleShape)
                                .background(Color(0xFF0D47A1)),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.hk_news_logo),
                                contentDescription = "हर खबर H.K NEWS लोगो",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }

                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = "HK NEWS",
                                    color = Color.White,
                                    fontWeight = FontWeight.Black,
                                    fontSize = 16.sp
                                )
                                Box(
                                    modifier = Modifier
                                        .background(NewsRedPrimary, RoundedCornerShape(3.dp))
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = "PRO STUDIO",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 8.sp
                                    )
                                }
                            }
                            Text(
                                text = "हर खबर • काइनमास्टर वीडियो एडिटर",
                                color = NewsGold,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                },
                actions = {
                    val topBarStorageLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission()
                    ) { granted ->
                        if (granted) {
                            viewModel.saveToGallery(context, asVideo = true)
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        androidx.compose.material3.IconButton(
                            onClick = {
                                rotationModeState = when (rotationModeState) {
                                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
                                    else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                }
                                (context as? android.app.Activity)?.requestedOrientation = rotationModeState
                                val modeName = when (rotationModeState) {
                                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> "लैंडस्केप (16:9)"
                                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> "पोर्ट्रेट (9:16)"
                                    else -> "ऑटो-रोटेट"
                                }
                                uiScope.launch { snackbarHostState.showSnackbar("📱 स्क्रीन मोड: $modeName") }
                            },
                            modifier = Modifier.size(36.dp).testTag("top_btn_rotate_screen")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ScreenRotation,
                                contentDescription = "स्क्रीन रोटेट करें",
                                tint = NewsAmber,
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        androidx.compose.material3.IconButton(
                            onClick = { showAppMenuDialog = true },
                            modifier = Modifier.size(36.dp).testTag("top_btn_menu")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Menu,
                                contentDescription = "मुख्य मेनू",
                                tint = NewsGold,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        androidx.compose.material3.IconButton(
                            onClick = { selectedScreenIndex = 3 },
                            modifier = Modifier.size(36.dp).testTag("top_btn_settings")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "सेटिंग्स",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    if (selectedScreenIndex == 0) {
                        Row(
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(Color(0xFFE53935), Color(0xFFB71C1C))
                                    )
                                )
                                .border(1.dp, NewsGold.copy(alpha = 0.8f), RoundedCornerShape(8.dp))
                                .clickable {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                                    ) {
                                        viewModel.saveToGallery(context, asVideo = true)
                                    } else {
                                        topBarStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                .testTag("top_kinemaster_export"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.IosShare,
                                contentDescription = "वीडियो एक्सपोर्ट",
                                tint = NewsGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "एक्सपोर्ट (${currentProject.exportResolution})",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF090D16)
                )
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF090D16))
            ) {
                if (!useDesktopRail) {
                    NavigationBar(
                        containerColor = Color(0xFF0F172A),
                        contentColor = Color.White,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier.testTag("bottom_nav_bar")
                    ) {
                        NavigationBarItem(
                            selected = selectedScreenIndex == 0,
                            onClick = { selectedScreenIndex = 0 },
                            icon = { Icon(Icons.Default.Videocam, contentDescription = "स्टूडियो") },
                            label = {
                                Text(
                                    text = "स्टूडियो",
                                    fontSize = 10.sp,
                                    fontWeight = if (selectedScreenIndex == 0) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = NewsGold,
                                indicatorColor = NewsRedPrimary,
                                unselectedIconColor = Color.Gray,
                                unselectedTextColor = Color.Gray
                            ),
                            modifier = Modifier.testTag("nav_studio")
                        )

                        NavigationBarItem(
                            selected = selectedScreenIndex == 1,
                            onClick = { selectedScreenIndex = 1 },
                            icon = { Icon(Icons.Default.Campaign, contentDescription = "टेम्पलेट्स") },
                            label = {
                                Text(
                                    text = "टेम्पलेट्स",
                                    fontSize = 10.sp,
                                    fontWeight = if (selectedScreenIndex == 1) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = NewsGold,
                                indicatorColor = NewsRedPrimary,
                                unselectedIconColor = Color.Gray,
                                unselectedTextColor = Color.Gray
                            ),
                            modifier = Modifier.testTag("nav_templates")
                        )

                        NavigationBarItem(
                            selected = selectedScreenIndex == 2,
                            onClick = { selectedScreenIndex = 2 },
                            icon = { Icon(Icons.Default.FolderOpen, contentDescription = "सहेजे गए") },
                            label = {
                                Text(
                                    text = "प्रोजेक्ट्स",
                                    fontSize = 10.sp,
                                    fontWeight = if (selectedScreenIndex == 2) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = NewsGold,
                                indicatorColor = NewsRedPrimary,
                                unselectedIconColor = Color.Gray,
                                unselectedTextColor = Color.Gray
                            ),
                            modifier = Modifier.testTag("nav_saved_projects")
                        )

                        NavigationBarItem(
                            selected = selectedScreenIndex == 3,
                            onClick = { selectedScreenIndex = 3 },
                            icon = { Icon(Icons.Default.Settings, contentDescription = "सेटिंग्स") },
                            label = {
                                Text(
                                    text = "सेटिंग्स",
                                    fontSize = 10.sp,
                                    fontWeight = if (selectedScreenIndex == 3) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = NewsGold,
                                indicatorColor = NewsRedPrimary,
                                unselectedIconColor = Color.Gray,
                                unselectedTextColor = Color.Gray
                            ),
                            modifier = Modifier.testTag("nav_settings")
                        )

                        NavigationBarItem(
                            selected = selectedScreenIndex == 4,
                            onClick = { selectedScreenIndex = 4 },
                            icon = { Icon(Icons.Default.Computer, contentDescription = "PC सॉफ्टवेयर") },
                            label = {
                                Text(
                                    text = "PC ऐप",
                                    fontSize = 10.sp,
                                    fontWeight = if (selectedScreenIndex == 4) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = NewsGold,
                                indicatorColor = NewsRedPrimary,
                                unselectedIconColor = Color.Gray,
                                unselectedTextColor = Color.Gray
                            ),
                            modifier = Modifier.testTag("nav_pc_software")
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF060A13))
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .testTag("powered_by_footer"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.powered_by_raikwar_ji),
                        color = NewsGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(NewsDeepNavy)
        ) {
            if (useDesktopRail) {
                NavigationRail(
                    containerColor = Color(0xFF0F172A),
                    contentColor = Color.White,
                    modifier = Modifier
                        .fillMaxHeight()
                        .testTag("desktop_nav_rail")
                ) {
                    NavigationRailItem(
                        selected = selectedScreenIndex == 0,
                        onClick = { selectedScreenIndex = 0 },
                        icon = { Icon(Icons.Default.Videocam, contentDescription = "स्टूडियो") },
                        label = { Text("स्टूडियो", fontSize = 10.sp) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = NewsGold,
                            indicatorColor = NewsRedPrimary,
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        ),
                        modifier = Modifier.testTag("rail_studio")
                    )
                    NavigationRailItem(
                        selected = selectedScreenIndex == 1,
                        onClick = { selectedScreenIndex = 1 },
                        icon = { Icon(Icons.Default.Campaign, contentDescription = "टेम्पलेट्स") },
                        label = { Text("टेम्पलेट्स", fontSize = 10.sp) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = NewsGold,
                            indicatorColor = NewsRedPrimary,
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        ),
                        modifier = Modifier.testTag("rail_templates")
                    )
                    NavigationRailItem(
                        selected = selectedScreenIndex == 2,
                        onClick = { selectedScreenIndex = 2 },
                        icon = { Icon(Icons.Default.FolderOpen, contentDescription = "प्रोजेक्ट्स") },
                        label = { Text("प्रोजेक्ट्स", fontSize = 10.sp) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = NewsGold,
                            indicatorColor = NewsRedPrimary,
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        ),
                        modifier = Modifier.testTag("rail_projects")
                    )
                    NavigationRailItem(
                        selected = selectedScreenIndex == 3,
                        onClick = { selectedScreenIndex = 3 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "सेटिंग्स") },
                        label = { Text("सेटिंग्स", fontSize = 10.sp) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = NewsGold,
                            indicatorColor = NewsRedPrimary,
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        ),
                        modifier = Modifier.testTag("rail_settings")
                    )
                    NavigationRailItem(
                        selected = selectedScreenIndex == 4,
                        onClick = { selectedScreenIndex = 4 },
                        icon = { Icon(Icons.Default.Computer, contentDescription = "PC सॉफ्टवेयर") },
                        label = { Text("PC ऐप", fontSize = 10.sp) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = NewsGold,
                            indicatorColor = NewsRedPrimary,
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        ),
                        modifier = Modifier.testTag("rail_pc_software")
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(NewsDeepNavy)
            ) {
                when (selectedScreenIndex) {
                    0 -> StudioScreen(viewModel = viewModel)
                    1 -> TemplatesScreen(
                        viewModel = viewModel,
                        onNavigateToStudio = { selectedScreenIndex = 0 }
                    )
                    2 -> SavedProjectsScreen(
                        viewModel = viewModel,
                        onOpenProjectInStudio = { selectedScreenIndex = 0 }
                    )
                    3 -> ChannelSettingsScreen(
                        viewModel = viewModel,
                        onNavigateBack = { selectedScreenIndex = 0 },
                        onLockApp = onLockApp
                    )
                    4 -> PcSoftwareScreen(
                        isDesktopLayoutForced = isDesktopLayoutForced,
                        onToggleDesktopLayout = { isDesktopLayoutForced = it },
                        onStatusMessage = { msg ->
                            uiScope.launch { snackbarHostState.showSnackbar(msg) }
                        }
                    )
                }
            }
        }

        if (showAppMenuDialog) {
            AlertDialog(
                onDismissRequest = { showAppMenuDialog = false },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(imageVector = Icons.Default.Menu, contentDescription = null, tint = NewsGold)
                        Text(text = "HK NEWS - मुख्य मेनू व सेटिंग्स", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AppMenuRow("📰 न्यूज़ स्टूडियो (मुख्य स्क्रीन)", Icons.Default.Videocam) { selectedScreenIndex = 0; showAppMenuDialog = false }
                        AppMenuRow("📋 हिंदी न्यूज़ टेम्पलेट्स", Icons.Default.Campaign) { selectedScreenIndex = 1; showAppMenuDialog = false }
                        AppMenuRow("📂 सहेजे गए प्रोजेक्ट्स", Icons.Default.FolderOpen) { selectedScreenIndex = 2; showAppMenuDialog = false }
                        AppMenuRow("🔄 स्क्रीन रोटेट मोड बदलें", Icons.Default.ScreenRotation) {
                            rotationModeState = when (rotationModeState) {
                                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
                                else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            }
                            (context as? android.app.Activity)?.requestedOrientation = rotationModeState
                            showAppMenuDialog = false
                        }
                        AppMenuRow("⚙️ चैनल व ऐप सेटिंग्स", Icons.Default.Settings) { selectedScreenIndex = 3; showAppMenuDialog = false }
                        AppMenuRow("💻 PC स्टूडियो सॉफ्टवेयर", Icons.Default.Computer) { selectedScreenIndex = 4; showAppMenuDialog = false }
                        AppMenuRow("🔒 ऐप लॉक करें", Icons.Default.Lock) { onLockApp(); showAppMenuDialog = false }
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1E293B), RoundedCornerShape(6.dp))
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.powered_by_raikwar_ji),
                                color = NewsGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showAppMenuDialog = false }) {
                        Text("बंद करें", color = NewsGold, fontWeight = FontWeight.Bold)
                    }
                },
                containerColor = Color(0xFF0F172A),
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
    }
}

@Composable
fun AppMenuRow(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1E293B))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = NewsGold, modifier = Modifier.size(18.dp))
        Text(text = title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}
