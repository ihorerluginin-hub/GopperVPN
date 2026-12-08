package io.nekohasekai.sagernet.ui

import android.app.Activity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.vpn.VpnFmt
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.onDefaultDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Amnezia Premium: у ключа нет готового конфига, страну сервера выбирает
 * пользователь — как в приложении Amnezia. Список стран приходит из шлюза,
 * поэтому запрос уходит с UI-потока.
 *
 * Возвращает false, если пользователь отменил импорт.
 */
suspend fun askPremiumCountryIfNeeded(activity: Activity, text: String): Boolean {
    val link = text.trim()
    if (!link.startsWith("vpn://") || !VpnFmt.isPremiumLink(link)) return true

    val countries = try {
        onDefaultDispatcher { VpnFmt.premiumCountryList(link) }
    } catch (e: Exception) {
        // Список не пришёл — шлюз возьмёт страну из ключа.
        Logs.w(e)
        return true
    }
    if (countries.isEmpty()) return true

    val picked = suspendCancellableCoroutine<String?> { cont ->
        activity.runOnUiThread {
            val names = countries.map { it.second }.toTypedArray()
            MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.premium_country_title))
                .setItems(names) { _, which -> cont.resume(countries[which].first) }
                .setNegativeButton(android.R.string.cancel) { _, _ -> cont.resume(null) }
                .setOnCancelListener { cont.resume(null) }
                .show()
        }
    } ?: return false

    DataStore.amneziaCountry = picked
    return true
}
