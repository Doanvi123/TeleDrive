package com.drdisagree.teledrive.presentation.upload

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drdisagree.teledrive.core.common.NotificationDestinations
import com.drdisagree.teledrive.domain.model.AppLanguage
import com.drdisagree.teledrive.domain.model.AppTheme
import com.drdisagree.teledrive.presentation.AppViewModel
import com.drdisagree.teledrive.presentation.applock.LockScreen
import com.drdisagree.teledrive.presentation.channels.ChannelsScreen
import com.drdisagree.teledrive.presentation.common.AppBackHandler
import com.drdisagree.teledrive.presentation.common.platformConfiguration
import com.drdisagree.teledrive.presentation.components.DamagedUploadsDialog
import com.drdisagree.teledrive.presentation.components.LocalCompactLayout
import com.drdisagree.teledrive.presentation.components.SessionBrokenDialog
import com.drdisagree.teledrive.presentation.components.glass.LocalGlassDialogBackdrop
import com.drdisagree.teledrive.presentation.components.glass.LocalGlassDialogBackdropSlot
import com.drdisagree.teledrive.presentation.components.glass.LocalLiquidGlass
import com.drdisagree.teledrive.presentation.components.glass.glassSource
import com.drdisagree.teledrive.presentation.components.glass.liquidGlassSupported
import com.drdisagree.teledrive.presentation.components.glass.rememberGlassBackdrop
import com.drdisagree.teledrive.presentation.onboarding.OnboardingScreen
import com.drdisagree.teledrive.presentation.proxy.ProxyScreen
import com.drdisagree.teledrive.presentation.settings.ExclusionsScreen
import com.drdisagree.teledrive.presentation.theme.TeleDriveTheme
import com.drdisagree.teledrive.presentation.theme.systemDarkTheme
import com.drdisagree.teledrive.presentation.transfers.TransfersScreen
import org.koin.compose.viewmodel.koinViewModel

private enum class UploadScreen {
    ONBOARDING,
    HOME,
    TRANSFERS,
    SETTINGS,
    CHANNELS,
    EXCLUSIONS
}

/**
 * Root shell for the upload-only edition. It shares theme, auth, lock, damaged-upload and session
 * dialogs with the full app, but only exposes onboarding, upload home, queue, channels and focused
 * settings. Update checking and its dialog are deliberately absent.
 */
@Composable
fun UploadOnlyApp(
    notificationDestination: String? = null,
    onDestinationHandled: () -> Unit = {},
    viewModel: AppViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> viewModel.onAppStopped()
                Lifecycle.Event.ON_START -> viewModel.onAppStarted()
                else -> Unit
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val darkTheme = when (state.theme) {
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
        AppTheme.SYSTEM -> systemDarkTheme()
    }

    val sessionBroken by viewModel.sessionBroken.collectAsStateWithLifecycle()
    val sessionRevoked by viewModel.sessionRevoked.collectAsStateWithLifecycle()
    val damagedUploadNames by viewModel.damagedUploadNames.collectAsStateWithLifecycle()

    val systemLocaleList = LocalLocaleList.current
    val targetLocaleList = remember(state.language, systemLocaleList) {
        when (state.language) {
            AppLanguage.SYSTEM -> systemLocaleList
            else -> LocaleList(Locale(state.language.code))
        }
    }

    val layoutDirection = remember(state.language, targetLocaleList) {
        val effective = when (state.language) {
            AppLanguage.SYSTEM ->
                AppLanguage.fromCode(targetLocaleList.localeList.firstOrNull()?.language)

            else -> state.language
        }

        if (effective.rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr
    }

    val systemDefault = remember { java.util.Locale.getDefault() }
    val configuration = platformConfiguration()
    remember(state.language, configuration) {
        java.util.Locale.setDefault(
            when (state.language) {
                AppLanguage.SYSTEM -> systemDefault
                else -> java.util.Locale.forLanguageTag(state.language.code)
            }
        )
        true
    }

    var screen by remember {
        mutableStateOf(
            if (state.onboardingComplete) UploadScreen.HOME else UploadScreen.ONBOARDING
        )
    }
    var channelsReturn by remember { mutableStateOf(UploadScreen.HOME) }
    var showProxy by remember { mutableStateOf(false) }

    LaunchedEffect(state.onboardingComplete) {
        if (!state.onboardingComplete) {
            screen = UploadScreen.ONBOARDING
            showProxy = false
        } else if (screen == UploadScreen.ONBOARDING) {
            screen = UploadScreen.HOME
        }
    }

    LaunchedEffect(Unit) {
        viewModel.driveMissing.collect {
            channelsReturn = UploadScreen.HOME
            screen = UploadScreen.CHANNELS
        }
    }

    LaunchedEffect(notificationDestination, state.onboardingComplete) {
        val target = notificationDestination ?: return@LaunchedEffect
        if (!state.onboardingComplete) return@LaunchedEffect

        when (target) {
            NotificationDestinations.FILES -> screen = UploadScreen.HOME
            NotificationDestinations.TRANSFERS -> screen = UploadScreen.TRANSFERS
            else -> Unit
        }
        onDestinationHandled()
    }

    val liquidGlass = state.liquidGlass && liquidGlassSupported

    TeleDriveTheme(
        darkTheme = darkTheme,
        themeColor = state.themeColor,
        themeStyle = state.themeStyle,
        pureBlack = state.pureBlack
    ) {
        val dialogBackdrop = if (liquidGlass) rememberGlassBackdrop() else null
        val dialogBackdropSlot = LocalGlassDialogBackdropSlot.current
        SideEffect { dialogBackdropSlot?.value = dialogBackdrop }

        CompositionLocalProvider(
            (LocalLocaleList as ProvidableCompositionLocal<LocaleList>) provides targetLocaleList,
            LocalLayoutDirection provides layoutDirection,
            LocalCompactLayout provides state.compactLayout,
            LocalLiquidGlass provides liquidGlass,
            LocalGlassDialogBackdrop provides dialogBackdrop
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .glassSource(dialogBackdrop)
            ) {
                when {
                    state.loading -> Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                    )

                    state.locked -> LockScreen(onUnlocked = viewModel::unlock)

                    showProxy -> {
                        AppBackHandler { showProxy = false }
                        ProxyScreen(onBack = { showProxy = false })
                    }

                    else -> when (screen) {
                        UploadScreen.ONBOARDING -> OnboardingScreen(
                            onOpenProxy = { showProxy = true },
                            onFinished = { screen = UploadScreen.HOME }
                        )

                        UploadScreen.HOME -> UploadHomeScreen(
                            onOpenTransfers = { screen = UploadScreen.TRANSFERS },
                            onOpenSettings = { screen = UploadScreen.SETTINGS },
                            onOpenChannels = {
                                channelsReturn = UploadScreen.HOME
                                screen = UploadScreen.CHANNELS
                            }
                        )

                        UploadScreen.TRANSFERS -> {
                            AppBackHandler { screen = UploadScreen.HOME }
                            TransfersScreen(onBack = { screen = UploadScreen.HOME })
                        }

                        UploadScreen.SETTINGS -> {
                            AppBackHandler { screen = UploadScreen.HOME }
                            UploadSettingsScreen(
                                onBack = { screen = UploadScreen.HOME },
                                onOpenChannels = {
                                    channelsReturn = UploadScreen.SETTINGS
                                    screen = UploadScreen.CHANNELS
                                },
                                onOpenProxy = { showProxy = true },
                                onOpenExclusions = { screen = UploadScreen.EXCLUSIONS },
                                onLoggedOut = { screen = UploadScreen.ONBOARDING }
                            )
                        }

                        UploadScreen.CHANNELS -> {
                            AppBackHandler { screen = channelsReturn }
                            ChannelsScreen(onBack = { screen = channelsReturn })
                        }

                        UploadScreen.EXCLUSIONS -> {
                            AppBackHandler { screen = UploadScreen.SETTINGS }
                            ExclusionsScreen(onBack = { screen = UploadScreen.SETTINGS })
                        }
                    }
                }
            }

            if (sessionBroken || sessionRevoked) {
                SessionBrokenDialog(
                    revoked = sessionRevoked && !sessionBroken,
                    onSignInAgain = viewModel::resetSession
                )
            }

            if (damagedUploadNames.isNotEmpty() && !state.loading && !state.locked) {
                DamagedUploadsDialog(
                    fileNames = damagedUploadNames,
                    onDismiss = viewModel::dismissDamagedUploads
                )
            }
        }
    }
}
