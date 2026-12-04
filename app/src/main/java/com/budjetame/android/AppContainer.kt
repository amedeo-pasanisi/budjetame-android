package com.budjetame.android

import android.content.Context
import android.content.res.Resources
import com.budjetame.android.data.Session
import com.budjetame.android.data.TokenStore
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.AssistantApi
import com.budjetame.android.data.api.AssistantSettingsApi
import com.budjetame.android.data.api.AuthApi
import com.budjetame.android.data.api.BackupApi
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.ChangeStream
import com.budjetame.android.data.api.LiveSignal
import com.budjetame.android.data.api.DashboardApi
import com.budjetame.android.data.api.DraftTransactionApi
import com.budjetame.android.data.api.RecurringCostApi
import com.budjetame.android.data.api.RecurringIncomeApi
import com.budjetame.android.data.api.ImportApi
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.WalletApi
import com.budjetame.android.data.assistant.ApiAssistantRepository
import com.budjetame.android.data.assistant.ApiAssistantSettingsRepository
import com.budjetame.android.data.auth.ApiAuthRepository
import com.budjetame.android.data.backup.ApiBackupRepository
import com.budjetame.android.data.category.ApiCategoryRepository
import com.budjetame.android.data.dictation.AndroidDictationRecognizer
import com.budjetame.android.data.dictation.AndroidDictationTones
import com.budjetame.android.data.dictation.DictationRecognizer
import com.budjetame.android.data.dictation.DictationTones
import com.budjetame.android.data.dashboard.ApiDashboardRepository
import com.budjetame.android.data.drafttransaction.ApiDraftTransactionRepository
import com.budjetame.android.data.imports.ApiImportRepository
import com.budjetame.android.data.locale.LocaleAutoDetection
import com.budjetame.android.data.locale.PrefsLastLocaleStore
import com.budjetame.android.data.locale.PrefsLocaleDetectionStore
import com.budjetame.android.data.location.AndroidDeviceLocation
import com.budjetame.android.data.location.DeviceLocation
import com.budjetame.android.data.recurringcost.ApiRecurringCostRepository
import com.budjetame.android.data.recurringincome.ApiRecurringIncomeRepository
import com.budjetame.android.data.transaction.ApiTransactionRepository
import com.budjetame.android.data.wallet.ApiWalletRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual composition root (ADR-0001 keeps the app single-module; constructor
 * injection is enough at this size — no DI framework). Builds the session,
 * the transport, and the repositories once per process.
 */
class AppContainer(context: Context) {

    private val tokenStore = TokenStore(context)

    val session = Session(tokenStore)

    private val api = ApiClient(BuildConfig.API_BASE_URL) { session.token }

    /** The live signal (issue #96, ADR-0012): the `/changes` stream, open
     * while signed in and in the foreground, bumping DataVersion when
     * another Account did something this one's data shows. */
    val liveSignal = LiveSignal(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        stream = ChangeStream(api.streamingClient(), BuildConfig.API_BASE_URL)::run,
    )

    /** Also the Account's Locale (issue #59): see [ApiAuthRepository.locale]. */
    val authRepository = ApiAuthRepository(
        api.create(AuthApi::class.java),
        session,
        // The login screen's Locale before any Account is read (issue #63).
        lastLocale = PrefsLastLocaleStore(context),
        deviceLocale = Resources.getSystem().configuration.locales[0],
    )

    /** The once-per-Account-per-device Locale auto-detect (issue #59). */
    val localeAutoDetection = LocaleAutoDetection(authRepository, PrefsLocaleDetectionStore(context))

    val assistantSettingsRepository = ApiAssistantSettingsRepository(api.create(AssistantSettingsApi::class.java))

    val assistantRepository = ApiAssistantRepository(api.create(AssistantApi::class.java))

    /** The Assistant's Dictation (ticket #69): the device's speech
     * recognizer, null where it has none, and the tones that frame it. */
    val dictationRecognizer: DictationRecognizer? = AndroidDictationRecognizer.createOrNull(context)

    val dictationTones: DictationTones = AndroidDictationTones()

    val walletRepository = ApiWalletRepository(api.create(WalletApi::class.java))

    val categoryRepository = ApiCategoryRepository(api.create(CategoryApi::class.java))

    val dashboardRepository = ApiDashboardRepository(api.create(DashboardApi::class.java))

    val transactionRepository = ApiTransactionRepository(api.create(TransactionApi::class.java))

    /** The Draft Transactions pinned above the ledger (ticket #67). */
    val draftTransactionRepository = ApiDraftTransactionRepository(api.create(DraftTransactionApi::class.java))

    val importRepository = ApiImportRepository(api.create(ImportApi::class.java))

    val recurringCostRepository = ApiRecurringCostRepository(api.create(RecurringCostApi::class.java))

    val recurringIncomeRepository = ApiRecurringIncomeRepository(api.create(RecurringIncomeApi::class.java))

    /** The Backup block of the Settings dialog (ticket #57). */
    val backupRepository = ApiBackupRepository(api.create(BackupApi::class.java))

    /** The device GPS (ticket #29): the Transaction form's location pick,
     * prefill, and first-save attach. */
    val deviceLocation: DeviceLocation = AndroidDeviceLocation(context)
}
