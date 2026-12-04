package com.octavio.tinta

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.octavio.tinta.canvas.Elements
import com.octavio.tinta.export.ExportSaver
import com.octavio.tinta.export.Exporter
import com.octavio.tinta.export.Render
import com.octavio.tinta.jnotes.JnotesImporter
import com.octavio.tinta.model.Find
import com.octavio.tinta.model.Note
import com.octavio.tinta.model.NoteInfo
import com.octavio.tinta.storage.CloudBackup
import com.octavio.tinta.ui.Fonts
import com.octavio.tinta.ui.PageThumbs
import com.octavio.tinta.storage.HandText
import com.octavio.tinta.storage.Imports
import com.octavio.tinta.storage.JnotesBatch
import com.octavio.tinta.storage.Library
import com.octavio.tinta.storage.NoteStore
import com.octavio.tinta.ui.Chrome
import com.octavio.tinta.ui.FolderDrag
import com.octavio.tinta.ui.Popups
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class MainActivity : TintaActivity() {

    private lateinit var store: NoteStore
    private lateinit var prefs: Prefs
    private lateinit var emptyView: TextView
    private lateinit var foldersBox: LinearLayout

    /** Arrastrar notas y carpetas hasta otra carpeta (mantener apretada y mover). */
    private val drag = FolderDrag(
        canDrop = { item, target -> canDrop(item, target) },
        onDrop = { item, target -> dropInto(item, target) },
        onHoverOpen = { open(it) },
    )
    private lateinit var folderTitle: TextView
    private val adapter = NotesAdapter()
    private val thumbs = LruCache<String, Bitmap>(64)
    private var notesList: RecyclerView? = null
    private val thumbLoader = Executors.newFixedThreadPool(2)

    /** Todas las notas, sin filtrar por carpeta. */
    private var notes: List<NoteInfo> = emptyList()

    /** Carpeta abierta: null para todas, [NO_FOLDER] para las que no tienen. */
    private var folder: String? = null

    private lateinit var searchBox: EditText
    private lateinit var searchStatus: TextView

    /** Lo leído de la letra de cada nota, para buscar. Se llena al empezar a buscar. */
    private val handLines = HashMap<String, List<HandText.Line>>()
    private var handReading = false

    /** Las notas encontradas por lo escrito: qué dice el renglón (para mostrarlo debajo del título). */
    private val snippets = HashMap<String, String>()
    private val searchLater = Runnable { showFolder() }

    private val query get() = if (::searchBox.isInitialized) searchBox.text.toString().trim() else ""

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importAll(uris)
    }

    /** Para refrescar «Quitar» en Configuración cuando termina de copiarse la imagen. */
    private var refreshMenuRow: (() -> Unit)? = null
    private var refreshListRow: (() -> Unit)? = null

    private val pickMenuImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) saveWallpaper(uri, prefs.menuWallpaperFile(), { prefs.menuImage = System.currentTimeMillis() }) {
            refreshMenuRow?.invoke()
        }
    }

    private val pickListImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) saveWallpaper(uri, prefs.listWallpaperFile(), { prefs.listImage = System.currentTimeMillis() }) {
            refreshListRow?.invoke()
        }
    }

    private lateinit var cloud: CloudBackup
    private lateinit var cloudRow: TextView

    /** Elegir la carpeta de la copia en Drive (o donde sea). */
    private val pickBackupFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) cloud.connect(uri, null)
    }

    /** Elegir una copia para traer sus notas. */
    private val pickBackupSource = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoreFrom(uri)
    }

    /** "Guardar como…" de una exportación. Tiene que existir antes de que la pantalla arranque. */
    private val exportSaver = ExportSaver(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        SideBySide.watch(this)
        findViewById<View>(R.id.root).padForSystemBars()
        store = NoteStore.get(this)
        prefs = Prefs(this)
        emptyView = findViewById(R.id.empty)
        foldersBox = findViewById(R.id.folders)
        folderTitle = findViewById(R.id.folder_title)
        folder = prefs.folder

        val list = findViewById<RecyclerView>(R.id.list)
        val columns = ((resources.configuration.screenWidthDp - 240) / 260).coerceAtLeast(2)
        adapter.columns = columns
        list.layoutManager = GridLayoutManager(this, columns).apply {
            // Las carpetas van arriba, en sus filas; un hueco completa la última, así las notas
            // empiezan en una fila nueva.
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (adapter.isGap(position)) adapter.gapSpan else 1
            }
        }
        list.adapter = adapter
        // Una tarjeta que cambia (la nota recién editada) se repinta en su lugar, sin una copia que
        // se funde encima: la miniatura nueva llega sola y no parpadea.
        (list.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        notesList = list
        // Soltar en un lugar vacío de la lista: a la carpeta que se está viendo.
        drag.area(list) { if (query.isEmpty()) targetFolder() else null }
        drag.area(foldersBox.parent as View) { null }
        folderTitle.movementMethod = android.text.method.LinkMovementMethod.getInstance()

        findViewById<View>(R.id.new_note).setOnClickListener { newNote() }
        // PDF para escribir encima; el mismo botón sigue aceptando los .Jnotes.
        findViewById<View>(R.id.import_jnotes).setOnClickListener { pickFiles.launch(arrayOf("application/pdf", "*/*")) }
        findViewById<TextView>(R.id.dark).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(if (isDark) R.drawable.ic_light else R.drawable.ic_dark, 0, 0, 0)
            setText(if (isDark) R.string.light_mode else R.string.dark_mode)
            setOnClickListener {
                prefs.dark = !isDark
                recreate()
            }
        }
        findViewById<View>(R.id.settings).setOnClickListener { showSettings() }
        findViewById<View>(R.id.open_map).setOnClickListener {
            startActivity(Intent(this, MapActivity::class.java), SideBySide.sameSide(this))
        }
        searchBox = findViewById(R.id.search)
        searchStatus = findViewById(R.id.search_status)
        searchBox.doAfterTextChanged {
            searchBox.removeCallbacks(searchLater)
            searchBox.postDelayed(searchLater, SEARCH_DELAY_MS)
        }
        searchBox.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            searchBox.removeCallbacks(searchLater)
            showFolder()
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(searchBox.windowToken, 0)
            true
        }
        applyColors()
        cloud = CloudBackup.get(this)
        cloudRow = findViewById(R.id.cloud)
        cloudRow.setOnClickListener { cloudMenu(it) }
        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    override fun onResume() {
        super.onResume()
        // Si se cambió el modo desde el editor, esta pantalla quedó con el anterior.
        if (prefs.dark != isDark || prefs.look != lookShown) {
            recreate()
            return
        }
        // Las notas pudieron cambiar en el editor: si se está buscando, se vuelven a leer.
        handReading = false
        refresh()
        cloud.onStatus = ::showCloudStatus
        showCloudStatus()
        // Al volver de una nota: si hubo cambios, se suben.
        cloud.backup()
    }

    override fun onPause() {
        super.onPause()
        if (cloud.onStatus == ::showCloudStatus) cloud.onStatus = null
    }

    // --- Google Drive ---

    private fun showCloudStatus() {
        if (cloud.target == null) {
            cloudRow.text = getString(R.string.cloud_connect)
            return
        }
        if (cloud.needsFolder) {
            cloudRow.text = getString(R.string.cloud_needs_folder)
            return
        }
        val state = when {
            cloud.running -> "subiendo…"
            cloud.lastError != null -> "no se pudo subir (tocá para ver)"
            cloud.lastBackup == 0L -> "todavía sin subir"
            System.currentTimeMillis() - cloud.lastBackup < 60_000L -> "copia recién subida"
            else -> "copia " + DateUtils.getRelativeTimeSpanString(cloud.lastBackup, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase()
        }
        cloudRow.text = "Copia en Drive\n$state"
    }

    private fun cloudMenu(anchor: View) {
        if (cloud.target == null) {
            AlertDialog.Builder(this)
                .setTitle(R.string.cloud_connect)
                .setMessage(R.string.cloud_explain)
                .setPositiveButton(R.string.cloud_choose) { _, _ -> pickBackupFolder.launch(null) }
                .setNeutralButton(R.string.cloud_restore_other) { _, _ -> pickBackupSource.launch(arrayOf(CloudBackup.MIME, "application/octet-stream", "*/*")) }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        if (cloud.needsFolder) {
            AlertDialog.Builder(this)
                .setTitle(R.string.cloud_needs_folder_title)
                .setMessage(R.string.cloud_needs_folder_explain)
                .setPositiveButton(R.string.cloud_choose) { _, _ -> pickBackupFolder.launch(null) }
                .setNeutralButton(R.string.cloud_restore_previous) { _, _ ->
                    cloud.target?.let { uri -> confirm(getString(R.string.cloud_restore_confirm), "Traer") { restoreFrom(uri, resolveNewest = true) } }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        PopupMenu(this, anchor).apply {
            cloud.targetName?.let { menu.add("Archivo: $it").isEnabled = false }
            cloud.lastError?.let { error ->
                menu.add("Último error: $error").isEnabled = false
            }
            menu.add("Subir ahora").setOnMenuItemClickListener {
                cloud.backup(force = true)
                true
            }
            menu.add("Traer las notas de la copia…").setOnMenuItemClickListener {
                cloud.target?.let { uri -> confirm(getString(R.string.cloud_restore_confirm), "Traer") { restoreFrom(uri, resolveNewest = true) } }
                true
            }
            menu.add(getString(R.string.cloud_restore_other)).setOnMenuItemClickListener {
                pickBackupSource.launch(arrayOf(CloudBackup.MIME, "application/octet-stream", "*/*"))
                true
            }
            menu.add("Guardar la copia en otra carpeta…").setOnMenuItemClickListener {
                pickBackupFolder.launch(null)
                true
            }
            menu.add("Dejar de copiar en Drive").setOnMenuItemClickListener {
                confirm("¿Dejar de copiar en Drive? El archivo que ya está en Drive no se borra.", "Dejar de copiar") { cloud.disconnect() }
                true
            }
            show()
        }
    }

    private fun restoreFrom(uri: Uri, resolveNewest: Boolean = false) {
        hint("Trayendo las notas de la copia…")
        Thread({
            val result = runCatching {
                val source = if (resolveNewest) cloud.latestBackupUri() ?: error("todavía no hay una copia") else uri
                contentResolver.openInputStream(source)?.use { input ->
                    cloud.restore(input, EditorActivity::isOpen) { text -> runOnUiThread { cloudRow.text = text } }
                } ?: error("no se pudo leer el archivo")
            }
            runOnUiThread {
                result.onSuccess { r ->
                    r.ids.forEach(NoteCache::drop)
                    val parts = mutableListOf<String>()
                    fun n(k: Int, one: String, many: String) = if (k == 1) "1 $one" else "$k $many"
                    if (r.added > 0) parts.add(n(r.added, "nota nueva", "notas nuevas"))
                    if (r.updated > 0) parts.add(n(r.updated, "actualizada", "actualizadas"))
                    if (r.skipped > 0) parts.add(n(r.skipped, "ya estaba al día", "ya estaban al día"))
                    if (r.busy.isNotEmpty()) parts.add("sin tocar porque están abiertas: ${r.busy.joinToString(", ")}")
                    if (r.redrawn > 0) parts.add(n(r.redrawn, "página de PDF dibujada de nuevo", "páginas de PDF dibujadas de nuevo"))
                    toast(if (parts.isEmpty()) "La copia no tenía notas" else parts.joinToString("; "), long = true)
                    showCloudStatus()
                    refresh()
                }.onFailure { toast("No se pudo traer la copia: ${it.message}", long = true) }
            }
        }, "tinta-restaurar").start()
    }

    /** Con la pantalla dividida esta pantalla no se pausa: el modo cambiado en la otra mitad se ve al volver. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && (prefs.dark != isDark || prefs.look != lookShown)) recreate()
    }

    // --- Colores del menú principal (Configuración) ---

    /** El color de la barra de carpetas: sus renglones (que se rearman) con textos que se lean. */
    private var menuColor: Int? = null

    private fun applyColors() {
        prefs.menuColor?.let { c ->
            // El color queda detrás de la imagen. Los textos se ajustan en el contenido, no en la foto.
            findViewById<View>(R.id.sidebar).setBackgroundColor(c)
            Chrome.contrast(findViewById(R.id.sidebar_body), c)
            menuColor = c
        }
        prefs.listColor?.let { c ->
            // El fondo de atrás de todo (también detrás de las barras del sistema).
            findViewById<View>(R.id.root).setBackgroundColor(c)
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = !Chrome.isDark(c)
                isAppearanceLightNavigationBars = !Chrome.isDark(c)
            }
            // Los textos sobre el fondo.
            for (id in listOf(R.id.folder_title, R.id.empty, R.id.search_status)) Chrome.contrast(findViewById(id), c)
            crumbColor = Chrome.muted(c)
            // El buscador y los botones de arriba son del color del fondo (hundido y en relieve), con
            // textos que se leen sobre él; las tarjetas también (paintCard).
            for (id in listOf(R.id.search, R.id.import_jnotes, R.id.new_note)) Chrome.paint(findViewById(id), c)
        }
        applyWallpapers()
        Fonts.apply(window.decorView, prefs.font)
    }

    /** La foto de la barra de carpetas y la del fondo de la lista, cada una con su opacidad. */
    private fun applyWallpapers() {
        showWallpaper(R.id.sidebar_image, prefs.menuWallpaper(), prefs.menuImageAlpha)
        showWallpaper(R.id.list_image, prefs.listWallpaper(), prefs.listImageAlpha)
    }

    private fun showWallpaper(id: Int, file: File?, alphaPercent: Int) {
        val view = findViewById<ImageView>(id)
        val previous = (view.drawable as? BitmapDrawable)?.bitmap
        val bitmap = file?.let { Elements.decode(it, WALL_MAX, hardware = true) }
        if (bitmap == null) {
            view.setImageDrawable(null)
            view.visibility = View.GONE
        } else {
            view.setImageBitmap(bitmap)
            view.imageTintList = null
            view.imageAlpha = alphaPercent.coerceIn(0, 100) * 255 / 100
            view.visibility = View.VISIBLE
        }
        if (previous != null && previous !== bitmap && !previous.isRecycled) previous.recycle()
    }

    /** Copia la imagen elegida, la endereza y la achica. El sello se guarda sólo si salió bien. */
    private fun saveWallpaper(uri: Uri, dest: File, onSaved: () -> Unit, onReady: () -> Unit) {
        store.io.execute {
            val ok = runCatching { writeWallpaper(uri, dest) }.isSuccess
            if (ok) onSaved()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (!ok) toast(getString(R.string.image_unreadable)) else {
                    applyWallpapers()
                    onReady()
                }
            }
        }
    }

    private fun writeWallpaper(uri: Uri, dest: File) {
        val folder = dest.parentFile ?: error("sin carpeta")
        val src = File(folder, dest.name + ".src")
        val tmp = File(folder, dest.name + ".tmp")
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                src.outputStream().use { input.copyTo(it) }
            } ?: error("no se pudo leer")
            val decoded = Elements.decode(src, WALL_MAX, hardware = false) ?: error("no es una imagen")
            val bitmap = upright(src, decoded)
            try {
                val written = FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 86, it) }
                if (!written || tmp.length() == 0L) error("no se pudo guardar")
                if (!tmp.renameTo(dest)) tmp.copyTo(dest, overwrite = true)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } finally {
            src.delete()
            tmp.delete()
        }
    }

    /** Las fotos del teléfono suelen venir acostadas: se guardan ya derechas. */
    private fun upright(source: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(source.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }

    // --- Configuración ---

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun showSettings() {
        val pad = dp(24f).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f).toInt(), pad, 0)
        }
        box.addView(Switch(this).apply {
            text = getString(R.string.help_messages)
            textSize = 16f
            setTextColor(getColor(R.color.ink))
            isChecked = prefs.helpMessages
            setOnCheckedChangeListener { _, on ->
                prefs.helpMessages = on
                Help.on = on
            }
        })
        box.addView(TextView(this).apply {
            text = getString(R.string.help_messages_hint)
            textSize = 13f
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(4f).toInt(), dp(56f).toInt(), 0)
        })
        box.addView(Switch(this).apply {
            text = getString(R.string.hold_to_erase)
            textSize = 16f
            setTextColor(getColor(R.color.ink))
            isChecked = prefs.holdToErase
            minimumHeight = dp(48f).toInt()
            setPadding(0, dp(16f).toInt(), 0, 0)
            setOnCheckedChangeListener { _, on -> prefs.holdToErase = on }
        })
        box.addView(TextView(this).apply {
            text = getString(R.string.hold_to_erase_hint)
            textSize = 13f
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(4f).toInt(), dp(56f).toInt(), 0)
        })
        box.addView(TextView(this).apply {
            text = getString(R.string.font)
            textSize = 16f
            setTextColor(getColor(R.color.ink))
            setPadding(0, dp(20f).toInt(), 0, 0)
        })
        box.addView(TextView(this).apply {
            text = getString(R.string.font_hint)
            textSize = 13f
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(4f).toInt(), 0, dp(8f).toInt())
        })
        val fontChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (f in Fonts.Family.entries) {
            fontChips.addView(TextView(this).apply {
                text = f.label
                textSize = 15f
                typeface = Fonts.typeface(f.id)
                setTextColor(getColor(R.color.ink))
                background = getDrawable(R.drawable.bg_tool)
                val p = dp(12f).toInt()
                setPadding(p, dp(8f).toInt(), p, dp(8f).toInt())
                isSelected = prefs.font == f.id
                setOnClickListener {
                    prefs.font = f.id
                    for (i in 0 until fontChips.childCount) fontChips.getChildAt(i).isSelected = fontChips.getChildAt(i) === this
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f).toInt()
            })
        }
        box.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(fontChips)
        })
        // Colores de la interfaz.
        box.addView(TextView(this).apply {
            text = getString(R.string.colors)
            textSize = 16f
            setTextColor(getColor(R.color.ink))
            setPadding(0, dp(20f).toInt(), 0, 0)
        })
        fun colorRow(title: String, original: Int, current: Int?, palette: List<Int> = com.octavio.tinta.ui.Chrome.COLORS, save: (Int?) -> Unit) {
            box.addView(TextView(this).apply {
                text = title
                textSize = 13f
                setTextColor(getColor(R.color.muted))
                setPadding(0, dp(10f).toInt(), 0, dp(2f).toInt())
            })
            box.addView(Popups.colorChoices(this, original, palette, current, columns = 8, onPick = save))
        }
        colorRow(getString(R.string.color_top_bar), getColor(R.color.chrome), prefs.topBarColor) { prefs.topBarColor = it }
        colorRow(getString(R.string.color_tools), getColor(R.color.toolbar), prefs.toolsColor) { prefs.toolsColor = it }
        colorRow(getString(R.string.color_tab), getColor(R.color.paper), prefs.tabColor) { prefs.tabColor = it }
        fun imageRow(
            title: String,
            hint: String,
            target: ImageView,
            hasImage: () -> Boolean,
            alpha: () -> Int,
            onAlpha: (Int) -> Unit,
            onPick: () -> Unit,
            onClear: () -> Unit,
            hold: ((() -> Unit) -> Unit),
        ) {
            box.addView(TextView(this).apply {
                text = title
                textSize = 13f
                setTextColor(getColor(R.color.muted))
                setPadding(0, dp(10f).toInt(), 0, dp(2f).toInt())
            })
            box.addView(TextView(this).apply {
                text = hint
                textSize = 13f
                setTextColor(getColor(R.color.muted))
                setPadding(0, 0, 0, dp(4f).toInt())
            })
            val clear = TextView(this).apply {
                text = getString(R.string.remove_image)
                textSize = 15f
                setTextColor(getColor(R.color.accent))
                background = getDrawable(R.drawable.bg_tool)
                val pad = dp(12f).toInt()
                setPadding(pad, dp(8f).toInt(), pad, dp(8f).toInt())
                minHeight = dp(44f).toInt()
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val pick = TextView(this).apply {
                text = getString(R.string.pick_image)
                textSize = 15f
                setTextColor(getColor(R.color.accent))
                background = getDrawable(R.drawable.bg_tool)
                val pad = dp(12f).toInt()
                setPadding(pad, dp(8f).toInt(), pad, dp(8f).toInt())
                minHeight = dp(44f).toInt()
                gravity = android.view.Gravity.CENTER_VERTICAL
                setOnClickListener { onPick() }
            }
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            buttons.addView(pick)
            buttons.addView(clear, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f).toInt()
            })
            box.addView(buttons)
            val label = TextView(this).apply {
                textSize = 13f
                setTextColor(getColor(R.color.muted))
                setPadding(0, dp(6f).toInt(), 0, 0)
            }
            box.addView(label)
            val seek = SeekBar(this).apply { max = 100 }
            box.addView(seek)
            fun refresh() {
                clear.visibility = if (hasImage()) View.VISIBLE else View.GONE
                val a = alpha().coerceIn(0, 100)
                label.text = getString(R.string.image_opacity, a)
                if (seek.progress != a) seek.progress = a
            }
            clear.setOnClickListener {
                onClear()
                refresh()
            }
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                    label.text = getString(R.string.image_opacity, progress)
                    if (!fromUser) return
                    onAlpha(progress)
                    target.imageAlpha = progress.coerceIn(0, 100) * 255 / 100
                }
                override fun onStartTrackingTouch(s: SeekBar) = Unit
                override fun onStopTrackingTouch(s: SeekBar) = Unit
            })
            refresh()
            hold(::refresh)
        }
        colorRow(getString(R.string.color_menu), getColor(R.color.sidebar), prefs.menuColor) { prefs.menuColor = it }
        imageRow(
            getString(R.string.menu_image),
            getString(R.string.menu_image_hint),
            findViewById(R.id.sidebar_image),
            { prefs.menuWallpaper() != null },
            { prefs.menuImageAlpha },
            { prefs.menuImageAlpha = it },
            { pickMenuImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            {
                prefs.menuImage = 0L
                prefs.menuWallpaperFile().delete()
                applyWallpapers()
            },
        ) { refreshMenuRow = it }
        colorRow(getString(R.string.color_list), getColor(R.color.chrome), prefs.listColor) { prefs.listColor = it }
        // El mapa de nodos: su fondo y el color de los nodos.
        colorRow(getString(R.string.color_map), prefs.listColor ?: getColor(R.color.chrome), prefs.mapColor) { prefs.mapColor = it }
        colorRow(getString(R.string.color_nodes), getColor(R.color.accent), prefs.nodeColor, com.octavio.tinta.model.Tool.INK_COLORS.toList()) { prefs.nodeColor = it }
        imageRow(
            getString(R.string.list_image),
            getString(R.string.list_image_hint),
            findViewById(R.id.list_image),
            { prefs.listWallpaper() != null },
            { prefs.listImageAlpha },
            { prefs.listImageAlpha = it },
            { pickListImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            {
                prefs.listImage = 0L
                prefs.listWallpaperFile().delete()
                applyWallpapers()
            },
        ) { refreshListRow = it }
        box.addView(Switch(this).apply {
            text = getString(R.string.finger_undo)
            textSize = 16f
            setTextColor(getColor(R.color.ink))
            isChecked = prefs.fingerUndo
            minimumHeight = dp(48f).toInt()
            setPadding(0, dp(16f).toInt(), 0, 0)
            setOnCheckedChangeListener { _, on -> prefs.fingerUndo = on }
        })
        box.addView(TextView(this).apply {
            text = getString(R.string.finger_undo_hint)
            textSize = 13f
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(4f).toInt(), dp(56f).toInt(), 0)
        })
        // Al cerrar, si cambió, la pantalla se vuelve a armar (sin o con las etiquetas de los botones).
        AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton(R.string.ok, null)
            .setOnDismissListener {
                refreshMenuRow = null
                refreshListRow = null
                if (prefs.look != lookShown) recreate()
            }
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        thumbLoader.shutdownNow()
    }

    private fun refresh() {
        store.io.execute {
            val all = store.notes()
            runOnUiThread {
                notes = all
                showFolder()
            }
        }
    }

    // --- Carpetas ---

    private fun showFolder() {
        val lib = store.library
        val folders = lib.folders()
        if (folder != null && folder != NO_FOLDER && folders.none { it.id == folder }) folder = null
        // Sin carpetas no hay "Sin carpeta": se vuelve a todas.
        if (folder == NO_FOLDER && folders.isEmpty()) folder = null
        prefs.folder = folder
        val q = query
        val shown = when {
            q.isNotEmpty() -> searchResults(q)
            folder == null -> notes
            folder == NO_FOLDER -> notes.filter { it.folder == null }
            else -> notes.filter { it.folder == folder }
        }
        // Las carpetas de este nivel, como en un explorador (al buscar, las que se llaman así).
        val cards = when {
            q.isNotEmpty() -> Find.normalize(q).let { nq -> folders.filter { Find.normalize(it.name).contains(nq) } }
            folder == NO_FOLDER -> emptyList()
            else -> lib.children(folder)
        }
        if (q.isEmpty()) {
            snippets.clear()
            searchStatus.visibility = View.GONE
        }
        adapter.submit(cards, shown)
        folderTitle.text = when {
            q.isNotEmpty() -> "Buscar «$q»"
            folder == null -> getString(R.string.all_notes)
            folder == NO_FOLDER -> getString(R.string.no_folder)
            else -> breadcrumb(folder!!)
        }
        emptyView.visibility = if (shown.isEmpty() && cards.isEmpty()) View.VISIBLE else View.GONE
        when {
            q.isNotEmpty() -> emptyView.text = "No aparece en ninguna nota."
            else -> emptyView.setText(if (folder == null) R.string.empty else R.string.empty_folder)
        }

        foldersBox.removeAllViews()
        addFolderRow(getString(R.string.all_notes), R.drawable.ic_notes, notes.size, folder == null, depth = 0, drop = Drop(null)) { open(null) }
        // El árbol: las de arriba de todo, y abiertas las que llevan a la carpeta que se ve.
        val openPath = folder?.takeIf { it != NO_FOLDER }?.let { id -> lib.path(id).map { it.id }.toSet() }.orEmpty()
        fun tree(parent: String?, depth: Int) {
            for (f in lib.children(parent)) {
                val inside = lib.subtree(f.id)
                val count = notes.count { it.folder in inside }
                addFolderRow(f.name, R.drawable.ic_folder, count, folder == f.id, depth = depth, onMenu = { folderMenu(it, f) }, drop = Drop(f.id)) {
                    open(f.id)
                }
                if (f.id in openPath) tree(f.id, depth + 1)
            }
        }
        tree(null, 0)
        if (folders.isNotEmpty()) {
            addFolderRow(getString(R.string.no_folder), R.drawable.ic_folder, notes.count { it.folder == null }, folder == NO_FOLDER, depth = 0, drop = Drop(null)) {
                open(NO_FOLDER)
            }
        }
        val here = targetFolder()?.let { lib.folder(it)?.name }
        addFolderRow(if (here != null) getString(R.string.new_folder_in, here) else getString(R.string.new_folder), R.drawable.ic_folder_add, -1, false, depth = 0) {
            newFolder()
        }
        menuColor?.let { Chrome.contrast(foldersBox, it) }
        Fonts.apply(foldersBox, prefs.font)
    }

    /** Color de las partes de la ruta que llevan a otra carpeta (con un fondo oscuro, más claro). */
    private var crumbColor: Int? = null

    /** "Todas las notas › Física › Termo", y cada parte lleva a esa carpeta. */
    private fun breadcrumb(id: String): CharSequence {
        val out = android.text.SpannableStringBuilder()
        fun part(text: String, target: String?, last: Boolean) {
            val start = out.length
            out.append(text)
            if (!last) {
                out.setSpan(object : android.text.style.ClickableSpan() {
                    override fun onClick(widget: View) = open(target)
                    override fun updateDrawState(ds: android.text.TextPaint) {
                        ds.color = crumbColor ?: getColor(R.color.muted)
                        ds.isUnderlineText = false
                    }
                }, start, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.append("  ›  ")
                out.setSpan(android.text.style.ForegroundColorSpan(crumbColor ?: getColor(R.color.muted)), out.length - 5, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        part(getString(R.string.all_notes), null, last = false)
        val path = store.library.path(id)
        for ((i, f) in path.withIndex()) part(f.name, f.id, last = i == path.lastIndex)
        return out
    }

    /** "Física › Termo", para mostrar dónde está una carpeta o una nota. */
    private fun pathName(id: String?): String? = id?.let { store.library.path(it).joinToString(" › ") { f -> f.name }.ifEmpty { null } }

    private fun open(id: String?) {
        val moved = folder != id
        folder = id
        // Elegir una carpeta deja de buscar.
        if (query.isNotEmpty()) searchBox.setText("")
        showFolder()
        // Otra carpeta empieza arriba, no a la altura en que se había dejado la anterior.
        if (moved) notesList?.scrollToPosition(0)
    }

    // --- Buscar ---

    /** Las notas con `q` en el título o en lo escrito (en todas las carpetas). */
    private fun searchResults(q: String): List<NoteInfo> {
        readHandwriting()
        val nq = Find.normalize(q)
        snippets.clear()
        val out = ArrayList<NoteInfo>()
        for (info in notes) {
            val lines = handLines[info.id].orEmpty()
            var first: HandText.Match? = null
            var n = 0
            for (line in lines) {
                val m = line.match(nq) ?: continue
                // Se muestra el primero que está tal cual, si hay.
                if (first == null || m.errors < first.errors) first = m
                n++
            }
            if (first != null) snippets[info.id] = "«${first.text}»" + if (n > 1) " y ${n - 1} más" else ""
            // La dañada no tiene título legible: igual tiene que seguir en la lista.
            if (first != null || info.damaged || Find.normalize(info.title).contains(nq)) out.add(info)
        }
        return out
    }

    /** Empieza a leer la letra de las notas (las ya leídas salen enseguida del disco). */
    private fun readHandwriting() {
        if (handReading) return
        handReading = true
        val open = notes.map { it.id }.filter(EditorActivity::isOpen).toSet()
        searchStatus.visibility = View.GONE
        HandText.get(this).readAll(
            notes.filter { !it.damaged },
            load = { id -> runCatching { store.load(id) }.getOrNull() },
            isOpen = { it in open },
            progress = { text ->
                searchStatus.text = text
                searchStatus.visibility = if (text != null && query.isNotEmpty()) View.VISIBLE else View.GONE
            },
            each = { id, lines ->
                handLines[id] = lines
                // Se vuelve a filtrar, pero no con cada nota: a lo sumo un par de veces por segundo.
                if (query.isNotEmpty()) {
                    searchBox.removeCallbacks(searchLater)
                    searchBox.postDelayed(searchLater, REFILTER_MS)
                }
            },
        )
    }

    /** Destino de arrastre de una fila de la barra: la carpeta a la que lleva (null: fuera de las carpetas). */
    private class Drop(val folder: String?)

    /**
     * Una fila de la barra lateral; con `onMenu`, lleva un botón ⋮. Con `drop`, se le pueden soltar
     * notas y carpetas encima; si además es una carpeta (`onMenu` y `drop.folder`), mantenerla
     * apretada la levanta para arrastrarla (soltarla sin mover abre el menú).
     */
    private fun addFolderRow(
        name: String,
        icon: Int,
        count: Int,
        selected: Boolean,
        depth: Int,
        onMenu: ((View) -> Unit)? = null,
        drop: Drop? = null,
        onClick: () -> Unit,
    ) {
        val row = TextView(this, null, 0, R.style.SidebarItem).apply {
            text = if (count >= 0) "$name  ·  $count" else name
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            // Las de adentro, corridas: se ve qué carpeta está dentro de cuál.
            if (depth > 0) setPaddingRelative(paddingStart + dp(18f).toInt() * depth, paddingTop, paddingEnd, paddingBottom)
            isSelected = selected
            setOnClickListener { onClick() }
        }
        if (onMenu == null) {
            if (drop != null) drag.target(row, drop.folder, open = false, radiusDp = 10f)
            foldersBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f).toInt()))
            return
        }
        val more = ImageView(this).apply {
            setImageResource(R.drawable.ic_more)
            background = getDrawable(R.drawable.bg_tool)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Opciones de la carpeta «$name»"
            tip(contentDescription)
            setOnClickListener { onMenu(it) }
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(row, LinearLayout.LayoutParams(0, dp(44f).toInt(), 1f))
            addView(more, LinearLayout.LayoutParams(dp(36f).toInt(), dp(44f).toInt()))
        }
        val id = drop?.folder
        row.setOnLongClickListener {
            if (id != null) drag.start(line, FolderDrag.Item.Folder(id), 1f) { onMenu(more) } else onMenu(more)
            true
        }
        if (drop != null) drag.target(line, id, radiusDp = 10f)
        foldersBox.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f).toInt()))
    }

    /** Una carpeta nueva dentro de la que está abierta (o arriba de todo). */
    private fun newFolder(parent: String? = targetFolder()) {
        val title = store.library.folder(parent)?.let { getString(R.string.new_folder_in, it.name) } ?: getString(R.string.new_folder)
        askText(title, "") { name ->
            store.io.execute {
                val f = store.library.create(name, parent)
                runOnUiThread { open(f.id) }
            }
        }
    }

    private fun folderMenu(anchor: View, f: Library.Folder) {
        val lib = store.library
        val inside = lib.subtree(f.id)
        val insideNotes = notes.filter { it.folder in inside }
        val up = lib.parentOf(f.id)
        PopupMenu(this, anchor).apply {
            menu.add(R.string.rename).setOnMenuItemClickListener {
                askText(getString(R.string.rename), f.name) { name ->
                    store.io.execute {
                        lib.rename(f.id, name)
                        runOnUiThread { showFolder() }
                    }
                }
                true
            }
            menu.add(R.string.new_subfolder).setOnMenuItemClickListener {
                newFolder(f.id)
                true
            }
            menu.add(R.string.move_folder).setOnMenuItemClickListener {
                moveFolder(f)
                true
            }
            menu.add(R.string.delete_folder_only).setOnMenuItemClickListener {
                val where = lib.folder(up)?.name?.let { "«$it»" } ?: getString(R.string.no_folder).lowercase()
                confirm(getString(R.string.delete_folder, f.name, where), getString(R.string.delete)) {
                    store.io.execute {
                        lib.delete(f.id)
                        runOnUiThread { if (folder == f.id) folder = up }
                        refresh()
                    }
                }
                true
            }
            if (insideNotes.isNotEmpty()) {
                val label = if (insideNotes.size == 1) getString(R.string.delete_folder_and_note) else getString(R.string.delete_folder_and_notes, insideNotes.size)
                menu.add(label).setOnMenuItemClickListener {
                    deleteFolderWithNotes(f, insideNotes)
                    true
                }
            }
            show()
        }
    }

    /** Pasa la carpeta (con lo que tiene) adentro de otra, o arriba de todo. */
    private fun moveFolder(f: Library.Folder) {
        val lib = store.library
        val inside = lib.subtree(f.id)
        val targets = lib.folders().filter { it.id !in inside }.map { it to (pathName(it.id) ?: it.name) }.sortedBy { it.second.lowercase() }
        val names = (listOf(getString(R.string.top_level)) + targets.map { it.second }).toTypedArray()
        val current = lib.parentOf(f.id)?.let { p -> targets.indexOfFirst { it.first.id == p } + 1 } ?: 0
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.move_folder_title, f.name))
            .setSingleChoiceItems(names, current) { dialog, which ->
                dialog.dismiss()
                val target = if (which == 0) null else targets[which - 1].first.id
                store.io.execute {
                    lib.moveFolder(f.id, target)
                    refresh()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Borra la carpeta y las notas que tiene (pide confirmación; las abiertas no se pueden borrar). */
    private fun deleteFolderWithNotes(f: Library.Folder, inside: List<NoteInfo>) {
        val open = inside.filter { EditorActivity.isOpen(it.id) }
        if (open.isNotEmpty()) {
            toast(getString(R.string.close_first_named, open.joinToString(", ") { "«${it.title}»" }), long = true)
            return
        }
        val message = if (inside.size == 1) {
            getString(R.string.delete_folder_and_note_confirm, f.name, inside[0].title)
        } else {
            getString(R.string.delete_folder_and_notes_confirm, f.name, inside.size)
        }
        confirm(message, getString(R.string.delete)) {
            inside.forEach { NoteCache.drop(it.id) }
            store.io.execute {
                inside.forEach { store.delete(it.id) }
                val up = store.library.parentOf(f.id)
                val gone = store.library.deleteTree(f.id)
                runOnUiThread {
                    if (folder in gone) folder = up
                    refresh()
                }
            }
        }
    }

    private fun moveToFolder(info: NoteInfo) {
        val folders = store.library.folders()
        if (folders.isEmpty()) {
            toast("Primero creá una carpeta en la barra de la izquierda")
            return
        }
        // Con la ruta de cada una ("Física › Termo"), ordenadas por ruta.
        val sorted = folders.map { it to (pathName(it.id) ?: it.name) }.sortedBy { it.second.lowercase() }
        val names = (sorted.map { it.second } + getString(R.string.no_folder)).toTypedArray()
        val current = sorted.indexOfFirst { it.first.id == info.folder }.let { if (it < 0) sorted.size else it }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.move_to_folder).removeSuffix("…"))
            .setSingleChoiceItems(names, current) { dialog, which ->
                dialog.dismiss()
                val target = sorted.getOrNull(which)?.first?.id
                store.io.execute {
                    store.library.move(info.id, target)
                    refresh()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Si se puede soltar `item` en `target` (null: fuera de las carpetas): no donde ya está, ni una carpeta dentro de sí misma. */
    private fun canDrop(item: FolderDrag.Item, target: String?): Boolean {
        val lib = store.library
        return when (item) {
            is FolderDrag.Item.Note -> lib.folderOf(item.id) != target
            is FolderDrag.Item.Folder -> target !in lib.subtree(item.id) && lib.parentOf(item.id) != target
        }
    }

    private fun dropInto(item: FolderDrag.Item, target: String?) {
        val lib = store.library
        val where = lib.folder(target)?.name?.let { "a «$it»" }
        when (item) {
            is FolderDrag.Item.Note -> {
                hint("Nota movida " + (where ?: "afuera de las carpetas"))
                store.io.execute {
                    lib.move(item.id, target)
                    refresh()
                }
            }
            is FolderDrag.Item.Folder -> {
                hint("Carpeta movida " + (where ?: "arriba de todo"))
                store.io.execute {
                    lib.moveFolder(item.id, target)
                    refresh()
                }
            }
        }
    }

    /** La carpeta donde van las notas nuevas o importadas: la abierta, si es una carpeta. */
    private fun targetFolder() = folder?.takeIf { it != NO_FOLDER }

    // --- Notas ---

    private fun openNote(id: String) {
        if (notes.any { it.id == id && it.damaged }) {
            toast(getString(R.string.damaged_note_open))
            return
        }
        if (EditorActivity.isOpen(id)) {
            toast(getString(R.string.already_open))
            return
        }
        val intent = Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, id)
        // Encontrada por lo escrito: la nota se abre mostrando dónde.
        if (snippets.containsKey(id)) intent.putExtra(EditorActivity.EXTRA_SEARCH, query)
        // Con la lista al lado de una nota, la nota tocada se abre en la mitad de la lista.
        startActivity(intent, SideBySide.sameSide(this))
    }

    private fun newNote() {
        val note = EditorActivity.createNote(store, prefs, targetFolder())
        openNote(note.id) // el editor carga en el mismo hilo de disco, después de guardar
    }

    // --- Importar ---

    /** Un PDF o un .Jnotes abierto o compartido desde otra app (por ejemplo, desde el propio Jnotes). */
    private fun handleIncoming(intent: Intent?) {
        // Reabierta desde Recientes, la tarea vuelve con el intent con que nació: el archivo ya se importó.
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.action == JnotesBatch.ACTION) {
            if (JnotesBatch.pending(this)) importJnotesBatch() else toast("No hay notas de Jnotes para importar")
            return
        }
        // Lo que manda ImportActivity (desde otra app); VIEW y SEND directos quedan por compatibilidad.
        val forwarded = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_IMPORT, Uri::class.java)
        val uris = when {
            !forwarded.isNullOrEmpty() -> forwarded.toList()
            intent.action == Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            intent.action == Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            else -> emptyList()
        }
        // Que no se vuelva a importar si la pantalla se rearma con el mismo intent.
        if (!forwarded.isNullOrEmpty()) intent.removeExtra(EXTRA_IMPORT)
        if (uris.isNotEmpty()) importAll(uris)
    }

    private fun importAll(uris: List<Uri>) {
        hint("Importando…")
        val target = targetFolder()
        store.io.execute {
            val messages = uris.map { uri ->
                val name = displayName(uri)
                runCatching {
                    val title = name.substringBeforeLast('.')
                    if (Exporter.isBundle(name) { contentResolver.openInputStream(uri) }) {
                        val n = contentResolver.openInputStream(uri)?.use { Exporter.importBundle(store, it) } ?: error("no se pudo leer el archivo")
                        store.library.move(n.id, target)
                        "«${n.title}»: nota de Tinta, ${n.strokes.size} trazos"
                    } else if (isPdf(uri, name)) {
                        val n = Imports.pdf(contentResolver, uri, store, title)
                        finishImport(n, target)
                        "«${n.title}»: ${n.images.size} páginas para escribir encima"
                    } else {
                        val id = store.newId()
                        // En una nota de PDF, el PDF queda en la carpeta de medios (ver Imports.ORIGINAL).
                        val pdf = File(store.mediaDir(id), Imports.ORIGINAL)
                        val r = contentResolver.openInputStream(uri)?.use {
                            JnotesImporter.import(it, id, title, resources.displayMetrics.density, store.mediaDir(id), pdf)
                        } ?: error("no se pudo leer el archivo")
                        // Las páginas van debajo de lo escrito.
                        if (r.pdfPages.isNotEmpty()) r.note.images.addAll(0, Imports.pdfPages(pdf, r.pdfPages, store.mediaDir(id)))
                        val n = r.note
                        finishImport(n, target)
                        buildString {
                            append("«${n.title}»: ${n.strokes.size} trazos")
                            if (n.images.isNotEmpty()) append(", ${n.images.size} imágenes")
                            if (n.texts.isNotEmpty()) append(", ${n.texts.size} textos")
                            if (r.failedStrokes > 0) append(" (${r.failedStrokes} trazos vacíos o dañados, omitidos)")
                        }
                    }
                }.getOrElse { "$name: ${it.message}" }
            }
            runOnUiThread {
                toast(messages.joinToString("\n"), long = true)
                refresh()
            }
        }
    }

    /**
     * Todas las notas de Jnotes que se dejaron por adb en `files/importar-jnotes/` (ver
     * [JnotesBatch]), con un cartel de avance. La pantalla queda encendida mientras dura.
     */
    private fun importJnotesBatch() {
        val text = TextView(this).apply {
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            text = "Preparando…"
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Importando de Jnotes")
            .setView(text)
            .setPositiveButton("Ocultar", null)
            .setCancelable(false)
            .show()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val density = resources.displayMetrics.density
        store.io.execute {
            val summary = runCatching {
                JnotesBatch.run(this, store, density) { i, n, title ->
                    runOnUiThread { if (!isDestroyed) text.text = "Nota $i de $n\n$title" }
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                dialog.dismiss()
                val s = summary.getOrNull()
                toast(
                    if (s == null) "No se pudo importar: ${summary.exceptionOrNull()?.message}"
                    else buildString {
                        append("Jnotes: ${s.imported} notas importadas")
                        if (s.skipped > 0) append(", ${s.skipped} ya estaban")
                        if (s.failed.isNotEmpty()) append("\nCon error: ${s.failed.joinToString()}")
                    },
                    long = true,
                )
                refresh()
            }
        }
    }

    /** Exportar una nota de la lista: se lee del disco y se exporta. */
    private fun export(info: NoteInfo, format: Exporter.Format, saveAs: Boolean) {
        if (format != Exporter.Format.TEXT) hint(getString(R.string.exporting))
        store.io.execute {
            val n = runCatching { store.load(info.id) }.getOrNull()
            runOnUiThread {
                if (n == null) {
                    toast("No se pudo abrir la nota", long = true)
                    return@runOnUiThread
                }
                if (format == Exporter.Format.PDF && n.pages.paged) {
                    val box = Render.bounds(n.strokes, n.images, n.texts, n.widgets)
                    val used = n.pages.used(if (box == null) Float.NaN else n.pages.endOf(box.right, box.bottom))
                    if (used > 1) {
                        Popups.pickPages(
                            this,
                            used,
                            0,
                            PageThumbs.Snapshot(n.strokes.toList(), n.images.toList(), n.texts.toList(), n.widgets.toList(), n.background, n.pages, n.paperColor, store.designFile(n.id)),
                        ) { which ->
                            if (which.isEmpty()) toast("Marcá al menos una hoja") else {
                                Exporter.start(this, store, n, format, which, saveAs = saveAs, saver = exportSaver) { it() }
                            }
                        }
                        return@runOnUiThread
                    }
                }
                Exporter.start(this, store, n, format, saveAs = saveAs, saver = exportSaver) { it() }
            }
        }
    }

    private fun isPdf(uri: Uri, name: String): Boolean {
        if (name.endsWith(".pdf", ignoreCase = true) || contentResolver.getType(uri) == "application/pdf") return true
        // Sin nombre ni tipo confiables: los PDF empiezan con "%PDF".
        val head = ByteArray(4)
        val n = runCatching { contentResolver.openInputStream(uri)?.use { it.read(head) } }.getOrNull() ?: 0
        return n == 4 && String(head, Charsets.ISO_8859_1) == "%PDF"
    }

    private fun finishImport(n: Note, folder: String?) {
        store.write(n.id, store.header(n), n.strokes, n.images, n.texts, n.widgets)
        store.writeThumbnail(n.id, Render.thumbnail(n.strokes, n.images, n.texts, n.widgets, n.background, n.pages, 480, 360, n.paperColor, store.designFile(n.id)))
        store.library.move(n.id, folder)
    }

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "Jnotes"

    // --- Menú de cada nota ---

    private fun showMenu(anchor: View, info: NoteInfo) {
        PopupMenu(this, anchor).apply {
            if (!info.damaged) {
                menu.add(R.string.rename).setOnMenuItemClickListener { rename(info); true }
                menu.add(R.string.open_side).setOnMenuItemClickListener {
                    if (EditorActivity.isOpen(info.id)) toast(getString(R.string.already_open)) else EditorActivity.openBeside(this@MainActivity, info.id)
                    true
                }
                menu.add(R.string.export).setOnMenuItemClickListener {
                    Popups.exportFormats(this@MainActivity, anchor) { f, saveAs -> export(info, f, saveAs) }
                    true
                }
            }
            menu.add(R.string.move_to_folder).setOnMenuItemClickListener { moveToFolder(info); true }
            menu.add(R.string.delete).setOnMenuItemClickListener {
                if (EditorActivity.isOpen(info.id)) {
                    toast(getString(R.string.close_first))
                    return@setOnMenuItemClickListener true
                }
                val name = if (info.damaged) getString(R.string.damaged_note) else info.title
                confirm(getString(R.string.delete_note, name), getString(R.string.delete)) {
                    NoteCache.drop(info.id)
                    store.io.execute {
                        store.delete(info.id)
                        refresh()
                    }
                }
                true
            }
            show()
        }
    }

    private fun rename(info: NoteInfo) {
        if (EditorActivity.isOpen(info.id)) {
            toast(getString(R.string.close_first))
            return
        }
        askText(getString(R.string.rename), info.title) { title ->
            NoteCache.drop(info.id)
            store.io.execute {
                runCatching {
                    val note = store.load(info.id)
                    note.title = title
                    store.write(note.id, store.header(note), note.strokes, note.images, note.texts, note.widgets, note.preservedWidgets)
                }
                refresh()
            }
        }
    }

    // --- Lista ---

    /** Primero las carpetas de este nivel (como en un explorador de archivos) y después las notas. */
    private inner class NotesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var folders: List<Library.Folder> = emptyList()
        private var items: List<NoteInfo> = emptyList()

        var columns = 2

        /** Columnas que faltan para completar la fila de las carpetas (0: no hace falta hueco). */
        val gapSpan get() = if (folders.isEmpty() || items.isEmpty()) 0 else (columns - folders.size % columns) % columns
        private val gaps get() = if (gapSpan > 0) 1 else 0

        fun isGap(position: Int) = gaps == 1 && position == folders.size

        /** Qué es cada fila (para reconocerla entre una lista y la otra) y lo que muestra. */
        private var keys: List<String> = emptyList()
        private var looks: List<String> = emptyList()

        /**
         * Muestra estas carpetas y notas. Sólo se tocan las filas que cambiaron: al volver de una
         * nota sube ella sola, y al mover o borrar una, las demás se acomodan animadas.
         */
        fun submit(cards: List<Library.Folder>, notes: List<NoteInfo>) {
            val oldKeys = keys
            val oldLooks = looks
            folders = cards
            items = notes
            val newKeys = ArrayList<String>(itemCount)
            val newLooks = ArrayList<String>(itemCount)
            for (f in cards) {
                newKeys.add("c" + f.id)
                newLooks.add(f.name + "\u0000" + folderMeta(f))
            }
            if (gaps == 1) {
                newKeys.add("hueco")
                newLooks.add("hueco$gapSpan")
            }
            for (n in notes) {
                newKeys.add("n" + n.id)
                newLooks.add(noteTitle(n) + "\u0000" + noteMeta(n) + "\u0000" + n.modified)
            }
            keys = newKeys
            looks = newLooks
            if (oldKeys.isEmpty()) {
                @Suppress("NotifyDataSetChanged") // la primera vez: aparece toda junta, sin animar
                notifyDataSetChanged()
                return
            }
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = oldKeys.size
                override fun getNewListSize() = newKeys.size
                override fun areItemsTheSame(o: Int, n: Int) = oldKeys[o] == newKeys[n]
                override fun areContentsTheSame(o: Int, n: Int) = oldLooks[o] == newLooks[n]
            }).dispatchUpdatesTo(this)
        }

        private fun folderMeta(f: Library.Folder): String {
            val lib = store.library
            val inside = lib.subtree(f.id)
            val n = notes.count { it.folder in inside }
            val subs = lib.children(f.id).size
            return listOfNotNull(
                if (n == 1) "1 nota" else "$n notas",
                if (subs == 0) null else if (subs == 1) "1 carpeta" else "$subs carpetas",
                // Al buscar, dónde está.
                if (query.isNotEmpty()) lib.parentOf(f.id)?.let(::pathName) else null,
            ).joinToString(" · ")
        }

        private fun noteTitle(info: NoteInfo) = if (info.damaged) getString(R.string.damaged_note) else info.title

        private fun noteMeta(info: NoteInfo): String {
            val ago = DateUtils.getRelativeTimeSpanString(info.modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            val where = if (folder == null) pathName(info.folder) else null
            return when {
                info.damaged -> getString(R.string.damaged_note_meta)
                else -> snippets[info.id] ?: listOfNotNull(ago, "${info.strokeCount} trazos", where).joinToString(" · ")
            }
        }

        override fun getItemCount() = folders.size + gaps + items.size

        override fun getItemViewType(position: Int) = when {
            position < folders.size -> FOLDER
            isGap(position) -> GAP
            else -> NOTE
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                FOLDER -> FolderHolder(inflater.inflate(R.layout.item_folder, parent, false))
                GAP -> object : RecyclerView.ViewHolder(View(parent.context).apply { layoutParams = RecyclerView.LayoutParams(1, 1) }) {}
                else -> Holder(inflater.inflate(R.layout.item_note, parent, false))
            }
        }

        /**
         * Con un color propio para la lista, la tarjeta toma ese color: el relieve combina con lo de
         * atrás. Sus textos (no la miniatura) pasan a los que se leen sobre él.
         */
        private fun paintCard(view: View) {
            val c = prefs.listColor ?: return
            view.backgroundTintList = android.content.res.ColorStateList.valueOf(c)
            view.findViewById<TextView>(R.id.title)?.setTextColor(Chrome.ink(c))
            view.findViewById<TextView>(R.id.meta)?.setTextColor(Chrome.muted(c))
            view.findViewById<View>(R.id.more)?.let { Chrome.contrast(it, c) }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is FolderHolder -> holder.bind(folders[position])
                is Holder -> holder.bind(items[position - folders.size - gaps])
            }
        }

        inner class FolderHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val title: TextView = view.findViewById(R.id.title)
            private val meta: TextView = view.findViewById(R.id.meta)
            private val more: View = view.findViewById(R.id.more)

            init {
                paintCard(view)
            }

            fun bind(f: Library.Folder) {
                val face = Fonts.typeface(prefs.font)
                Fonts.bold(title, prefs.font)
                meta.typeface = face
                title.text = f.name
                meta.text = folderMeta(f)
                itemView.setOnClickListener { open(f.id) }
                itemView.setOnLongClickListener {
                    drag.start(itemView, FolderDrag.Item.Folder(f.id), 0.9f) { folderMenu(more, f) }
                    true
                }
                more.setOnClickListener { folderMenu(it, f) }
                drag.target(itemView, f.id)
                itemView.alpha = 1f
            }
        }

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            private val thumb: ImageView = view.findViewById(R.id.thumb)
            private val title: TextView = view.findViewById(R.id.title)
            private val meta: TextView = view.findViewById(R.id.meta)
            private val more: View = view.findViewById(R.id.more)

            // La miniatura se recorta sola (bg_thumb): la tarjeta no, para que se vea su sombra.
            init {
                paintCard(view)
            }

            fun bind(info: NoteInfo) {
                val face = Fonts.typeface(prefs.font)
                Fonts.bold(title, prefs.font)
                meta.typeface = face
                title.text = noteTitle(info)
                meta.text = noteMeta(info)
                itemView.setOnClickListener { openNote(info.id) }
                // Mantener apretada la levanta para llevarla a una carpeta; sin moverla, el menú.
                itemView.setOnLongClickListener {
                    drag.start(itemView, FolderDrag.Item.Note(info.id), 0.55f) { showMenu(more, info) }
                    true
                }
                itemView.alpha = 1f
                more.setOnClickListener { showMenu(it, info) }

                val key = "${info.id}@${info.modified}"
                // Si es la misma nota con otra versión (recién editada), la miniatura vieja queda
                // hasta que llega la nueva: no se ve el papel vacío un instante.
                val sameNote = (thumb.tag as? String)?.substringBefore('@') == info.id
                thumb.tag = key
                thumb.animate().cancel()
                thumb.alpha = 1f
                val cached = thumbs.get(key)
                if (cached != null) {
                    thumb.setImageBitmap(cached)
                    return
                }
                val keep = sameNote && thumb.drawable != null
                if (!keep) thumb.setImageDrawable(null)
                val file = store.thumbnail(info.id)
                thumbLoader.execute {
                    // Directo a la GPU, en este hilo: así no se sube al desplazar la lista.
                    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.HARDWARE })
                        ?: return@execute
                    thumbs.put(key, bitmap)
                    thumb.post {
                        if (thumb.tag != key) return@post
                        thumb.setImageBitmap(bitmap)
                        if (!keep) {
                            thumb.alpha = 0f
                            thumb.animate().alpha(1f).setDuration(THUMB_FADE_MS).start()
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** Archivos para importar que manda [ImportActivity]. */
        const val EXTRA_IMPORT = "importar"

        private const val FOLDER = 0
        private const val NOTE = 1
        private const val GAP = 2
        private const val NO_FOLDER = "-"
        private const val SEARCH_DELAY_MS = 300L

        /** Lo que tarda en aparecer una miniatura que no estaba en memoria. */
        private const val THUMB_FADE_MS = 150L
        private const val REFILTER_MS = 400L

        /** Lado más largo de la foto guardada: alcanza para la lista en la Tab P12 sin una foto enorme. */
        private const val WALL_MAX = 2048
    }
}
