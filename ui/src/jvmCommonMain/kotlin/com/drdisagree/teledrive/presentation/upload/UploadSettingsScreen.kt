package com.drdisagree.teledrive.presentation.upload

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drdisagree.teledrive.core.telegram.TelegramConnectionState
import com.drdisagree.teledrive.domain.model.AppLanguage
import com.drdisagree.teledrive.domain.model.AppTheme
import com.drdisagree.teledrive.presentation.common.CollectSnackbarMessages
import com.drdisagree.teledrive.presentation.components.BlockingProgressDialog
import com.drdisagree.teledrive.presentation.components.ChoiceDialog
import com.drdisagree.teledrive.presentation.components.ConfirmDialog
import com.drdisagree.teledrive.presentation.components.IconTooltip
import com.drdisagree.teledrive.presentation.components.LoadingState
import com.drdisagree.teledrive.presentation.components.VerticalScrollbar
import com.drdisagree.teledrive.presentation.components.glass.GlassScaffold
import com.drdisagree.teledrive.presentation.components.glass.GlassSnackbarHost
import com.drdisagree.teledrive.presentation.components.glass.GlassToolbarItem
import com.drdisagree.teledrive.presentation.components.glass.GlassToolbarTitle
import com.drdisagree.teledrive.presentation.components.liftedTopAppBarColors
import com.drdisagree.teledrive.presentation.components.rememberToolbarLift
import com.drdisagree.teledrive.presentation.settings.SettingsClickRow
import com.drdisagree.teledrive.presentation.settings.SettingsGroup
import com.drdisagree.teledrive.presentation.settings.SettingsSwitchRow
import com.drdisagree.teledrive.presentation.settings.SettingsViewModel
import com.drdisagree.teledrive.presentation.settings.components.AccountHeader
import com.drdisagree.teledrive.presentation.settings.sections.BackupSection
import com.drdisagree.teledrive.presentation.settings.sections.SecuritySection
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.common_back
import com.drdisagree.teledrive.resources.language_labels
import com.drdisagree.teledrive.resources.settings_account_premium
import com.drdisagree.teledrive.resources.settings_files_stay_telegram_channel
import com.drdisagree.teledrive.resources.settings_language
import com.drdisagree.teledrive.resources.settings_log
import com.drdisagree.teledrive.resources.settings_log_telegram
import com.drdisagree.teledrive.resources.settings_logging_out
import com.drdisagree.teledrive.resources.settings_pure_black
import com.drdisagree.teledrive.resources.settings_pure_black_summary
import com.drdisagree.teledrive.resources.settings_removes_session_stored_api
import com.drdisagree.teledrive.resources.settings_state_connected
import com.drdisagree.teledrive.resources.settings_state_connecting
import com.drdisagree.teledrive.resources.settings_state_syncing
import com.drdisagree.teledrive.resources.settings_state_waiting_network
import com.drdisagree.teledrive.resources.settings_telegram_account
import com.drdisagree.teledrive.resources.settings_theme
import com.drdisagree.teledrive.resources.theme_dark
import com.drdisagree.teledrive.resources.theme_labels
import com.drdisagree.teledrive.resources.theme_light
import com.drdisagree.teledrive.resources.theme_system
import com.drdisagree.teledrive.resources.upload_settings_appearance
import com.drdisagree.teledrive.resources.upload_settings_drive_management
import com.drdisagree.teledrive.resources.upload_settings_drive_management_summary
import com.drdisagree.teledrive.resources.upload_settings_drive_network
import com.drdisagree.teledrive.resources.upload_settings_proxy
import com.drdisagree.teledrive.resources.upload_settings_proxy_summary
import com.drdisagree.teledrive.resources.upload_settings_title
import java.text.Collator
import java.util.Locale
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UploadSettingsScreen(
    onBack: () -> Unit,
    onOpenChannels: () -> Unit,
    onOpenProxy: () -> Unit,
    onOpenExclusions: () -> Unit,
    onLoggedOut: () -> Unit,
    viewModel: SettingsViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val loggingOut by viewModel.loggingOut.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var confirmLogout by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }

    CollectSnackbarMessages(viewModel.messages, snackbarHostState)

    val scrollState = rememberScrollState()
    val lifted by rememberToolbarLift(scrollState)

    val languageLabels = stringArrayResource(Res.array.language_labels)
    val languageOptions = remember(languageLabels) {
        val collator = Collator.getInstance(Locale.ROOT)
        val options = AppLanguage.entries.zip(languageLabels)
        options.take(1) + options.drop(1).sortedWith(compareBy(collator) { it.second })
    }
    val themeLabels = stringArrayResource(Res.array.theme_labels)

    if (showThemeDialog) {
        ChoiceDialog(
            title = stringResource(Res.string.settings_theme),
            options = AppTheme.entries.zip(themeLabels),
            selected = state.preferences.theme,
            onSelect = { choice ->
                showThemeDialog = false
                viewModel.update { it.copy(theme = choice) }
            },
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showLanguageDialog) {
        ChoiceDialog(
            title = stringResource(Res.string.settings_language),
            options = languageOptions,
            selected = state.preferences.language,
            onSelect = { choice ->
                showLanguageDialog = false
                viewModel.update { it.copy(language = choice) }
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    GlassScaffold(
        snackbarHost = { GlassSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = liftedTopAppBarColors(lifted),
                title = {
                    GlassToolbarTitle { Text(stringResource(Res.string.upload_settings_title)) }
                },
                navigationIcon = {
                    GlassToolbarItem {
                        IconTooltip(label = stringResource(Res.string.common_back)) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(Res.string.common_back)
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (state.loading) {
            LoadingState(modifier = Modifier.padding(padding))
            return@GlassScaffold
        }

        Box {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
            ) {
                Spacer(Modifier.height(padding.calculateTopPadding() + 8.dp))

                val user = state.user
                AccountHeader(
                    photoPath = user?.photoPath,
                    name = user?.let {
                        listOf(it.firstName, it.lastName)
                            .filter(String::isNotBlank)
                            .joinToString(" ")
                    } ?: stringResource(Res.string.settings_telegram_account),
                    details = buildString {
                        user?.phoneNumber?.let { append("+$it · ") }
                        append(
                            when (state.connection) {
                                TelegramConnectionState.READY ->
                                    stringResource(Res.string.settings_state_connected)

                                TelegramConnectionState.UPDATING ->
                                    stringResource(Res.string.settings_state_syncing)

                                TelegramConnectionState.CONNECTING ->
                                    stringResource(Res.string.settings_state_connecting)

                                TelegramConnectionState.WAITING_FOR_NETWORK ->
                                    stringResource(Res.string.settings_state_waiting_network)
                            }
                        )
                        if (user?.isPremium == true) {
                            append(" · ")
                            append(stringResource(Res.string.settings_account_premium))
                        }
                    }
                )

                SettingsGroup(stringResource(Res.string.upload_settings_drive_network)) {
                    add {
                        SettingsClickRow(
                            icon = Icons.Filled.Storage,
                            title = stringResource(Res.string.upload_settings_drive_management),
                            subtitle = stringResource(
                                Res.string.upload_settings_drive_management_summary
                            ),
                            onClick = onOpenChannels
                        )
                    }

                    add {
                        SettingsClickRow(
                            icon = Icons.Filled.Dns,
                            title = stringResource(Res.string.upload_settings_proxy),
                            subtitle = stringResource(Res.string.upload_settings_proxy_summary),
                            onClick = onOpenProxy
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                BackupSection(
                    state = state,
                    viewModel = viewModel,
                    onOpenExclusions = onOpenExclusions
                )

                Spacer(Modifier.height(16.dp))

                SecuritySection(
                    state = state,
                    viewModel = viewModel,
                    autoEnableAfterRestore = true
                )

                Spacer(Modifier.height(16.dp))

                SettingsGroup(stringResource(Res.string.upload_settings_appearance)) {
                    add {
                        SettingsClickRow(
                            icon = Icons.Filled.Language,
                            title = stringResource(Res.string.settings_language),
                            subtitle = languageLabels.getOrNull(state.preferences.language.ordinal)
                                .orEmpty(),
                            onClick = { showLanguageDialog = true }
                        )
                    }

                    add {
                        SettingsClickRow(
                            icon = Icons.Filled.Palette,
                            title = stringResource(Res.string.settings_theme),
                            subtitle = when (state.preferences.theme) {
                                AppTheme.LIGHT -> stringResource(Res.string.theme_light)
                                AppTheme.DARK -> stringResource(Res.string.theme_dark)
                                AppTheme.SYSTEM -> stringResource(Res.string.theme_system)
                            },
                            onClick = { showThemeDialog = true }
                        )
                    }

                    add {
                        SettingsSwitchRow(
                            icon = Icons.Filled.Contrast,
                            title = stringResource(Res.string.settings_pure_black),
                            subtitle = stringResource(Res.string.settings_pure_black_summary),
                            checked = state.preferences.pureBlack,
                            onChange = { value ->
                                viewModel.update { it.copy(pureBlack = value) }
                            }
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                SettingsGroup {
                    add {
                        SettingsClickRow(
                            icon = Icons.AutoMirrored.Filled.Logout,
                            title = stringResource(Res.string.settings_log),
                            subtitle = stringResource(
                                Res.string.settings_removes_session_stored_api
                            ),
                            titleColor = MaterialTheme.colorScheme.error,
                            onClick = { confirmLogout = true }
                        )
                    }
                }

                Spacer(Modifier.height(24.dp + padding.calculateBottomPadding()))
            }

            VerticalScrollbar(
                scrollState,
                PaddingValues(
                    top = padding.calculateTopPadding(),
                    bottom = padding.calculateBottomPadding()
                )
            )
        }
    }

    if (loggingOut) {
        BlockingProgressDialog(message = stringResource(Res.string.settings_logging_out))
    }

    if (confirmLogout) {
        ConfirmDialog(
            title = stringResource(Res.string.settings_log_telegram),
            message = stringResource(Res.string.settings_files_stay_telegram_channel),
            confirmLabel = stringResource(Res.string.settings_log),
            destructive = true,
            onConfirm = {
                confirmLogout = false
                viewModel.logout(onLoggedOut)
            },
            onDismiss = { confirmLogout = false }
        )
    }
}
