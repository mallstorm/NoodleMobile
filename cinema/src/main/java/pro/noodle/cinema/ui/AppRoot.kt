package pro.noodle.cinema.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import pro.noodle.cinema.AppContainer
import pro.noodle.cinema.R
import pro.noodle.cinema.ui.common.LocalPreviews
import pro.noodle.cinema.ui.screens.*
import pro.noodle.cinema.ui.theme.C
import pro.noodle.cinema.ui.theme.CinemaTheme

private data class Tab(val route: String, val title: String, val icon: ImageVector)
private val tabs = listOf(
    Tab("home", "Главная", Icons.Outlined.Home), Tab("catalog", "Каталог", Icons.Outlined.GridView), Tab("sources", "Источники", Icons.Outlined.Layers),
    Tab("downloads", "Загрузки", Icons.Outlined.Download), Tab("library", "Библиотека", Icons.Outlined.FolderOpen), Tab("settings", "Настройки", Icons.Outlined.Settings),
)

@Composable
fun AppRoot(c: AppContainer) {
    val factory = remember { Factory(c) }
    val settings by c.settings.flow.collectAsState(initial = pro.noodle.cinema.settings.CinemaSettings())
    pro.noodle.cinema.ui.theme.Themes.select(settings.theme)
    val d = androidx.compose.ui.platform.LocalDensity.current
    CompositionLocalProvider(LocalPreviews provides settings.loadPreviews, androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density * 0.8f * settings.uiScalePercent / 100f, d.fontScale)) {
        CinemaTheme {
            val nav = rememberNavController()
            val act = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
            LaunchedEffect(Unit) { act?.intent?.getStringExtra("route")?.let { r -> act.intent.removeExtra("route"); if (r in setOf("new", "sources")) nav.navigate(r) } }
            val entry by nav.currentBackStackEntryAsState()
            val route = entry?.destination?.route?.substringBefore('?')?.substringBefore('/')
            val showBars = route != "search" && route != "studio"
            Box(Modifier.fillMaxSize().background(C.AppGradient)) {
                Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    topBar = { if (showBars) TopBar(onSearch = { nav.navigate("search") }, onRefresh = { pro.noodle.cinema.sync.SyncScheduler.syncNow(c.app) }, onCalendar = { nav.navigate("calendar") }, onNew = { nav.navigate("new") }) },
                    bottomBar = { if (showBars) BottomBar(route) { t -> nav.navigate(t.route) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } } },
                ) { pad ->
                    NavHost(nav, "home", Modifier.padding(pad)) {
                        composable("home") {
                            HomeScreen(viewModel(factory = factory), { nav.navigate("details/$it") }, { cat -> nav.navigate(if (cat == null) "catalog" else "catalog?cat=$cat") }, { nav.navigate("calendar") }, { nav.navigate("new") })
                        }
                        composable("catalog?cat={cat}", arguments = listOf(navArgument("cat") { type = NavType.StringType; nullable = true; defaultValue = null })) { e ->
                            CatalogScreen(viewModel(factory = factory), e.arguments?.getString("cat")) { nav.navigate("details/$it") }
                        }
                        composable("details/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
                            val id = e.arguments!!.getLong("id")
                            DetailsScreen(viewModel(key = "details$id", factory = DetailsVM.Factory(c, id)), { nav.popBackStack() }, {}, { nav.navigate("details/$it") })
                        }
                        composable("search") { SearchScreen(viewModel(factory = factory), { nav.popBackStack() }) { nav.navigate("details/$it") } }
                        composable("new") { pro.noodle.cinema.ui.screens.NewVideosScreen(viewModel(factory = factory)) { nav.navigate("details/$it") } }
                        composable("calendar") { CalendarScreen(viewModel(factory = factory)) { nav.navigate("details/$it") } }
                        composable("sources") { SourcesScreen(viewModel(factory = factory)) { nav.navigate("studio") } }
                        composable("studio") { pro.noodle.cinema.studio.StudioScreen(viewModel(factory = factory), { nav.popBackStack() }, { nav.popBackStack() }) }
                        composable("downloads") { DownloadsScreen(viewModel(factory = factory)) }
                        composable("library") { LibraryScreen(viewModel(factory = factory)) { nav.navigate("details/$it") } }
                        composable("settings") { SettingsScreen(viewModel(factory = factory)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(onSearch: () -> Unit, onRefresh: () -> Unit, onCalendar: () -> Unit, onNew: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(C.TopGradient).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.logo_wide), "Noodle Mobile Pro", Modifier.fillMaxWidth(0.54f).fillMaxHeight(), contentScale = ContentScale.Fit, alignment = Alignment.CenterStart)
            Spacer(Modifier.weight(1f))
            IconButton(onSearch, Modifier.size(40.dp)) { Icon(Icons.Filled.Search, "Поиск", tint = C.Text, modifier = Modifier.size(24.dp)) }
            Box {
                IconButton({ menu = true }, Modifier.size(40.dp)) { Icon(Icons.Filled.MoreVert, "Меню", tint = C.Text, modifier = Modifier.size(22.dp)) }
                DropdownMenu(menu, { menu = false }, containerColor = C.Panel) {
                    DropdownMenuItem(text = { Text("Обновить каталог", color = C.Text) }, onClick = { menu = false; onRefresh() })
                    DropdownMenuItem(text = { Text("Новые видео", color = C.Text) }, onClick = { menu = false; onNew() })
                    DropdownMenuItem(text = { Text("Календарь релизов", color = C.Text) }, onClick = { menu = false; onCalendar() })
                }
            }
        }
    }
}

@Composable
private fun BottomBar(route: String?, go: (Tab) -> Unit) {
    val active = if (route == "details" || route == "calendar") null else route
    Row(Modifier.fillMaxWidth().background(C.Nav).navigationBarsPadding().height(56.dp)) {
        tabs.forEach { t ->
            val on = active == t.route
            Column(Modifier.weight(1f).fillMaxHeight().clickable { go(t) }.padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(t.icon, t.title, tint = if (on) C.Accent else C.Text, modifier = Modifier.size(26.dp))
                Text(t.title, color = if (on) C.Accent else C.Text, fontSize = 10.sp, maxLines = 1)
                if (on) Box(Modifier.padding(top = 3.dp).width(44.dp).height(2.dp).background(C.Accent))
            }
        }
    }
}
