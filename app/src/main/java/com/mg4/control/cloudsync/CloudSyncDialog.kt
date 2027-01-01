package com.mg4.control.cloudsync

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.mg4.control.R
import com.mg4.control.ui.AppDialog
import com.mg4.control.util.LocaleHelper
import java.text.DateFormat
import java.util.Date

/**
 * Landscape head-unit configuration dialog for MG Takip self-hosted Cloud Sync.
 * Mirrors AbrpDialogs layout using existing `dialog_rule_value` and `AppDialog` helpers.
 */
object CloudSyncDialog {
    private const val WIDTH_DP = 960f

    fun show(
        ctx: Context,
        onImportFile: () -> Unit,
        onExportTemplate: () -> Unit,
        onSaved: () -> Unit,
    ) {
        lateinit var dialog: AlertDialog
        val current = CloudSyncStore.read(ctx)
        var flushSec = current.flushIntervalSec
        var allowRemote = current.allowRemoteCommands

        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_rule_value, null)
        view.findViewById<TextView>(R.id.rule_value_title).text = ctx.getString(R.string.cloud_sync_title)
        view.findViewById<TextView>(R.id.rule_value_subtitle).text = ctx.getString(R.string.cloud_sync_dialog_subtitle)
        view.findViewById<View>(R.id.rule_value_back).visibility = View.GONE

        val body = view.findViewById<LinearLayout>(R.id.rule_value_body)
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(ScrollView(ctx).apply {
            addView(box)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 430f))
        })

        fun label(textRes: Int) = TextView(ctx).apply {
            text = ctx.getString(textRes)
            textSize = 18f
            setTextColor(ctx.getColor(R.color.text_primary))
            setPadding(0, dp(ctx, 12f), 0, dp(ctx, 4f))
        }

        fun note(text: String, warn: Boolean = false) = TextView(ctx).apply {
            this.text = text
            textSize = 16f
            setTextColor(ctx.getColor(if (warn) R.color.dash_warn else R.color.text_secondary))
            setPadding(0, dp(ctx, 4f), 0, dp(ctx, 4f))
        }

        fun field(value: String, hint: String, secret: Boolean): EditText = EditText(ctx).apply {
            setText(value)
            this.hint = hint
            textSize = 19f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                (if (secret) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else 0)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(ctx.getColor(R.color.text_primary))
            setHintTextColor(ctx.getColor(R.color.dash_text_lo))
        }

        fun tile(text: String, danger: Boolean = false, onClick: () -> Unit) = TextView(ctx).apply {
            this.text = text
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(ctx.getColor(if (danger) R.color.dash_danger else R.color.text_primary))
            setBackgroundResource(R.drawable.bg_dialog_tile)
            setPadding(dp(ctx, 16f), 0, dp(ctx, 16f), 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(ctx, 52f)).apply {
                marginEnd = dp(ctx, 10f)
            }
            setOnClickListener { onClick() }
        }

        box.addView(label(R.string.cloud_sync_field_url))
        val urlInput = field(current.serverUrl, "https://mg4-takip.duckdns.org", secret = false)
        box.addView(urlInput)

        box.addView(label(R.string.cloud_sync_field_key))
        val keyHint = if (current.deviceKey.isBlank()) {
            "mgt_dev_..."
        } else {
            ctx.getString(R.string.cloud_sync_key_keep_fmt, maskDeviceKey(current.deviceKey))
        }
        val keyInput = field("", keyHint, secret = true)
        box.addView(keyInput)

        box.addView(label(R.string.cloud_sync_field_vin))
        box.addView(note(ctx.getString(R.string.cloud_sync_field_vin_hint)))
        val vinInput = field(current.vin, "LSJWH409...", secret = false)
        box.addView(vinInput)

        box.addView(label(R.string.cloud_sync_field_interval))
        val seg = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_dialog_segments)
            val p = dp(ctx, 4f)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 420f), dp(ctx, 60f)).apply { topMargin = dp(ctx, 4f) }
        }
        val choices = CloudSyncSettings.FLUSH_CHOICES
        val idx = choices.indexOf(flushSec).let { if (it >= 0) it else 1 }
        AppDialog.segments(seg, choices.map { "${it} s" }, idx) { selected ->
            flushSec = choices[selected]
        }
        box.addView(seg)

        val remoteRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 14f), 0, dp(ctx, 2f))
        }
        remoteRow.addView(
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.cloud_sync_allow_remote_commands)
                    textSize = 18f
                    setTextColor(ctx.getColor(R.color.text_primary))
                })
                addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.cloud_sync_allow_remote_commands_hint)
                    textSize = 15f
                    setTextColor(ctx.getColor(R.color.text_secondary))
                    setPadding(0, dp(ctx, 2f), dp(ctx, 12f), 0)
                })
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        remoteRow.addView(
            Switch(ctx).apply {
                isChecked = allowRemote
                setOnCheckedChangeListener { _, checked -> allowRemote = checked }
            },
        )
        box.addView(remoteRow)

        val resultText = note("")
        resultText.visibility = View.GONE

        fun readForm(): CloudSyncSettings = CloudSyncSettings(
            enabled = current.enabled,
            serverUrl = CloudSyncSettings.normalizeUrl(urlInput.text.toString()),
            deviceKey = keyInput.text.toString().trim().ifEmpty { current.deviceKey },
            vin = CloudSyncSettings.normalizeVin(vinInput.text.toString()),
            flushIntervalSec = CloudSyncSettings.clampFlushInterval(flushSec),
            allowRemoteCommands = allowRemote,
        )

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(ctx, 14f), 0, dp(ctx, 6f))
        }
        actions.addView(tile(ctx.getString(R.string.cloud_sync_test)) {
            val form = readForm()
            if (!form.isConfigured) {
                Toast.makeText(ctx, ctx.getString(R.string.cloud_sync_missing_fields), Toast.LENGTH_LONG).show()
                return@tile
            }
            resultText.visibility = View.VISIBLE
            resultText.text = ctx.getString(R.string.cloud_sync_testing)
            resultText.setTextColor(ctx.getColor(R.color.text_secondary))
            CloudSyncManager.testConnection(form.serverUrl, form.deviceKey) { res ->
                if (!dialog.isShowing) return@testConnection
                if (res.isSuccess) {
                    resultText.text = ctx.getString(R.string.cloud_sync_test_ok)
                    resultText.setTextColor(ctx.getColor(R.color.dash_eco))
                } else {
                    val detail = if (res.code < 0) (res.error ?: "network") else "HTTP ${res.code} · ${res.error.orEmpty()}"
                    resultText.text = ctx.getString(R.string.cloud_sync_test_fail_fmt, detail)
                    resultText.setTextColor(ctx.getColor(R.color.dash_warn))
                }
            }
        })
        actions.addView(tile(ctx.getString(R.string.cloud_sync_import_file)) {
            dialog.dismiss()
            onImportFile()
        })
        actions.addView(tile(ctx.getString(R.string.cloud_sync_write_template)) {
            dialog.dismiss()
            onExportTemplate()
        })
        box.addView(actions)
        box.addView(resultText)

        box.addView(note(statusSummary(ctx)))

        view.findViewById<TextView>(R.id.rule_value_cancel).apply {
            text = ctx.getString(R.string.profile_cancel)
            setOnClickListener { dialog.dismiss() }
        }
        view.findViewById<TextView>(R.id.rule_value_ok).apply {
            text = ctx.getString(R.string.rule_save)
            setOnClickListener {
                val form = readForm()
                if (!form.isConfigured) {
                    Toast.makeText(ctx, ctx.getString(R.string.cloud_sync_missing_fields), Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                CloudSyncStore.save(ctx, form)
                CloudSyncManager.refresh(ctx)
                dialog.dismiss()
                onSaved()
            }
        }

        dialog = AppDialog.afficher(ctx, view, WIDTH_DP)
        AppDialog.saisie(dialog, view)
    }

    fun applyImportedFile(ctx: Context, text: String?, source: String, onDone: () -> Unit) {
        val parsed = text?.let { CloudSyncConfigFile.parse(it) }
        if (parsed == null || !parsed.hasAnyValue) {
            AppDialog.confirmer(
                ctx,
                titre = ctx.getString(R.string.cloud_sync_title),
                message = ctx.getString(R.string.cloud_sync_import_none_fmt, source),
                ton = AppDialog.Ton.ALERTE,
                oui = ctx.getString(R.string.nav_close),
            )
            return
        }
        val cur = CloudSyncStore.read(ctx)
        val merged = cur.copy(
            serverUrl = parsed.serverUrl ?: cur.serverUrl,
            deviceKey = parsed.deviceKey ?: cur.deviceKey,
            vin = parsed.vin ?: cur.vin,
            flushIntervalSec = parsed.flushIntervalSec ?: cur.flushIntervalSec,
            allowRemoteCommands = parsed.allowRemoteCommands ?: cur.allowRemoteCommands,
        )
        CloudSyncStore.save(ctx, merged)
        CloudSyncManager.refresh(ctx)
        Toast.makeText(ctx, ctx.getString(R.string.cloud_sync_import_done), Toast.LENGTH_LONG).show()
        onDone()
    }

    fun buildTemplate(ctx: Context): String {
        val localized = LocaleHelper.applyLocale(ctx)
        val cur = CloudSyncStore.read(ctx)
        return CloudSyncConfigFile.template(
            comments = listOf(
                localized.getString(R.string.cloud_sync_template_c1),
                localized.getString(R.string.cloud_sync_template_c2),
                localized.getString(R.string.cloud_sync_template_c3),
            ),
            existingUrl = cur.serverUrl,
            existingVin = cur.vin,
        )
    }

    fun statusSummary(ctx: Context): String {
        val st = CloudSyncManager.status
        val cfg = CloudSyncStore.read(ctx)
        if (!cfg.isConfigured) return ctx.getString(R.string.cloud_sync_status_unconfigured)
        val pending = CloudSyncManager.pendingCount(ctx)
        val lastOk = st.lastSuccessAtMs?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } ?: "—"
        val base = if (!cfg.enabled) {
            ctx.getString(R.string.cloud_sync_status_disabled_fmt, pending)
        } else if (st.lastError != null) {
            ctx.getString(R.string.cloud_sync_status_error_fmt, pending, st.sentPoints, st.lastError)
        } else {
            ctx.getString(R.string.cloud_sync_status_active_fmt, pending, st.sentPoints, lastOk)
        }
        return if (cfg.enabled && st.wsConnected) {
            val wsText = ctx.getString(if (st.streaming) R.string.cloud_sync_ws_live else R.string.cloud_sync_ws_connected)
            "$base · $wsText"
        } else {
            base
        }
    }

    private fun dp(ctx: Context, v: Float) = AppDialog.dp(ctx, v)
}
