package io.nekohasekai.sagernet.widget

import android.annotation.SuppressLint
import android.content.Context
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.whenStarted
import com.google.android.material.bottomappbar.BottomAppBar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class StatsBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = R.attr.bottomAppBarStyle,
) : BottomAppBar(context, attrs, defStyleAttr) {
    private lateinit var statusText: TextView
    private lateinit var txText: TextView
    private lateinit var rxText: TextView
    private lateinit var behavior: YourBehavior

    var allowShow = true

    override fun getBehavior(): YourBehavior {
        if (!this::behavior.isInitialized) behavior = YourBehavior { allowShow }
        return behavior
    }

    class YourBehavior(val getAllowShow: () -> Boolean) : Behavior() {

        override fun onNestedScroll(
            coordinatorLayout: CoordinatorLayout, child: BottomAppBar, target: View,
            dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int,
            type: Int, consumed: IntArray,
        ) {
            super.onNestedScroll(
                coordinatorLayout,
                child,
                target,
                dxConsumed,
                dyConsumed + dyUnconsumed,
                dxUnconsumed,
                0,
                type,
                consumed
            )
        }

        override fun slideUp(child: BottomAppBar) {
            if (!getAllowShow()) return
            super.slideUp(child)
        }

        override fun slideDown(child: BottomAppBar) {
            if (!getAllowShow()) return
            super.slideDown(child)
        }
    }


    override fun setOnClickListener(l: OnClickListener?) {
        statusText = findViewById(R.id.status)
        txText = findViewById(R.id.tx)
        rxText = findViewById(R.id.rx)
        super.setOnClickListener(l)
    }

    private fun setStatus(text: CharSequence) {
        statusText.text = text
        TooltipCompat.setTooltipText(this, text)
    }

    /**
     * Гоппер VPN: нижняя панель показывает выбранный сервер и его пинг.
     *
     * Название сервера убрано из системного уведомления, чтобы оно не
     * дублировалось; здесь у него место рядом с задержкой. Пока VPN не
     * подключён, строка статуса показывает состояние подключения, поэтому
     * функция молча выходит.
     */
    fun showCurrentServer() {
        if (!DataStore.serviceState.connected) return
        val ctx = context ?: return
        runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(DataStore.currentProfile)
            val name = profile?.let { runCatching { it.displayName() }.getOrNull() }
            val ping = profile?.ping ?: 0
            onMainDispatcher {
                setStatus(
                    when {
                        name.isNullOrBlank() -> ctx.getString(R.string.server_not_selected)
                        ping > 0 -> ctx.getString(R.string.server_name_ping, name, ping)
                        else -> name
                    }
                )
            }
        }
    }

    fun changeState(state: BaseService.State) {
        val activity = context as MainActivity
        fun postWhenStarted(what: () -> Unit) = activity.lifecycleScope.launch(Dispatchers.Main) {
            delay(100L)
            activity.whenStarted { what() }
        }
        // Гоппер VPN: панель трафика появляется только при подключении.
        // Пока VPN не подключён, панель спрятана — статус виден на других
        // элементах экрана. При подключении панель закреплена внизу
        // намертво: hideOnScroll выключен и scroll-флагов в разметке нет —
        // панель не анимирует выезд при прокрутке, поэтому экран не
        // дёргается (раньше панель ныряла за экран на каждом скролле).
        if (state == BaseService.State.Connected) {
            hideOnScroll = false
            postWhenStarted {
                if (allowShow) performShow()
                // Гоппер VPN: название сервера убрано из системного уведомления,
                // здесь оно показывается вместе с пингом
                showCurrentServer()
            }
        } else {
            postWhenStarted {
                performHide()
            }
            updateSpeed(0, 0)
            setStatus(
                context.getText(
                    when (state) {
                        BaseService.State.Connecting -> R.string.connecting
                        BaseService.State.Stopping -> R.string.stopping
                        else -> R.string.not_connected
                    }
                )
            )
        }
    }

    @SuppressLint("SetTextI18n")
    fun updateSpeed(txRate: Long, rxRate: Long) {
        txText.text = "▲  ${
            context.getString(
                R.string.speed, Formatter.formatFileSize(context, txRate)
            )
        }"
        rxText.text = "▼  ${
            context.getString(
                R.string.speed, Formatter.formatFileSize(context, rxRate)
            )
        }"
    }

    fun testConnection() {
        val activity = context as MainActivity
        isEnabled = false
        setStatus(app.getText(R.string.connection_test_testing))
        runOnDefaultDispatcher {
            // Гоппер VPN: запоминаем имя сервера заранее, результат проверки
            // показываем вместе с ним, а не голым числом миллисекунд
            val name = runCatching {
                ProfileManager.getProfile(DataStore.currentProfile)?.displayName()
            }.getOrNull().orEmpty()
            try {
                val elapsed = activity.urlTest()
                onMainDispatcher {
                    isEnabled = true
                    if (elapsed < 0) {
                        // Туннель не ответил — не показываем «-1 мс».
                        setStatus(app.getText(R.string.no_ping))
                        return@onMainDispatcher
                    }
                    setStatus(
                        if (name.isNotBlank()) {
                            app.getString(R.string.server_name_ping, name, elapsed)
                        } else {
                            app.getString(
                                if (DataStore.connectionTestURL.startsWith("https://")) {
                                    R.string.connection_test_available
                                } else {
                                    R.string.connection_test_available_http
                                }, elapsed
                            )
                        }
                    )
                }

            } catch (e: Exception) {
                Logs.w(e.toString())
                onMainDispatcher {
                    isEnabled = true
                    setStatus(app.getText(R.string.connection_test_testing))

                    activity.snackbar(
                        app.getString(
                            R.string.connection_test_error, e.readableMessage
                        )
                    ).show()
                }
            }
        }
    }

}
