package io.nekohasekai.sagernet.ui.profile

import android.os.Bundle
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.fmt.awg.AwgBean
import io.nekohasekai.sagernet.fmt.vpn.VpnFmt
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

class AwgSettingsActivity : ProfileSettingsActivity<AwgBean>() {

    override fun createEntity() = AwgBean()

    private val pbm = PreferenceBindingManager()

    // Подключение
    private val serverAddress = pbm.add(PreferenceBinding(Type.Text, "serverAddress"))
    private val serverPort = pbm.add(PreferenceBinding(Type.TextToInt, "serverPort"))
    private val localAddress = pbm.add(PreferenceBinding(Type.Text, "localAddress"))
    private val privateKey = pbm.add(PreferenceBinding(Type.Text, "privateKey"))
    private val peerPublicKey = pbm.add(PreferenceBinding(Type.Text, "peerPublicKey"))
    private val peerPreSharedKey = pbm.add(PreferenceBinding(Type.Text, "peerPreSharedKey"))
    private val mtu = pbm.add(PreferenceBinding(Type.TextToInt, "mtu"))
    private val persistentKeepaliveInterval =
        pbm.add(PreferenceBinding(Type.TextToInt, "persistentKeepaliveInterval"))

    // Мусорные пакеты
    private val junkCount = pbm.add(PreferenceBinding(Type.TextToInt, "junkCount"))
    private val junkMin = pbm.add(PreferenceBinding(Type.TextToInt, "junkMin"))
    private val junkMax = pbm.add(PreferenceBinding(Type.TextToInt, "junkMax"))

    // Паддинги
    private val initPadding = pbm.add(PreferenceBinding(Type.TextToInt, "initPadding"))
    private val responsePadding = pbm.add(PreferenceBinding(Type.TextToInt, "responsePadding"))
    private val cookiePadding = pbm.add(PreferenceBinding(Type.TextToInt, "cookiePadding"))
    private val transportPadding = pbm.add(PreferenceBinding(Type.TextToInt, "transportPadding"))

    // Заголовки
    private val initHeader = pbm.add(PreferenceBinding(Type.Text, "initHeader"))
    private val responseHeader = pbm.add(PreferenceBinding(Type.Text, "responseHeader"))
    private val cookieHeader = pbm.add(PreferenceBinding(Type.Text, "cookieHeader"))
    private val transportHeader = pbm.add(PreferenceBinding(Type.Text, "transportHeader"))

    // Подписи
    private val signature1 = pbm.add(PreferenceBinding(Type.Text, "signature1"))
    private val signature2 = pbm.add(PreferenceBinding(Type.Text, "signature2"))
    private val signature3 = pbm.add(PreferenceBinding(Type.Text, "signature3"))
    private val signature4 = pbm.add(PreferenceBinding(Type.Text, "signature4"))
    private val signature5 = pbm.add(PreferenceBinding(Type.Text, "signature5"))

    // Прочее
    private val headerProtectionKey = pbm.add(PreferenceBinding(Type.Text, "headerProtectionKey"))
    private val contentPaddingAddition =
        pbm.add(PreferenceBinding(Type.Text, "contentPaddingAddition"))
    private val randomTrailers = pbm.add(PreferenceBinding(Type.Bool, "randomTrailers"))
    private val disableCookies = pbm.add(PreferenceBinding(Type.Bool, "disableCookies"))

    override fun AwgBean.init() {
        pbm.writeToCacheAll(this)
    }

    override fun AwgBean.serialize() {
        pbm.fromCacheAll(this)
    }

    override fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.awg_preferences)
        pbm.setPreferenceFragment(this)

        (serverPort.preference as EditTextPreference)
            .setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        (privateKey.preference as EditTextPreference).summaryProvider = PasswordSummaryProvider
        (headerProtectionKey.preference as EditTextPreference).summaryProvider = PasswordSummaryProvider
        (mtu.preference as EditTextPreference).setOnBindEditTextListener(EditTextPreferenceModifiers.Number)

        // Числовые поля обфускации: пустое значение — это ноль, а не ошибка.
        // Ноль в ядре означает «параметр не задан», поэтому требовать цифру
        // в каждом поле незачем: оставляем как есть.
        listOf(
            persistentKeepaliveInterval, junkCount, junkMin, junkMax,
            initPadding, responsePadding, cookiePadding, transportPadding,
        ).forEach {
            (it.preference as EditTextPreference)
                .setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        }

        setupPremiumCountry(this)
    }

    /**
     * Amnezia Premium: страна сервера меняется уже после импорта — конфиг
     * перевыпускается по сохранённому в профиле ключу.
     */
    private fun setupPremiumCountry(fragment: PreferenceFragmentCompat) {
        val pref = fragment.findPreference<Preference>("premiumCountry") ?: return
        val entity = (fragment.requireActivity() as ProfileSettingsActivity<*>).proxyEntity
        val bean = entity?.let { runCatching { it.requireBean() as? AwgBean }.getOrNull() }
        if (bean == null || bean.premiumKey.isBlank()) {
            pref.isVisible = false
            return
        }

        fun refreshSummary() {
            pref.summary = if (bean.premiumCountry.isBlank()) {
                fragment.getString(R.string.premium_country_none)
            } else {
                VpnFmt.countryName(bean.premiumCountry)
            }
        }
        refreshSummary()

        pref.setOnPreferenceClickListener {
            runOnDefaultDispatcher {
                val countries = try {
                    VpnFmt.premiumCountryList(bean.premiumKey)
                } catch (e: Exception) {
                    onMainDispatcher {
                        Toast.makeText(
                            fragment.requireContext(), e.readableMessage, Toast.LENGTH_LONG
                        ).show()
                    }
                    return@runOnDefaultDispatcher
                }
                onMainDispatcher {
                    MaterialAlertDialogBuilder(fragment.requireContext())
                        .setTitle(R.string.premium_country_title)
                        .setItems(countries.map { it.second }.toTypedArray()) { _, which ->
                            applyPremiumCountry(bean, countries[which].first, fragment) {
                                refreshSummary()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            true
        }
    }

    /** Перевыпуск конфига под выбранную страну и запись в профиль. */
    private fun applyPremiumCountry(
        bean: AwgBean,
        code: String,
        fragment: PreferenceFragmentCompat,
        onDone: () -> Unit,
    ) {
        runOnDefaultDispatcher {
            try {
                val fresh = VpnFmt.premiumConfigForCountry(
                    bean.premiumKey,
                    code,
                    bean.premiumInstallationUuid.ifBlank {
                        // Старые профили: uuid лежал только в карте по стране.
                        VpnFmt.installationUuidFor(bean.premiumCountry)
                    },
                )
                copyAwgNetworkFields(fresh, bean)
                // Имя обновляем, только если пользователь его не переименовал.
                if (bean.name.isBlank() || bean.name.startsWith("Amnezia Premium")) {
                    bean.name = "Amnezia Premium · ${VpnFmt.countryName(bean.premiumCountry)}"
                }
                pbm.writeToCacheAll(bean)
                DataStore.dirty = true
                onMainDispatcher {
                    // Поля сервера/порта/ключей читают значения из кэша при
                    // создании экрана, поэтому экран пересоздаём: иначе
                    // остались бы старые значения.
                    fragment.parentFragmentManager.beginTransaction()
                        .replace(
                            R.id.settings,
                            (fragment.requireActivity() as ProfileSettingsActivity<*>)
                                .newPreferenceFragment(),
                        )
                        .commit()
                    onDone()
                }
            } catch (e: Exception) {
                onMainDispatcher {
                    Toast.makeText(
                        fragment.requireContext(), e.readableMessage, Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /**
     * Переносит сетевые поля нового конфига в редактируемый профиль.
     * Имя, ключ подписки и пользовательские JSON остаются как были.
     */
    private fun copyAwgNetworkFields(from: AwgBean, to: AwgBean) {
        to.serverAddress = from.serverAddress
        to.serverPort = from.serverPort
        to.localAddress = from.localAddress
        to.privateKey = from.privateKey
        to.peerPublicKey = from.peerPublicKey
        to.peerPreSharedKey = from.peerPreSharedKey
        to.mtu = from.mtu
        to.persistentKeepaliveInterval = from.persistentKeepaliveInterval
        to.junkCount = from.junkCount
        to.junkMin = from.junkMin
        to.junkMax = from.junkMax
        to.initPadding = from.initPadding
        to.responsePadding = from.responsePadding
        to.cookiePadding = from.cookiePadding
        to.transportPadding = from.transportPadding
        to.initHeader = from.initHeader
        to.responseHeader = from.responseHeader
        to.cookieHeader = from.cookieHeader
        to.transportHeader = from.transportHeader
        to.signature1 = from.signature1
        to.signature2 = from.signature2
        to.signature3 = from.signature3
        to.signature4 = from.signature4
        to.signature5 = from.signature5
        to.headerProtectionKey = from.headerProtectionKey
        to.contentPaddingAddition = from.contentPaddingAddition
        to.randomTrailers = from.randomTrailers
        to.disableCookies = from.disableCookies
        to.premiumCountry = from.premiumCountry
        to.premiumInstallationUuid = from.premiumInstallationUuid
    }

}