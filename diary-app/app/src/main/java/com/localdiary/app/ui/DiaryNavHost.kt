package com.localdiary.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.localdiary.app.MainViewModel
import com.localdiary.app.ui.backup.BackupScreen
import com.localdiary.app.ui.editor.ReadScreen
import com.localdiary.app.ui.editor.WriteScreen
import com.localdiary.app.ui.home.HomeScreen
import com.localdiary.app.ui.home.HomeViewModel
import com.localdiary.app.ui.search.SearchScreen
import com.localdiary.app.ui.trash.TrashScreen
import kotlinx.coroutines.flow.collectLatest
import java.time.LocalDate
import java.util.UUID

/** 화면 경로(설계 4.5). */
object Routes {
    const val UID = "uid"
    const val NEW_DATE = "newDate"

    const val HOME = "home"
    const val READ = "read/{$UID}"
    const val SEARCH = "search"
    const val TRASH = "trash"
    const val BACKUP = "backup"
    const val WRITE = "write/{$UID}?$NEW_DATE={$NEW_DATE}"

    fun read(uid: String) = "read/$uid"

    fun edit(uid: String) = "write/$uid"

    /** 입력칸에서 쓰던 새 일기를 이어 쓴다. */
    fun continueNew(uid: String, date: LocalDate) = "write/$uid?$NEW_DATE=$date"

    /** 새 일기의 uid는 화면을 열기 전에 만든다. 화면이 되살아나도 같은 글을 찾을 수 있다. */
    fun writeNew(date: LocalDate) = continueNew(UUID.randomUUID().toString(), date)
}

@Composable
fun DiaryNavHost(main: MainViewModel, notices: Notices) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    ShowNotices(notices, snackbar)

    // 다른 화면이 메인 위에 열려 있을 때 날짜가 바뀌어도 알 수 있도록 화면 밖에서 지켜본다.
    val home: HomeViewModel = viewModel(factory = HomeViewModel.Factory)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { home.onHidden() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { home.onShown() }

    val top = nav.currentBackStackEntryAsState()
    WriteTodayWhenAsked(main, nav, top.value, home)

    /** 위젯을 눌렀거나 다른 화면이 위에 열렸다. 사라지는 화면의 작은 창이 새 화면을 가리고 키보드를 막지 않게 닫는다. */
    fun isLeaving(here: NavBackStackEntry): Boolean {
        // 지켜보는 값([top])은 한 박자 늦게 바뀐다. 다시 그릴 때는 지금 것을 봐야 닫은 창이 잠깐 다시 나오지 않는다.
        val now = top.value.let { nav.currentBackStackEntry }
        return main.writeTodayAsk != null || now?.id != here.id
    }

    // 거짓이 되자마자 지워야 나중에 새로 연 검색과 섞이지 않는다.
    LaunchedEffect(home.returnToSearch) { if (!home.returnToSearch) nav.clearBackStack(Routes.SEARCH) }
    // 입력칸에 쓰는 중이면 입력칸의 뒤로 가기가 받아야 한다. 등록된 차례에만 기대지 않고 그동안 꺼 둔다.
    BackHandler(enabled = home.returnToSearch && !home.input.active && nav.isHome(top.value)) {
        if (nav.isHome(top.value)) home.backToSearch()
    }

    val uid = navArgument(Routes.UID) { type = NavType.StringType }
    val newDate = navArgument(Routes.NEW_DATE) {
        type = NavType.StringType
        nullable = true
    }
    NavHost(nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) { here ->
            HomeScreen(
                viewModel = home,
                snackbar = snackbar,
                isLeaving = { isLeaving(here) },
                onOpen = { opening ->
                    if (nav.isOnTop(here)) {
                        if (opening.route == Routes.SEARCH) {
                            if (!opening.isReturn) nav.clearBackStack(Routes.SEARCH)
                            home.forgetSearch()
                        }
                        nav.navigate(opening.route) {
                            launchSingleTop = opening.isReturn
                            restoreState = opening.isReturn
                        }
                    }
                },
            )
        }
        composable(Routes.READ, listOf(uid)) { here ->
            ReadScreen(
                snackbar = snackbar,
                isLeaving = { isLeaving(here) },
                onEdit = { nav.goFrom(here, Routes.edit(it)) },
                onClose = { nav.close(here) },
            )
        }
        composable(Routes.SEARCH) { here ->
            SearchScreen(
                snackbar = snackbar,
                onRead = { nav.goFrom(here, Routes.read(it)) },
                onShowDate = { date ->
                    home.showFromSearch(date) {
                        nav.isOnTop(here) && nav.popBackStack(Routes.SEARCH, inclusive = true, saveState = true)
                    }
                },
                onClose = { nav.close(here) },
            )
        }
        composable(Routes.TRASH) { here ->
            TrashScreen(
                snackbar = snackbar,
                onRead = { nav.goFrom(here, Routes.read(it)) },
                onClose = { nav.close(here) },
            )
        }
        composable(Routes.BACKUP) { here ->
            BackupScreen(
                snackbar = snackbar,
                isOnTop = { nav.isOnTop(here) },
                isLeaving = { isLeaving(here) },
                onClose = { nav.close(here) },
            )
        }
        composable(Routes.WRITE, listOf(uid, newDate)) { here ->
            WriteScreen(
                snackbar = snackbar,
                todayAsk = { main.writeTodayAsk.takeIf { top.value?.id == here.id } },
                onStay = { isSaveFailed ->
                    if (!isSaveFailed) home.forgetSearch()
                    main.onWriteTodayAnswered()
                },
                onShowDate = home::select,
                onClose = { nav.close(here) },
            )
        }
    }
    // 쓰기 화면으로 넘어가는 순간에는 메인도 쓰기 화면도 뒤로 가기를 맡지 않는다. 그대로 두면 앱이 닫히거나 글이 임시 글로만 남는다.
    // 쓰기 화면이 나타나면 그 화면이 먼저 받는다. NavHost보다 먼저 받도록 그 뒤에 둔다.
    BackHandler(enabled = home.input.handing) { }
}

/**
 * 위젯을 누르면 위에 열린 화면을 닫고 메인에서 오늘의 새 일기를 연다. [top]이 바뀔 때마다 이어서 한다.
 * 쓰기 화면은 글을 저장해야 닫을 수 있으므로 스스로 닫거나, 머물겠다고 알린다.
 */
@Composable
private fun WriteTodayWhenAsked(main: MainViewModel, nav: NavHostController, top: NavBackStackEntry?, home: HomeViewModel) {
    val ask = main.writeTodayAsk
    LaunchedEffect(ask, top) {
        if (ask == null || top == null || !nav.isOnTop(top)) return@LaunchedEffect
        when (top.destination.route) {
            Routes.WRITE -> Unit
            Routes.HOME -> home.writeToday(onAnswered = main::onWriteTodayAnswered)
            else -> {
                if (top.destination.route == Routes.BACKUP) main.onBackupClosedByWidget()
                nav.popBackStack(Routes.HOME, inclusive = false)
            }
        }
    }
}

/** 새 안내가 오면 보이던 안내를 바로 바꾼다. 같은 안내가 여러 번 쌓여 오래 남지 않는다. */
@Composable
private fun ShowNotices(notices: Notices, snackbar: SnackbarHostState) {
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(notices, lifecycle, resources) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            notices.flow.collectLatest { notice ->
                snackbar.showSnackbar(NoticeVisuals(notice.text(resources), notice.isError))
            }
        }
    }
}

// 사라지는 중인 화면에서 한 번 더 눌러도 화면이 두 개 열리거나 두 개 닫히지 않게 한다.

private fun NavHostController.isOnTop(here: NavBackStackEntry) = currentBackStackEntry?.id == here.id

/** 메인이 맨 위인지. 지켜보는 값([watched])은 한 박자 늦으므로 다시 그릴 계기로만 쓴다. */
private fun NavHostController.isHome(watched: NavBackStackEntry?) =
    watched.let { currentBackStackEntry }?.destination?.route == Routes.HOME

private fun NavHostController.goFrom(here: NavBackStackEntry, route: String) {
    if (isOnTop(here)) navigate(route)
}

private fun NavHostController.close(here: NavBackStackEntry) {
    if (isOnTop(here)) popBackStack()
}
