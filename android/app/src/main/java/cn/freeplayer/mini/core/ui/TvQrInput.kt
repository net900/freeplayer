package cn.freeplayer.mini.core.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpSheet
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * TV remote text input: every TV EditText gets a QR button beside it. Scanning
 * opens a LAN page on the phone where text/URLs can be pasted and sent back;
 * a built-in remote-keyboard grid covers the no-phone case.
 */
object TvQrInput {
    private const val TAG_ADAPTED = "fp_tv_qr_adapted"
    private const val TAG_BUTTON = "fp_tv_qr_button"
    private const val TAG_WRAPPED = "fp_tv_qr_wrapped"

    fun isTvInput(context: Context): Boolean = BuildConfig.TV_EDITION || Tokens.isTv(context)

    fun adapt(
        context: Context,
        input: EditText,
        label: String,
        maxLength: Int = 4096,
        onReceived: ((String) -> Unit)? = null,
        handleKeys: Boolean = true,
    ): Boolean {
        if (!isTvInput(context)) return false
        // Always refresh the listener with the latest label/maxLength: a generic
        // style pass may run first and a field-specific wrap() runs later.
        input.tag = TAG_ADAPTED
        runCatching { input.showSoftInputOnFocus = false }
        input.isFocusable = true
        input.isFocusableInTouchMode = false
        if (android.os.Build.VERSION.SDK_INT >= 26) input.defaultFocusHighlightEnabled = false
        input.setOnClickListener { show(context, input, label, maxLength, onReceived) }
        if (handleKeys) {
            input.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                ) {
                    show(context, input, label, maxLength, onReceived)
                    true
                } else false
            }
        }
        return true
    }

    fun button(
        context: Context,
        input: EditText,
        label: String,
        maxLength: Int = 4096,
        onReceived: ((String) -> Unit)? = null,
    ): View {
        val palette = Tokens.palette(context)
        val button = FpIconButton(context, FpIcons.qr_code, 48).apply {
            tag = TAG_BUTTON
            contentDescription = "扫码输入 $label"
            setTint(palette.text)
            background = Ui.rounded(context, palette.surface2, 12f)
            setOnClickListener { show(context, input, label, maxLength, onReceived) }
        }
        FocusHelper.attach(button, 1.05f)
        return button
    }

    /** Wraps a TV EditText in a row with its scan button; returns the input unchanged off TV. */
    fun wrap(
        context: Context,
        input: EditText,
        label: String,
        maxLength: Int = 4096,
        rowHeight: Int? = null,
        onReceived: ((String) -> Unit)? = null,
    ): View {
        if (!adapt(context, input, label, maxLength, onReceived)) return input
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (rowHeight != null) Gravity.TOP else Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            tag = TAG_WRAPPED
        }
        val inputHeight = if (rowHeight != null) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        row.addView(input, LinearLayout.LayoutParams(0, inputHeight, 1f))
        val scan = button(context, input, label, maxLength, onReceived)
        row.addView(scan, LinearLayout.LayoutParams(dp(context, 52), dp(context, 52)).apply {
            marginStart = dp(context, 8)
            if (rowHeight != null) gravity = Gravity.TOP
        })
        return row
    }

    fun show(
        context: Context,
        input: EditText,
        label: String,
        maxLength: Int = 4096,
        onReceived: ((String) -> Unit)? = null,
    ) {
        val activity = context.findActivity() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val palette = Tokens.palette(activity)
        val multiline = input.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        val sheet = FpSheet(activity, "手机扫码输入")
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), dp(activity, 20))
        }
        content.addView(Ui.text(
            activity,
            "用同一 Wi-Fi 下的手机浏览器扫码，或在电视上用遥控器键盘输入${if (label.isBlank()) "" else "「$label」"}。",
            if (Tokens.isTv(activity)) 14.5f else 13f,
            palette.textDim,
            maxLines = 3,
        ).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        val qrSize = dp(activity, 176)
        val qr = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = Ui.rounded(activity, Color.WHITE, 14f)
            setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 10))
            contentDescription = "手机扫码输入二维码"
        }
        content.addView(qr, LinearLayout.LayoutParams(qrSize, qrSize).apply { topMargin = dp(activity, 10) })
        val urlView = Ui.text(activity, "", 12f, palette.textFaint, maxLines = 2).apply {
            gravity = Gravity.CENTER
            setTextIsSelectable(false)
        }
        content.addView(urlView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(activity, 8) })
        val status = Ui.text(activity, "", 13.5f, palette.text, maxLines = 2).apply {
            gravity = Gravity.CENTER
        }
        content.addView(status, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(activity, 6) })

        var server: TvRemoteInputServer? = null
        val keyboard = FpButton(activity, "遥控器键盘", ButtonStyle.SECONDARY).apply {
            minimumHeight = dp(activity, 48)
            setOnClickListener {
                sheet.dismiss()
                showKeyboard(activity, input, label, maxLength, onReceived)
            }
        }
        val close = FpButton(activity, "关闭", ButtonStyle.GHOST).apply {
            minimumHeight = dp(activity, 48)
            setOnClickListener { sheet.dismiss() }
        }
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actions.addView(keyboard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(activity, 10)
        })
        actions.addView(close, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(activity, 10) })

        val remote = TvRemoteInputServer(label, multiline, maxLength) { text ->
            Handler(Looper.getMainLooper()).post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                applyText(input, text, maxLength)
                onReceived?.invoke(text)
                sheet.dismiss()
            }
        }
        server = remote
        val url = if (remote.start()) remote.url else null
        if (url != null) {
            urlView.text = url
            status.text = "等待手机输入并发送…"
            renderQr(qr, url, qrSize)
        } else {
            qr.visibility = View.GONE
            urlView.visibility = View.GONE
            status.text = "未找到局域网地址，请使用遥控器键盘输入。"
        }
        sheet.setOnDismissListener {
            runCatching { server?.close() }
        }
        sheet.setBody(content)
        sheet.setOnShowListener {
            sheet.content.post { if (sheet.isShowing) keyboard.requestFocus() }
        }
        sheet.show()
    }

    private fun showKeyboard(
        activity: Activity,
        input: EditText,
        label: String,
        maxLength: Int,
        onReceived: ((String) -> Unit)?,
    ) {
        val palette = Tokens.palette(activity)
        val sheet = FpSheet(activity, if (label.isBlank()) "遥控器输入" else "遥控器输入 · $label")
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 14), dp(activity, 4), dp(activity, 14), dp(activity, 10))
        }
        val buffer = StringBuilder(input.text?.toString().orEmpty().take(maxLength))
        val preview = Ui.text(activity, "", 15f, palette.text, maxLines = 2).apply {
            setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6))
            background = Ui.rounded(activity, palette.surface2, 10f)
        }
        fun refresh() {
            preview.text = if (buffer.isEmpty()) "（空）" else buffer.toString()
        }
        refresh()
        content.addView(preview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(activity, 8) })

        var upper = false
        val letterRows = mutableListOf<LinearLayout>()
        fun keyView(text: String, weight: Float = 1f, action: () -> Unit): TextView {
            val key = TextView(activity).apply {
                this.text = text
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(TvUi.pillTextColors(activity))
                background = TvUi.pillBackground(activity, 10f)
                isFocusable = true
                isFocusableInTouchMode = false
                minHeight = dp(activity, 38)
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    action()
                    refresh()
                }
            }
            TvUi.activateOnEnter(key)
            FocusHelper.attach(key, 1.04f)
            return key
        }

        fun row(keys: List<Pair<String, () -> Unit>>): LinearLayout {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
            }
            for ((text, action) in keys) {
                row.addView(keyView(text, action = action), LinearLayout.LayoutParams(0, dp(activity, 40), 1f).apply {
                    setMargins(dp(activity, 2), dp(activity, 1), dp(activity, 2), dp(activity, 1))
                })
            }
            content.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            return row
        }

        val letterKeys = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        for (line in letterKeys) {
            val row = row(line.map { ch ->
                ch.toString() to { if (buffer.length < maxLength) buffer.append(if (upper) ch.uppercaseChar() else ch) }
            })
            letterRows.add(row)
        }
        row(buildList {
            add("⇧" to {
                upper = !upper
                for (r in letterRows) for (i in 0 until r.childCount) {
                    val key = r.getChildAt(i) as? TextView ?: continue
                    val raw = key.text.toString()
                    key.text = if (upper) raw.uppercase() else raw.lowercase()
                }
            })
            for (digit in "1234567890") {
                add(digit.toString() to { if (buffer.length < maxLength) buffer.append(digit) })
            }
        })
        row(listOf(
            ":" to { if (buffer.length < maxLength) buffer.append(':') },
            "/" to { if (buffer.length < maxLength) buffer.append('/') },
            "." to { if (buffer.length < maxLength) buffer.append('.') },
            "-" to { if (buffer.length < maxLength) buffer.append('-') },
            "_" to { if (buffer.length < maxLength) buffer.append('_') },
            "?" to { if (buffer.length < maxLength) buffer.append('?') },
            "=" to { if (buffer.length < maxLength) buffer.append('=') },
            "&" to { if (buffer.length < maxLength) buffer.append('&') },
            "%" to { if (buffer.length < maxLength) buffer.append('%') },
            "#" to { if (buffer.length < maxLength) buffer.append('#') },
            "@" to { if (buffer.length < maxLength) buffer.append('@') },
            "+" to { if (buffer.length < maxLength) buffer.append('+') },
        ))
        row(listOf(
            "空格" to { if (buffer.length < maxLength) buffer.append(' ') },
            "删除" to { if (buffer.isNotEmpty()) buffer.deleteCharAt(buffer.length - 1) },
            "清空" to { buffer.clear() },
            "取消" to { sheet.dismiss() },
        ))
        val confirm = FpButton(activity, "确定", ButtonStyle.PRIMARY).apply {
            minimumHeight = dp(activity, 42)
            setOnClickListener {
                val value = buffer.toString().take(maxLength)
                applyText(input, value, maxLength)
                onReceived?.invoke(value)
                sheet.dismiss()
            }
        }
        content.addView(confirm, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(activity, 6) })
        sheet.setBody(content)
        sheet.setOnShowListener {
            sheet.content.post {
                if (!sheet.isShowing) return@post
                val first = letterRows.firstOrNull()?.getChildAt(0) as? View ?: confirm
                first.requestFocus()
            }
        }
        sheet.show()
    }

    private fun applyText(input: EditText, text: String, maxLength: Int) {
        val value = text.take(maxLength)
        input.setText(value)
        input.setSelection(value.length)
    }

    private fun renderQr(image: ImageView, url: String, size: Int) {
        runCatching {
            val matrix = QRCodeWriter().encode(
                url,
                BarcodeFormat.QR_CODE,
                size.coerceAtLeast(256),
                size.coerceAtLeast(256),
                mapOf(EncodeHintType.MARGIN to 1),
            )
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) {
                    pixels[offset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
                }
            }
            image.setImageBitmap(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888))
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
