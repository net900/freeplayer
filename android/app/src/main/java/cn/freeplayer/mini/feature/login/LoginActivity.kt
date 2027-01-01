package cn.freeplayer.mini.feature.login

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import cn.freeplayer.mini.core.model.AccountUser
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.LoginField
import cn.freeplayer.mini.core.model.LoginQr
import cn.freeplayer.mini.core.model.LoginStatus
import cn.freeplayer.mini.core.model.isSmsLoginMethod
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvQrInput
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.feature.settings.styleBrowseInput
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpChip
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference

/** Source-gated login. Browser SMS never takes a phone number, code or upstream credential. */
class LoginActivity : BaseActivity() {

    private lateinit var source: SourceAdapter
    private lateinit var bodyHost: LinearLayout
    private val methodChips = ArrayList<FpChip>()
    private var methods: List<MethodOption> = emptyList()
    private var selectedMethod = 0
    private var sourceEpoch = 0
    private var qrJob: Job? = null
    @Volatile private var currentQr: QrSnapshot? = null
    private var qrSave: FpButton? = null
    private var qrSaveJob: Job? = null
    private var permissionQr: QrSnapshot? = null
    private var requestingGalleryPermission = false
    private val galleryPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        requestingGalleryPermission = false
        val request = permissionQr
        permissionQr = null
        if (request != null && isCurrentQr(request)) {
            if (granted) writeQr(request) else FpToast.show(this, getString(R.string.lg_qr_save_permission))
        }
        qrSave?.isEnabled = currentQr?.let(::isCurrentQr) == true && qrSaveJob?.isActive != true
    }
    private class QrSnapshot(val bitmap: Bitmap, val expiresAt: Long)

    private var browserSession: BrowserSession? = null
    private var browserCreateJob: Job? = null
    private var browserPollJob: Job? = null
    private var browserPane: BrowserLoginPane? = null
    private var browserMessage = R.string.lg_browser_idle
    private var smsSendJob: Job? = null
    private var smsLoginJob: Job? = null
    private class BrowserSession(val id: String, val url: String, val deadline: Long) {
        var confirmation: LoginStatus? = null
    }

    private enum class Kind { QR, SMS_CODE, BROWSER, CUSTOM }

    private data class MethodOption(val key: String, val kind: Kind, val labelRes: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val active = container.sources.active.value
        if (active == null) {
            showBlocked(
                getString(R.string.lg_no_source),
                getString(R.string.browse_login_unavailable),
                getString(R.string.nav_settings),
            ) {
                Router.openSettings(this)
                finish()
            }
            return
        }
        source = active
        sourceEpoch = container.sources.loginEpoch.value
        if (!active.supports(Cap.AUTH)) {
            showBlocked(
                getString(R.string.lg_no_auth),
                getString(R.string.lg_no_auth_desc),
                getString(R.string.lg_close),
            ) { finish() }
            return
        }
        methods = buildMethods()
        if (methods.isEmpty()) {
            showBlocked(
                getString(R.string.lg_method_missing),
                getString(R.string.lg_method_missing_desc),
                getString(R.string.lg_close),
            ) { finish() }
            return
        }
        val preferred = intent.getStringExtra(Router.EXTRA_METHOD).orEmpty()
        val match = methods.indexOfFirst { it.key.equals(preferred, ignoreCase = true) }
        selectedMethod = if (match >= 0) match else 0
        buildShell()
        selectMethod(selectedMethod)
        lifecycleScope.launch {
            container.sources.active.combine(container.sources.loginEpoch) { current, epoch ->
                current === source && epoch == sourceEpoch
            }.collect { valid -> if (!valid && !isFinishing) finish() }
        }
    }

    override fun onResume() {
        super.onResume()
        startBrowserPolling()
    }

    override fun onStop() {
        browserPollJob?.cancel()
        browserPollJob = null
        super.onStop()
    }

    override fun finish() {
        clearBrowserSession()
        clearQr()
        qrJob?.cancel()
        smsSendJob?.cancel()
        smsLoginJob?.cancel()
        super.finish()
    }

    override fun onDestroy() {
        clearBrowserSession()
        clearQr()
        qrJob?.cancel()
        smsSendJob?.cancel()
        smsLoginJob?.cancel()
        super.onDestroy()
    }

    private fun isCurrentLogin(): Boolean = ::source.isInitialized && !isFinishing && !isDestroyed &&
        container.sources.isCurrentLogin(source, sourceEpoch)

    // ------------------------------------------------------------------ methods

    private fun buildMethods(): List<MethodOption> {
        val login = source.manifest?.auth?.login
        val hasCustom = login?.fields?.isNotEmpty() == true && !isSmsLoginMethod(login.method)
        return source.loginMethods.mapNotNull { raw ->
            val value = raw.lowercase()
            val kind = when {
                value in setOf("qrcode", "qr", "scan", "qrcode_login") -> Kind.QR
                value in setOf("browser", "browser_sms", "sms_browser") -> if (source.supportsBrowserSms) Kind.BROWSER else null
                isSmsLoginMethod(raw) -> when {
                    source.supportsNativeSms -> Kind.SMS_CODE
                    source.supportsBrowserSms -> Kind.BROWSER
                    else -> null
                }
                hasCustom -> Kind.CUSTOM
                else -> null
            } ?: return@mapNotNull null
            MethodOption(raw, kind, labelFor(kind))
        }.distinctBy(MethodOption::kind)
    }

    private fun labelFor(kind: Kind): Int = when (kind) {
        Kind.QR -> R.string.lg_method_qr
        Kind.SMS_CODE -> R.string.lg_method_sms
        Kind.BROWSER -> R.string.lg_method_sms
        Kind.CUSTOM -> R.string.lg_method_custom
    }

    // --------------------------------------------------------------------- shell

    private fun buildShell() {
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = PageTopBar(this, getString(R.string.profile_login_title, source.record.name))
        column.addView(top)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@LoginActivity, 28))
        }
        scroll.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        val hpad = maxOf(if (isTv) 48 else 16, (resources.configuration.screenWidthDp - 560) / 2)
        val info = Ui.column(this).apply { setPadding(0, dp(8), 0, dp(4)) }
        val chipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        methodChips.clear()
        if (methods.size > 1) methods.forEachIndexed { index, option ->
            val chip = FpChip(this, getString(option.labelRes))
            chip.setSelectedChip(index == selectedMethod)
            chip.setOnClickListener { selectMethod(index) }
            chipsRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = Ui.dp(this@LoginActivity, 8)
                topMargin = Ui.dp(this@LoginActivity, 4)
                bottomMargin = Ui.dp(this@LoginActivity, 4)
            })
            methodChips.add(chip)
        }
        info.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 6)
        })
        if (methodChips.isNotEmpty()) content.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(this@LoginActivity, hpad)
            rightMargin = Ui.dp(this@LoginActivity, hpad)
        })

        bodyHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(bodyHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(this@LoginActivity, hpad)
            rightMargin = Ui.dp(this@LoginActivity, hpad)
            topMargin = Ui.dp(this@LoginActivity, 12)
        })

        root.setOnApplyWindowInsetsListener { v, insets ->
            val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
            val nav = compat.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = compat.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(nav.left, 0, nav.right, 0)
            content.setPadding(0, 0, 0, Ui.dp(this@LoginActivity, 28) + maxOf(nav.bottom, ime))
            insets
        }
        root.requestApplyInsets()
    }

    private fun showBlocked(title: String, message: String, actionLabel: String, action: () -> Unit) {
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = PageTopBar(this, getString(R.string.lg_title))
        column.addView(top)
        val state = FpStateView(this)
        state.showEmpty(title, message, actionLabel, action)
        column.addView(state, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
            val nav = compat.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = compat.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(nav.left, 0, nav.right, 0)
            state.setPadding(state.paddingLeft, state.paddingTop, state.paddingRight,
                Ui.dp(this@LoginActivity, 24) + maxOf(nav.bottom, ime))
            insets
        }
        root.requestApplyInsets()
    }

    private fun selectMethod(index: Int) {
        if (index !in methods.indices) return
        selectedMethod = index
        qrJob?.cancel()
        qrJob = null
        smsSendJob?.cancel()
        smsSendJob = null
        smsLoginJob?.cancel()
        smsLoginJob = null
        clearBrowserSession()
        clearQr()
        qrSave = null
        browserPane = null
        methodChips.forEachIndexed { position, chip ->
            chip.setSelectedChip(position == index)
        }
        bodyHost.removeAllViews()
        when (methods[index].kind) {
            Kind.QR -> buildQrPane()
            Kind.SMS_CODE -> buildNativeSmsPane()
            Kind.BROWSER -> buildSmsPane()
            Kind.CUSTOM -> buildCustomPane()
        }
    }

    // ---------------------------------------------------------------- QR login

    private fun buildQrPane() {
        val palette = Tokens.palette(this)
        val size = dp(minOf(
            if (isTv) 320 else 240,
            (resources.configuration.screenWidthDp - 72).coerceAtLeast(120),
            (resources.configuration.screenHeightDp - if (methods.size > 1) 300 else 240).coerceAtLeast(140),
        ))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(8), 0, dp(16))
        }
        val status = Ui.text(
            this,
            getString(R.string.lg_qr_loading),
            if (isTv) 19f else 16f,
            palette.text,
            bold = true,
            maxLines = 3,
        ).apply { gravity = Gravity.CENTER }
        val hint = Ui.text(
            this,
            getString(R.string.lg_qr_hint),
            if (isTv) 15f else 12.5f,
            palette.textDim,
            maxLines = 2,
        ).apply { gravity = Gravity.CENTER }
        val frame = FrameLayout(this).apply {
            // Keep the QR quiet zone white for reliable scanning.
            setBackgroundColor(Color.WHITE)
            setPadding(Ui.dp(this@LoginActivity, 12), Ui.dp(this@LoginActivity, 12), Ui.dp(this@LoginActivity, 12), Ui.dp(this@LoginActivity, 12))
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.lg_qr_hint)
        }
        frame.addView(image, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        val copy = Ui.text(this, "", if (isTv) 14f else 12f, palette.textFaint, maxLines = 3).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val action = FpButton(this, getString(R.string.lg_qr_retry), ButtonStyle.SECONDARY).apply {
            minimumHeight = Ui.dp(this@LoginActivity, 48)
            visibility = View.GONE
        }
        action.setOnClickListener { loadQr(image, status, hint, copy, action, size) }
        val save = FpButton(this, getString(R.string.lg_qr_save), ButtonStyle.SECONDARY).apply {
            minimumHeight = dp(48)
            visibility = View.GONE
            setOnClickListener { saveQr() }
        }
        qrSave = save

        body.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 4)
        })
        body.addView(frame, LinearLayout.LayoutParams(size + Ui.dp(this, 24), size + Ui.dp(this, 24)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = Ui.dp(this@LoginActivity, 14)
        })
        body.addView(copy, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 10)
        })
        body.addView(action, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = Ui.dp(this@LoginActivity, 12)
        })
        body.addView(save, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(12)
        })
        bodyHost.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        loadQr(image, status, hint, copy, action, size)
    }

    private fun loadQr(
        image: ImageView,
        status: TextView,
        hint: TextView,
        copy: TextView,
        action: FpButton,
        sizePx: Int,
    ) {
        qrJob?.cancel()
        qrJob = null
        clearQr()
        val palette = Tokens.palette(this)
        action.visibility = View.GONE
        status.setTextColor(palette.text)
        status.text = getString(R.string.lg_qr_loading)
        hint.text = getString(R.string.lg_qr_hint)
        copy.visibility = View.GONE
        image.setImageDrawable(null)
        qrJob = lifecycleScope.launch {
            try {
                val qr = source.loginQr()
                if (!isCurrentLogin()) return@launch
                val expiresAt = BrowserSmsLogin.epochMillis(qr.expireAt)
                val bitmap = when (val content = QrRenderer.resolve(qr.image, qr.token, sizePx, getString(R.string.lg_qr_invalid))) {
                    is QrContent.Local -> content.bitmap
                    is QrContent.Remote -> {
                        val request = ImageRequest.Builder(this@LoginActivity).data(content.url)
                            .size(sizePx.coerceAtLeast(256)).allowHardware(false)
                            .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED)
                            .build()
                        (imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap
                            ?: throw IllegalArgumentException(getString(R.string.lg_qr_invalid))
                    }
                }
                if (!isCurrentLogin()) return@launch
                // Expiry is enforced by the passport service; a local clock skew must
                // not discard a QR code the user can still scan and confirm.
                image.setImageBitmap(bitmap)
                if (qr.copywriting.isNotBlank()) {
                    copy.text = qr.copywriting
                    copy.visibility = View.VISIBLE
                }
                status.text = getString(R.string.lg_qr_waiting)
                currentQr = QrSnapshot(bitmap, expiresAt)
                qrSave?.apply {
                    isEnabled = !requestingGalleryPermission
                    visibility = View.VISIBLE
                }
                pollQr(qr, image, status, action)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isCurrentLogin()) return@launch
                clearQr()
                image.setImageDrawable(null)
                status.setTextColor(palette.dangerText)
                status.text = getString(R.string.lg_qr_failed, e.message ?: getString(R.string.lg_qr_invalid))
                action.setLabel(getString(R.string.lg_qr_retry))
                action.visibility = View.VISIBLE
            }
        }
    }

    private suspend fun pollQr(qr: LoginQr, image: ImageView, status: TextView, action: FpButton) {
        var failures = 0
        val deadline = System.currentTimeMillis() + 10 * 60_000L
        while (isCurrentLogin()) {
            delay(2_000)
            if (System.currentTimeMillis() >= deadline) {
                showQrExpired(image, status, action)
                return
            }
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) continue
            val value = try {
                source.loginQrStatus(qr.token)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (++failures >= 3) status.text = getString(R.string.lg_qr_poll_failed)
                continue
            }
            if (!isCurrentLogin()) return
            failures = 0
            val phase = value.status.lowercase()
            if (value.confirmed || value.loggedIn) {
                clearQr()
                image.setImageDrawable(null)
                status.setText(R.string.lg_qr_confirmed)
                completeLogin()
                return
            }
            if (phase.contains("expire")) {
                showQrExpired(image, status, action)
                return
            }
            if (phase.contains("cancel")) {
                showQrFailed(image, status, action,
                    value.description.ifBlank { getString(R.string.lg_qr_cancelled) })
                return
            }
            if (phase == "failed") {
                showQrFailed(image, status, action,
                    value.description.ifBlank { getString(R.string.lg_qr_login_failed) })
                return
            }
            status.text = value.description.ifBlank {
                getString(if (phase.contains("scan")) R.string.lg_qr_scanned else R.string.lg_qr_waiting)
            }
        }
    }

    private fun showQrExpired(image: ImageView, status: TextView, action: FpButton) {
        clearQr()
        image.setImageDrawable(null)
        status.setTextColor(Tokens.palette(this).textDim)
        status.text = getString(R.string.lg_qr_expired)
        action.setLabel(getString(R.string.lg_qr_refresh))
        action.visibility = View.VISIBLE
    }

    private fun showQrFailed(image: ImageView, status: TextView, action: FpButton, message: String) {
        clearQr()
        image.setImageDrawable(null)
        status.setTextColor(Tokens.palette(this).dangerText)
        status.text = message
        action.setLabel(getString(R.string.lg_qr_refresh))
        action.visibility = View.VISIBLE
    }

    private fun clearQr() {
        currentQr = null
        permissionQr = null
        qrSaveJob?.cancel()
        qrSaveJob = null
        qrSave?.visibility = View.GONE
    }

    private fun isCurrentQr(qr: QrSnapshot): Boolean = currentQr === qr && isCurrentLogin() &&
        (qr.expiresAt == 0L || System.currentTimeMillis() < qr.expiresAt)

    private fun saveQr() {
        val qr = currentQr ?: return
        if (!isCurrentQr(qr) || requestingGalleryPermission || qrSaveJob?.isActive == true) return
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            permissionQr = qr
            requestingGalleryPermission = true
            qrSave?.isEnabled = false
            galleryPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            writeQr(qr)
        }
    }

    private fun writeQr(qr: QrSnapshot) {
        qrSave?.isEnabled = false
        qrSaveJob = lifecycleScope.launch {
            val saved = try {
                QrGallery.save(applicationContext, qr.bitmap) { isCurrentQr(qr) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (isCurrentLogin() && currentQr === qr) {
                qrSave?.isEnabled = isCurrentQr(qr)
                FpToast.show(this@LoginActivity, getString(if (saved) R.string.lg_qr_saved else R.string.lg_qr_save_failed))
            }
        }
    }

    // ------------------------------------------------------- native code login

    private fun buildNativeSmsPane() {
        val palette = Tokens.palette(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(16))
        }
        body.addView(
            Ui.display(this, getString(R.string.lg_sms_title), if (isTv) 22f else 18f, palette.text, maxLines = 2),
        )
        body.addView(
            Ui.text(this, getString(R.string.lg_sms_description), if (isTv) 15f else 12.5f, palette.textDim, maxLines = 3),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@LoginActivity, 4)
            },
        )
        body.addView(fieldLabel(getString(R.string.lg_sms_phone_label)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 14)
        })
        val phone = loginInput(getString(R.string.lg_sms_phone_hint), InputType.TYPE_CLASS_PHONE)
        body.addView(
            TvQrInput.wrap(this, phone, getString(R.string.lg_sms_phone_label), maxLength = 20),
            fieldInputParams(),
        )
        body.addView(fieldLabel(getString(R.string.lg_sms_code_label)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 12)
        })
        val codeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val code = loginInput(getString(R.string.lg_sms_code_hint), InputType.TYPE_CLASS_NUMBER)
        if (TvQrInput.adapt(this, code, getString(R.string.lg_sms_code_label), maxLength = 8)) {
            codeRow.addView(code, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            codeRow.addView(
                TvQrInput.button(this, code, getString(R.string.lg_sms_code_label), maxLength = 8),
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) },
            )
        } else {
            codeRow.addView(code, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val send = FpButton(this, getString(R.string.lg_sms_send), ButtonStyle.SECONDARY).apply {
            minimumHeight = Ui.dp(this@LoginActivity, 46)
        }
        codeRow.addView(send, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        body.addView(codeRow, fieldInputParams())
        val status = Ui.text(this, "", if (isTv) 15f else 12.5f, palette.textDim, maxLines = 3)
        body.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 10)
        })
        val submit = FpButton(this, getString(R.string.lg_sms_login), ButtonStyle.PRIMARY).apply {
            minimumHeight = Ui.dp(this@LoginActivity, 46)
        }
        body.addView(submit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 14)
        })
        send.setOnClickListener {
            val mobile = phone.text?.toString()?.trim().orEmpty()
            if (mobile.filter { it in '0'..'9' }.let { it.removePrefix("86") }.length != 11) {
                FpToast.show(this, getString(R.string.lg_sms_need_phone))
                return@setOnClickListener
            }
            if (smsSendJob?.isActive == true) return@setOnClickListener
            send.setLoading(true)
            send.isEnabled = false
            status.text = getString(R.string.lg_sms_sending)
            smsSendJob = lifecycleScope.launch {
                try {
                    val message = source.sendSmsCode(mobile)
                    if (!isCurrentLogin()) return@launch
                    status.text = message.ifBlank { getString(R.string.lg_sms_sent) }
                    FpToast.show(this@LoginActivity, status.text.toString())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isCurrentLogin()) return@launch
                    status.text = getString(R.string.lg_login_failed, e.message ?: getString(R.string.error_unknown))
                    FpToast.show(this@LoginActivity, status.text.toString())
                } finally {
                    send.setLoading(false)
                    send.isEnabled = true
                }
            }
        }
        submit.setOnClickListener {
            val mobile = phone.text?.toString()?.trim().orEmpty()
            val codeText = code.text?.toString()?.trim().orEmpty()
            if (mobile.filter { it in '0'..'9' }.let { it.removePrefix("86") }.length != 11) {
                FpToast.show(this, getString(R.string.lg_sms_need_phone))
                return@setOnClickListener
            }
            if (codeText.isEmpty()) {
                FpToast.show(this, getString(R.string.lg_sms_need_code))
                return@setOnClickListener
            }
            if (smsLoginJob?.isActive == true) return@setOnClickListener
            submit.setLoading(true)
            status.text = getString(R.string.lg_sms_logging_in)
            smsLoginJob = lifecycleScope.launch {
                val result = runCatching { source.smsCodeLogin(mobile, codeText) }
                if (!isCurrentLogin()) return@launch
                val user = result.getOrElse { error ->
                    submit.setLoading(false)
                    status.text = getString(R.string.lg_login_failed, error.message ?: getString(R.string.error_unknown))
                    FpToast.show(this@LoginActivity, status.text.toString())
                    return@launch
                }
                if (!user.loggedIn && !source.account.loggedIn) {
                    submit.setLoading(false)
                    status.text = getString(R.string.lg_custom_no_account)
                    FpToast.show(this@LoginActivity, status.text.toString())
                    return@launch
                }
                submit.setLoading(false)
                completeLogin()
            }
        }
        bodyHost.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // --------------------------------------------------------------- SMS login

    private fun buildSmsPane() {
        val body = BrowserLoginPane(this, isTv,
            onOpen = {
                val session = browserSession
                when {
                    session == null -> createBrowserSession()
                    session.confirmation != null -> startBrowserPolling()
                    else -> openBrowser(session)
                }
            },
            onRestart = ::createBrowserSession,
            onCancel = {
                clearBrowserSession()
                setBrowserMessage(R.string.lg_browser_cancelled)
            },
        )
        browserPane = body
        bodyHost.addView(body, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        renderBrowserPane()
    }

    private fun setBrowserMessage(message: Int) {
        browserMessage = message
        renderBrowserPane()
    }

    private fun renderBrowserPane() {
        browserPane?.render(browserMessage, hasSession = browserSession != null,
            confirming = browserSession?.confirmation != null)
    }

    private fun createBrowserSession() {
        if (!isCurrentLogin() || browserCreateJob?.isActive == true) return
        clearBrowserSession()
        setBrowserMessage(R.string.lg_browser_loading)
        browserCreateJob = lifecycleScope.launch {
            val reply = try {
                source.createSmsLogin()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isCurrentLogin()) setBrowserMessage(
                    if (BrowserSmsLogin.isOldGateway(e)) R.string.lg_browser_update else R.string.lg_browser_create_failed,
                )
                return@launch
            }
            if (!isCurrentLogin()) return@launch
            val safeUrl = BrowserSmsLogin.safeUrl(reply.loginUrl)
            val duration = BrowserSmsLogin.sessionDuration(reply.expireAt, System.currentTimeMillis())
            when {
                reply.sessionId.isBlank() || reply.loginUrl.isBlank() -> setBrowserMessage(R.string.lg_browser_update)
                safeUrl == null || reply.sessionId.length > 512 -> setBrowserMessage(R.string.lg_browser_invalid_url)
                reply.status == "expired" || duration <= 0 -> setBrowserMessage(R.string.lg_browser_expired)
                reply.status != "new" -> setBrowserMessage(R.string.lg_browser_create_failed)
                else -> {
                    val session = BrowserSession(reply.sessionId, safeUrl, SystemClock.elapsedRealtime() + duration)
                    browserOwner?.get()?.takeUnless { it === this@LoginActivity }?.let { old ->
                        old.clearBrowserSession()
                        old.setBrowserMessage(R.string.lg_browser_cancelled)
                    }
                    browserSession = session
                    browserOwner = WeakReference(this@LoginActivity)
                    setBrowserMessage(R.string.lg_browser_ready)
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && methods[selectedMethod].kind == Kind.BROWSER) {
                        openBrowser(session)
                    }
                    startBrowserPolling()
                }
            }
        }
    }

    private fun openBrowser(session: BrowserSession) {
        if (!isCurrentLogin() || browserSession !== session || session.confirmation != null) return
        if (SystemClock.elapsedRealtime() >= session.deadline) {
            endBrowserSession(R.string.lg_browser_expired)
            return
        }
        if (!window.decorView.hasWindowFocus() && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(session.url).normalizeScheme()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(browserIntent)
            setBrowserMessage(R.string.lg_browser_waiting)
        } catch (_: android.content.ActivityNotFoundException) {
            endBrowserSession(R.string.lg_browser_missing)
        } catch (_: SecurityException) {
            endBrowserSession(R.string.lg_browser_missing)
        }
    }

    private fun startBrowserPolling() {
        val session = browserSession ?: return
        if (!isCurrentLogin() || browserPollJob?.isActive == true ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) return
        browserPollJob = lifecycleScope.launch {
            while (isActive && isCurrentLogin() && browserSession === session) {
                session.confirmation?.let { confirmed ->
                    completeBrowserLogin(session, confirmed)
                    return@launch
                }
                val remaining = session.deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) {
                    endBrowserSession(R.string.lg_browser_expired)
                    return@launch
                }
                val result = try {
                    withTimeoutOrNull(remaining) { source.smsLoginStatus(session.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (BrowserSmsLogin.isOldGateway(e)) {
                        endBrowserSession(R.string.lg_browser_update)
                        return@launch
                    }
                    setBrowserMessage(R.string.lg_browser_reconnecting)
                    delay(minOf(remaining, BrowserSmsLogin.POLL_INTERVAL_MS))
                    continue
                }
                if (!isCurrentLogin() || browserSession !== session) return@launch
                when {
                    result == null || result.status == "expired" -> endBrowserSession(R.string.lg_browser_expired)
                    result.confirmed -> {
                        session.confirmation = result
                        continue
                    }
                    result.status == "failed" -> endBrowserSession(R.string.lg_browser_failed)
                    browserMessage != R.string.lg_browser_ready -> setBrowserMessage(R.string.lg_browser_waiting)
                }
                delay(minOf((session.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0), BrowserSmsLogin.POLL_INTERVAL_MS))
            }
        }
    }

    private suspend fun completeBrowserLogin(session: BrowserSession, confirmed: LoginStatus) {
        setBrowserMessage(R.string.lg_browser_confirming)
        // Only an exact, gateway-confirmed status reaches here. An optional user_error never negates it.
        val user = confirmed.user?.takeIf { it.userId.isNotBlank() || it.userName.isNotBlank() }?.let {
            AccountUser(true, it.userId, it.userName, it.avatar)
        } ?: withTimeoutOrNull(6_000) {
            repeat(3) { attempt ->
                val account = try {
                    source.browserSmsAccount()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (account?.loggedIn == true) return@withTimeoutOrNull account
                if (attempt < 2) delay(BrowserSmsLogin.POLL_INTERVAL_MS)
            }
            null
        }
        if (!isCurrentLogin() || browserSession !== session) return
        if (user == null) {
            setBrowserMessage(R.string.lg_browser_account_pending)
            return
        }
        if (container.sources.publishBrowserLogin(source, sourceEpoch, user)) finishLogin(R.string.lg_login_done)
    }

    private fun endBrowserSession(message: Int) {
        clearBrowserSession()
        setBrowserMessage(message)
    }

    private fun clearBrowserSession() {
        browserCreateJob?.cancel()
        browserCreateJob = null
        browserPollJob?.cancel()
        browserPollJob = null
        browserSession = null
        if (browserOwner?.get() === this) browserOwner = null
    }

    // ------------------------------------------------------------ custom fields

    private fun buildCustomPane() {
        val palette = Tokens.palette(this)
        val login = source.manifest?.auth?.login
        if (login == null || login.fields.isEmpty()) {
            bodyHost.addView(
                Ui.text(this, getString(R.string.lg_method_missing), if (isTv) 17f else 14f, palette.textDim),
            )
            return
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(16))
        }
        if (login.title.isNotBlank()) {
            body.addView(Ui.display(this, login.title, if (isTv) 22f else 18f, palette.text, maxLines = 2))
        }
        if (login.description.isNotBlank()) {
            body.addView(
                Ui.text(this, login.description, if (isTv) 15f else 12.5f, palette.textDim, maxLines = 3),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(this@LoginActivity, 4)
                },
            )
        }
        val inputs = ArrayList<Pair<LoginField, EditText>>()
        login.fields.forEachIndexed { index, field ->
            val labelText = field.label.ifBlank { field.key }
            val label = if (field.required) {
                getString(R.string.lg_custom_required, labelText)
            } else {
                labelText
            }
            body.addView(
                fieldLabel(label),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = if (index == 0 && login.title.isBlank() && login.description.isBlank()) 0 else Ui.dp(this@LoginActivity, 12)
                },
            )
            val multiline = field.type.equals("textarea", ignoreCase = true)
            val input = loginInput(
                field.placeholder.ifBlank { labelText },
                inputTypeFor(field),
                multiline = multiline,
            )
            body.addView(
                TvQrInput.wrap(this, input, labelText, maxLength = 2048),
                fieldInputParams(),
            )
            inputs.add(field to input)
        }
        val option = methods[selectedMethod]
        val method = if (option.key.equals("custom", ignoreCase = true) && login.method.isNotBlank()) {
            login.method
        } else {
            option.key.ifBlank { login.method.ifBlank { "custom" } }
        }
        val submitLabel = login.submitLabel.ifBlank { getString(R.string.lg_custom_submit) }
        val submit = FpButton(this, submitLabel, ButtonStyle.PRIMARY).apply {
            minimumHeight = Ui.dp(this@LoginActivity, 46)
        }
        submit.setOnClickListener {
            val values = LinkedHashMap<String, String>()
            for ((field, input) in inputs) {
                val value = input.text?.toString()?.trim().orEmpty()
                if (field.required && value.isEmpty()) {
                    FpToast.show(
                        this,
                        getString(R.string.lg_custom_field_required, field.label.ifBlank { field.key }),
                    )
                    return@setOnClickListener
                }
                values[field.key] = value
            }
            if (values.isEmpty()) {
                FpToast.show(this, getString(R.string.lg_method_missing))
                return@setOnClickListener
            }
            submit.setLoading(true)
            lifecycleScope.launch {
                val result = runCatching { source.login(method, values) }
                val user = result.getOrElse { error ->
                    submit.setLoading(false)
                    FpToast.show(
                        this@LoginActivity,
                        getString(R.string.lg_login_failed, error.message ?: getString(R.string.error_unknown)),
                    )
                    return@launch
                }
                if (!user.loggedIn && !source.account.loggedIn) {
                    submit.setLoading(false)
                    FpToast.show(this@LoginActivity, getString(R.string.lg_custom_no_account))
                    return@launch
                }
                completeLogin()
            }
        }
        body.addView(submit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 16)
        })
        bodyHost.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun inputTypeFor(field: LoginField): Int = when (field.type.lowercase()) {
        "password", "secret" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        "number", "num", "digit" -> InputType.TYPE_CLASS_NUMBER
        "tel", "phone", "mobile" -> InputType.TYPE_CLASS_PHONE
        "email" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        else -> InputType.TYPE_CLASS_TEXT
    }

    private fun fieldLabel(value: String): TextView =
        Ui.text(this, value, if (isTv) 17f else 14f, Tokens.palette(this).textDim)

    private fun fieldInputParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@LoginActivity, 8)
        }

    private fun loginInput(hint: String, inputType: Int, multiline: Boolean = false): EditText {
        val palette = Tokens.palette(this)
        return EditText(Ui.editorContext(this)).apply {
            this.hint = hint
            setTextColor(palette.text)
            setHintTextColor(palette.textFaint)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (isTv) 17f else 15f)
            includeFontPadding = false
            setSingleLine(!multiline)
            this.inputType = if (multiline) {
                inputType or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else {
                inputType
            }
            gravity = if (multiline) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@LoginActivity, 14), Ui.dp(this@LoginActivity, if (multiline) 12 else 0), Ui.dp(this@LoginActivity, 14), Ui.dp(this@LoginActivity, if (multiline) 12 else 0))
            minHeight = Ui.dp(this@LoginActivity, if (multiline) 110 else 52)
            styleBrowseInput()
            isFocusable = true
            isFocusableInTouchMode = !cn.freeplayer.mini.core.ui.Tokens.isTv(context)
        }
    }

    // ------------------------------------------------------------------ finish

    private suspend fun completeLogin() {
        if (!isCurrentLogin()) return
        clearBrowserSession()
        container.sources.refreshAccount()
        finishLogin(R.string.lg_login_done)
    }

    private fun finishLogin(message: Int) {
        if (!isCurrentLogin()) return
        FpToast.show(this, getString(message))
        setResult(RESULT_OK)
        finish()
    }

    companion object {
        private var browserOwner: WeakReference<LoginActivity>? = null

        @Suppress("DEPRECATION") // RecentTaskInfo.id is the real task ID before API 29.
        internal fun returnToActiveBrowserLogin(caller: Activity) {
            val owner = browserOwner?.get() ?: return
            if (owner.browserSession == null || !owner.isCurrentLogin()) return
            val manager = caller.getSystemService(ActivityManager::class.java) ?: return
            runCatching {
                manager.appTasks.firstOrNull { task ->
                    val info = task.taskInfo
                    (if (Build.VERSION.SDK_INT >= 29) info.taskId else info.id) == owner.taskId
                }?.moveToFront()
            }
        }
    }
}

/** The browser hand-off is this pane's only filled action; QR and custom login use their normal controls. */
internal class BrowserLoginPane(
    context: Context,
    private val tv: Boolean,
    onOpen: () -> Unit,
    onRestart: () -> Unit,
    onCancel: () -> Unit,
) : LinearLayout(context) {
    private val palette = Tokens.palette(context)
    private val bodySize = if (tv) 17f else 14f
    internal val open = Button(context).apply {
        setAllCaps(false)
        setSingleLine(false)
        typeface = FpType.display(context)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (tv) 19f else 16f)
        backgroundTintList = null
        background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), fill(palette.surface3))
            addState(intArrayOf(android.R.attr.state_pressed), fill(palette.accentPressed))
            addState(intArrayOf(android.R.attr.state_focused), fill(palette.accentPressed, palette.onAccent))
            addState(intArrayOf(), fill(palette.accent))
        }
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(palette.textDim, palette.onAccent)))
        setPaddingRelative(dp(16), dp(10), dp(16), dp(10))
        minHeight = dp(if (tv) 60 else 52)
        minimumHeight = minHeight
        isFocusable = true
        stateListAnimator = null
        if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        setOnClickListener { onOpen() }
        FocusHelper.attach(this, 1.03f)
    }
    internal val status = Ui.text(context, "", bodySize, palette.text, bold = true).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    internal val restart = secondary(R.string.lg_browser_restart, onRestart)
    internal val cancel = secondary(R.string.lg_browser_cancel, onCancel)

    init {
        orientation = VERTICAL
        setPadding(0, dp(4), 0, dp(16))
        addView(Ui.text(context, context.getString(R.string.lg_browser_description), bodySize, palette.textDim),
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        addView(open, row(16))
        addView(status, row(12))
        addView(restart, row(8))
        addView(cancel, row(8))
    }

    fun render(message: Int, hasSession: Boolean, confirming: Boolean) {
        val creating = message == R.string.lg_browser_loading
        if (status.text != context.getString(message)) status.setText(message)
        open.setText(when {
            confirming -> R.string.lg_browser_retry_account
            hasSession -> R.string.lg_browser_reopen
            else -> R.string.lg_browser_open
        })
        open.isEnabled = !creating && message != R.string.lg_browser_confirming
        restart.visibility = if (hasSession && !confirming) VISIBLE else GONE
        cancel.visibility = if (hasSession || creating) VISIBLE else GONE
    }

    private fun secondary(label: Int, action: () -> Unit) =
        FpButton(context, context.getString(label), ButtonStyle.GHOST).apply {
            minimumHeight = dp(if (tv) 52 else 48)
            setOnClickListener { action() }
        }

    private fun row(gap: Int) = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(gap) }

    private fun fill(color: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(8).toFloat()
        if (stroke != null) setStroke(dp(2), stroke)
    }

    private fun dp(value: Int) = Ui.dp(context, value)
}