package com.shilapi.xcertplay.cs11

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.ToneGenerator
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.text.InputType
import android.widget.*
import com.shilapi.xcertplay.CarPlayPicture
import com.shilapi.xcertplay.cs11.Option.*
import java.util.Locale

internal const val ICON = 4
internal const val EXPORT = 5
internal const val IMPORT = 6
internal const val REPORT = 7

internal class SettingsPanel(
    private val activity: Cs11Activity,
    private val options: Options,
    private val report: () -> String,
    private val changed: () -> Unit,
) {
    private fun text(id: Int) = activity.getString(id)
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private fun titleView(label: String) = TextView(activity).apply {
        text = label
        textSize = TITLE_SP
        setTextColor(activity.accentColor)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        val gap = dp(ROW_INSET_DP)
        setPadding(gap, gap, gap, gap)
    }

    private fun dialog(title: Int) = AlertDialog.Builder(activity).setCustomTitle(titleView(text(title)))
        .setNegativeButton(android.R.string.cancel, null)

    // Holo's built-in single-line list truncates the setting value at large font scales.
    private fun list(title: String, rows: List<Pair<String, () -> Unit>>) {
        val adapter = object : ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1, rows.map { it.first }) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    setSingleLine(false)
                    layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    minimumHeight = dp(Cs11Activity.CONTROL_HEIGHT_DP)
                    val inset = dp(ROW_INSET_DP)
                    val gap = dp(ROW_GAP_DP)
                    setPadding(inset, gap, inset, gap)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
        }
        AlertDialog.Builder(activity).setCustomTitle(titleView(title)).setAdapter(adapter) { _, index ->
            attempt(rows[index].second)
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private companion object {
        const val ROW_INSET_DP = 16
        const val ROW_GAP_DP = 8
        const val ICON_PREVIEW_DP = 192
        const val TITLE_SP = 18f
    }

    private fun attempt(block: () -> Unit) {
        runCatching(block).onFailure { Toast.makeText(activity, R.string.settings_failed, Toast.LENGTH_LONG).show() }
    }

    private fun menu(title: Int, rows: List<Pair<String, () -> Unit>>) {
        list(text(title), rows)
    }

    fun open() {
        val groups = Option.entries.map { it.group }.distinct()
        menu(R.string.settings_settings, buildList {
            add(text(R.string.settings_search) to { search() })
            groups.forEach { id -> add(text(id) to { category(id) }) }
            add(text(R.string.settings_about) to {
                dialog(R.string.settings_about).setMessage("HuaPlay CS11 0.9 · DiPlay\nAGPL-3.0-only")
                    .setPositiveButton("GitHub") { _, _ -> attempt {
                        activity.startActivity(Intent(Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://github.com/hushaohua21/HuaPlay")))
                    } }.show()
                Unit
            })
        })
    }

    private fun search() {
        val box = EditText(activity).apply { isSingleLine = true }
        dialog(R.string.settings_search).setView(box).setPositiveButton(android.R.string.ok) { _, _ ->
            val query = box.text.toString().trim()
            val matches = Option.entries.map { it.group }.distinct()
                .flatMap { rows(it, live = false) }
                .filter { it.first.substringBefore(" · ").contains(query, true) }
            if (matches.isEmpty()) Toast.makeText(activity, R.string.settings_none, Toast.LENGTH_SHORT).show()
            else menu(R.string.settings_search, matches)
        }.show()
    }

    fun category(id: Int, live: Boolean = false) {
        val heading = if (live) text(id) else text(id) + " · " + text(R.string.settings_effect)
        list(heading, rows(id, live))
    }

    private fun rows(id: Int, live: Boolean): List<Pair<String, () -> Unit>> {
        val refresh = { category(id, live) }
        val rows = mutableListOf<Pair<String, () -> Unit>>()
        fun action(title: Int, block: () -> Unit) { rows.add(text(title) to block) }
        if (id == R.string.settings_vehicle) action(R.string.settings_icon, ::icon)
        if (id == R.string.settings_tools) {
            action(R.string.settings_report) { diagnostics() }
            action(R.string.settings_export) { document(EXPORT) }
            action(R.string.settings_import_file) { document(IMPORT) }
        }
        for (o in Option.entries.filter { it.group == id }) {
            if (o == CHANNEL && options.number(LINK) != 2) continue
            rows.add(row(o, refresh))
        }
        if (id == R.string.settings_connection) {
            action(R.string.settings_forget) {
                dialog(R.string.settings_forget).setPositiveButton(android.R.string.ok) { _, _ ->
                    TrustedPhone(activity).forget()
                }.show()
            }
            action(R.string.settings_setup) { activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            action(R.string.settings_wifi) { activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            action(R.string.settings_help) { dialog(R.string.settings_help).setMessage(R.string.settings_steps).show() }
        }
        if (id == R.string.settings_picture) {
            if (live) action(R.string.settings_original) {
                CarPlayPicture.showOriginal(true)
                dialog(R.string.settings_original).setOnDismissListener { CarPlayPicture.showOriginal(false) }.show()
            }
            action(R.string.settings_reset) { CarPlayPicture.reset(CarPlayPicture.preferences(activity)); refresh() }
        }
        return rows
    }

    private fun row(o: Option, after: () -> Unit): Pair<String, () -> Unit> =
        (text(o.title) + " · " + label(o, options[o])) to { edit(o, after) }

    private fun label(o: Option, value: String): String {
        val n = value.toIntOrNull() ?: return value
        return when {
            o.toggle -> text(if (n == 1) R.string.settings_on else R.string.settings_off)
            o.items != 0 -> text(o.items).split('/')[n]
            o.unit == "time" -> String.format(Locale.ROOT, "%02d:%02d", n / 60, n % 60)
            n == 0 && (o == FPS || o == LENGTH || o == CHANNEL) -> text(R.string.settings_auto)
            o == CORNERS && n == SQUARE_CORNERS -> text(R.string.settings_square_corners)
            o == CORNERS && n == com.shilapi.xcertplay.CarPlayBlackCornerOverlay.IPHONE_MASK -> text(R.string.settings_phone_mask)
            o == CORNERS && n == 0 -> text(R.string.settings_auto)
            o == GRACE && n == BackgroundLease.UNTIL_DISCONNECT -> text(R.string.settings_until_disconnect)
            n == 0 && (o == SWIPE || o == GRACE || o == SIRI_DOUBLE) -> text(R.string.settings_off)
            else -> value + o.unit
        }
    }

    fun edit(o: Option, after: () -> Unit) {
        fun save(value: String) {
            options.save(o, value)
            changed()
            if (o != THEME) after()
        }
        val current = options[o]
        if (o.unit == "time") {
            val time = current.toInt()
            TimePickerDialog(activity, { _, hour, minute -> save((hour * 60 + minute).toString()) },
                time / 60, time % 60, true).show()
            return
        }
        val choices = when {
            o.toggle -> listOf(0, 1)
            o.items != 0 -> o.range!!.toList()
            else -> o.steps
        }
        if (choices != null) {
            dialog(o.title).setSingleChoiceItems(choices.map { label(o, it.toString()) }.toTypedArray(),
                choices.indexOf(current.toInt())) { d, index ->
                d.dismiss()
                if (o == LINK && choices[index] == AUTO_HOTSPOT) {
                    dialog(o.title).setMessage(R.string.settings_hotspot_confirm)
                        .setPositiveButton(android.R.string.ok) { _, _ -> save(AUTO_HOTSPOT.toString()) }.show()
                } else save(choices[index].toString())
            }.show()
            return
        }
        val box = EditText(activity).apply {
            isSingleLine = true
            if (!o.text) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(current)
            selectAll()
        }
        val builder = dialog(o.title).setView(box).setPositiveButton(R.string.settings_save, null)
            .setNeutralButton(R.string.settings_reset) { _, _ -> save(o.initial) }
        if (o.range != null) builder.setMessage("${o.range.first} … ${o.range.last} ${o.unit}")
        val audition = o == NAV || o == MEDIA
        if (audition) builder.setNegativeButton(R.string.settings_audition, null)
        val popup = builder.show()
        if (audition) {
            var tone: ToneGenerator? = null
            popup.setOnDismissListener { tone?.release() }
            popup.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                val value = box.text.toString().trim()
                if (!o.valid(value)) box.error = text(R.string.settings_bad)
                else attempt {
                    tone?.release()
                    tone = null
                    val player = ToneGenerator(value.toInt(), 15)
                    tone = player
                    check(player.startTone(ToneGenerator.TONE_PROP_BEEP, 300))
                }
            }
        }
        popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = box.text.toString().trim()
            if (!o.valid(value)) box.error = text(R.string.settings_bad)
            else { popup.dismiss(); save(value) }
        }
    }

    private fun icon() {
        val vehicle = VehicleIcon(activity)
        val bytes = vehicle.load().data
        val preview = ImageView(activity).apply {
            setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            adjustViewBounds = true
            maxHeight = minOf(resources.displayMetrics.heightPixels / 3, resources.displayMetrics.widthPixels)
        }
        dialog(R.string.settings_icon).setView(preview)
            .setPositiveButton(R.string.settings_choose) { _, _ -> attempt {
                chooseFile(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE), ICON)
            } }
            .setNeutralButton(R.string.settings_reset) { _, _ -> vehicle.reset(); changed() }.show()
    }

    fun crop(image: android.graphics.Bitmap) {
        val metrics = activity.resources.displayMetrics
        val side = minOf(dp(ICON_PREVIEW_DP), metrics.heightPixels / 3, metrics.widthPixels / 3)
        val crop = VehicleCrop(activity, image)
        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView(text(R.string.settings_crop)))
            addView(SeekBar(activity).apply {
                max = 300
                contentDescription = text(R.string.settings_crop)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) = crop.zoom(progress)
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                })
            })
        }
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(crop, side, side)
            addView(controls, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        dialog(R.string.settings_icon).setView(ScrollView(activity).apply { addView(row) })
            .setPositiveButton(R.string.settings_save) { _, _ -> attempt {
                VehicleIcon(activity).save(crop.result())
                changed()
            } }.show()
    }

    fun confirmImport(json: String) {
        dialog(R.string.settings_import_file).setMessage(R.string.settings_restore)
            .setPositiveButton(android.R.string.ok) { _, _ -> attempt { options.restore(json); changed() } }.show()
    }

    private fun chooseFile(intent: Intent, code: Int) {
        if (intent.resolveActivity(activity.packageManager) != null) {
            try {
                activity.startActivityForResult(intent, code)
                return
            } catch (_: android.content.ActivityNotFoundException) {
                // Some firmwares advertise an unavailable document handler.
            }
        }
        localFiles(code)
    }

    internal fun localFiles(code: Int) {
        val documents = LocalDocuments(activity)
        val folder = documents.directory.path
        if (code == EXPORT || code == REPORT) {
            dialog(R.string.settings_local_files)
                .setMessage(activity.getString(R.string.settings_local_output, folder))
                .setPositiveButton(R.string.settings_save) { _, _ ->
                    activity.saveLocal(documents, code, if (code == REPORT) report() else options.export())
                }.show()
            return
        }
        val files = documents.choices(code)
        if (files.isEmpty()) {
            val formats = if (code == IMPORT) "JSON" else "PNG / JPEG / WebP"
            dialog(R.string.settings_local_files)
                .setMessage(activity.getString(R.string.settings_local_input, formats, folder))
                .setPositiveButton(R.string.settings_rescan) { _, _ -> attempt { localFiles(code) } }.show()
        } else {
            list(text(R.string.settings_local_files), files.map { file ->
                file.name to { activity.fileResult(code, documents.input(code, file)) }
            })
        }
    }

    private fun document(code: Int) {
        val diagnostic = code == REPORT
        val intent = Intent(if (code == IMPORT) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(if (diagnostic) "text/plain" else "application/json")
        if (code != IMPORT) intent.putExtra(Intent.EXTRA_TITLE, if (diagnostic) "HuaPlay.txt" else "HuaPlay.json")
        fun launch() = attempt { chooseFile(intent, code) }
        if (diagnostic) launch() else dialog(R.string.settings_tools).setMessage(R.string.settings_backup_hint)
            .setPositiveButton(android.R.string.ok) { _, _ -> launch() }.show()
    }

    fun diagnostics(live: Boolean = false) {
        val body = report()
        if (live) {
            // Opening a document picker or share sheet can stop a foreground-only session.
            dialog(R.string.settings_report)
                .setMessage(body + "\n" + text(R.string.settings_save_after_disconnect)).show()
            return
        }
        dialog(R.string.settings_report).setMessage(body)
            .setPositiveButton(R.string.settings_logs) { _, _ -> document(REPORT) }
            .setNeutralButton(R.string.settings_share) { _, _ -> attempt {
                activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, body), text(R.string.settings_share)))
            } }.show()
    }
}
