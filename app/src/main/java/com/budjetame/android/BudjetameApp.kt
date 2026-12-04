package com.budjetame.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.budjetame.android.data.api.AccountDto
import com.budjetame.android.ui.common.ProvideAccountLocale
import com.budjetame.android.ui.login.LoginScreen
import com.budjetame.android.ui.shell.AppShell

/** The auth state machine, mirroring the web app's App.tsx. */
sealed interface AuthState {
    data object Checking : AuthState

    /** A stored token exists but the account check could not run (offline). */
    data object CheckingFailed : AuthState

    data object SignedOut : AuthState

    data class SignedIn(val account: AccountDto) : AuthState
}

@Composable
fun BudjetameApp(
    container: AppContainer,
    /** Quick Dictation's "open in app" asked for the Transactions tab
     * (ticket #65); [onTransactionsShown] once the shell shows it. */
    showTransactions: Boolean = false,
    onTransactionsShown: () -> Unit = {},
) {
    var authState by remember { mutableStateOf<AuthState>(AuthState.Checking) }
    var checkAttempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(checkAttempt) {
        authState = AuthState.Checking
        authState = try {
            val account = container.authRepository.fetchCurrentAccount()
            if (account == null) AuthState.SignedOut else AuthState.SignedIn(account)
        } catch (_: Exception) {
            AuthState.CheckingFailed
        }
    }

    // The tab screens' ViewModels resolve to the Activity's store since the
    // pager replaced the nav back stack (ADR-0003), so nothing clears them
    // when the shell leaves the composition. Sign-out and account deletion
    // must clear the store themselves, before the auth state flips: a
    // second account must never see the previous session's screens or data
    // (the login screen's own ViewModel is recreated fresh with it).
    val context = LocalContext.current
    val clearSessionViewModels = {
        (context as? ComponentActivity)?.viewModelStore?.clear()
    }

    // The live signal (ADR-0012) is open only while signed in: sign out,
    // account deletion and a refused stored token close it. The re-check
    // after an Activity re-creation (Checking) leaves an open stream alone.
    val signedIn = when (authState) {
        is AuthState.SignedIn -> true
        AuthState.SignedOut -> false
        AuthState.Checking, AuthState.CheckingFailed -> null
    }
    LaunchedEffect(signedIn) { signedIn?.let(container.liveSignal::setSignedIn) }

    // The Account's Locale (issue #59): every screen renders amounts and
    // dates in it, and a change in Settings recomposes the readers in place.
    val localeCode by container.authRepository.locale.collectAsStateWithLifecycle()

    // ... and every string resource resolves in it too (ADR-0010, issue #62).
    ProvideAccountLocale(localeCode) {
        when (val state = authState) {
            AuthState.Checking -> CheckingScreen()
            AuthState.CheckingFailed -> CheckingFailedScreen(onRetry = { checkAttempt++ })
            AuthState.SignedOut -> LoginScreen(
                auth = container.authRepository,
                onSignedIn = { account -> authState = AuthState.SignedIn(account) },
            )
            is AuthState.SignedIn -> {
                // Auto-detect the Locale once per Account on this device.
                LaunchedEffect(state.account.id) { container.localeAutoDetection.run(state.account.id) }
                AppShell(
                    account = state.account,
                    localeGateway = container.authRepository,
                    assistantSettingsRepository = container.assistantSettingsRepository,
                    assistantRepository = container.assistantRepository,
                    dictationRecognizer = container.dictationRecognizer,
                    dictationTones = container.dictationTones,
                    walletRepository = container.walletRepository,
                    categoryRepository = container.categoryRepository,
                    dashboardRepository = container.dashboardRepository,
                    transactionRepository = container.transactionRepository,
                    draftTransactionRepository = container.draftTransactionRepository,
                    importRepository = container.importRepository,
                    recurringCostRepository = container.recurringCostRepository,
                    recurringIncomeRepository = container.recurringIncomeRepository,
                    backupRepository = container.backupRepository,
                    location = container.deviceLocation,
                    showTransactions = showTransactions,
                    onTransactionsShown = onTransactionsShown,
                    onSignOut = {
                        container.authRepository.signOut()
                        clearSessionViewModels()
                        authState = AuthState.SignedOut
                    },
                    onDeleteAccount = {
                        container.authRepository.deleteAccount()
                        container.authRepository.signOut()
                        clearSessionViewModels()
                        authState = AuthState.SignedOut
                    },
                )
            }
        }
    }
}

@Composable
private fun CheckingScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = stringResource(R.string.shell_checking), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CheckingFailedScreen(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.shell_checking_failed),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.shell_checking_failed_hint),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
        Button(onClick = onRetry, modifier = Modifier.padding(top = 16.dp)) {
            Text(stringResource(R.string.common_retry))
        }
    }
}
