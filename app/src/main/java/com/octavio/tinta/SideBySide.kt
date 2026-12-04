package com.octavio.tinta

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.WindowSdkExtensions
import androidx.window.embedding.ActivityEmbeddingController
import androidx.window.embedding.DividerAttributes
import androidx.window.embedding.EmbeddingAspectRatio
import androidx.window.embedding.RuleController
import androidx.window.embedding.SplitAttributes
import androidx.window.embedding.SplitController
import androidx.window.embedding.SplitPairFilter
import androidx.window.embedding.SplitPairRule
import androidx.window.embedding.SplitRule
import androidx.window.embedding.setLaunchingActivityStack
import kotlinx.coroutines.launch

/**
 * Dos notas una al lado de la otra dentro de la misma ventana de Tinta (activity embedding): la
 * nota que se abre «al lado» ocupa la otra mitad de la app, sin abrir otra ventana del sistema ni
 * otra Tinta en Recientes. En una tablet apaisada van de costado; parada, una arriba de la otra.
 * Entre las dos hay una división fina, del color de la barra de arriba, que se arrastra para darle
 * más lugar a una (donde el sistema lo permite: extensiones de ventana 6 o más).
 * Donde el sistema no lo permite, se abre como antes, en la pantalla dividida de Android.
 */
object SideBySide {
    /** La acción del intent de una nota que se abre al lado: sólo esas se ponen en la otra mitad. */
    const val ACTION = "com.octavio.tinta.AL_LADO"

    fun available(context: Context): Boolean =
        SplitController.getInstance(context).splitSupportStatus == SplitController.SplitSupportStatus.SPLIT_AVAILABLE

    /** Prepara el intent: en la misma ventana si se puede; si no, en la otra mitad de la pantalla de Android. */
    fun prepare(context: Context, intent: Intent): Intent = if (available(context)) {
        intent.setAction(ACTION)
    } else {
        intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
    }

    /**
     * Opciones para que lo que se abre desde `activity` vaya a su misma mitad, si está dividida (por
     * ejemplo, una nota que se toca en la lista que está al lado de otra nota). Null: como siempre.
     */
    // Cada llamada que pide una versión de las extensiones de ventana está dentro de su `if`; lint no
    // reconoce esas comprobaciones (RequiresWindowSdk).
    @SuppressLint("RequiresWindowSdk")
    fun sameSide(activity: Activity): Bundle? {
        if (WindowSdkExtensions.getInstance().extensionVersion >= 5) {
            val controller = ActivityEmbeddingController.getInstance(activity)
            if (!controller.isActivityEmbedded(activity)) return null
            val stack = controller.getActivityStack(activity) ?: return null
            return runCatching { ActivityOptions.makeBasic().toBundle().setLaunchingActivityStack(activity, stack) }.getOrNull()
        }
        return null
    }

    /** Las reglas: una vez por proceso, antes de que se abra cualquier pantalla (ver [TintaApp]). */
    @SuppressLint("RequiresWindowSdk") // ver sameSide
    fun install(context: Context) {
        val status = SplitController.getInstance(context).splitSupportStatus
        Log.i(TAG, "Notas al lado dentro de la app: $status, extensiones de ventana ${WindowSdkExtensions.getInstance().extensionVersion}")
        if (status != SplitController.SplitSupportStatus.SPLIT_AVAILABLE) return
        val editor = ComponentName(context, EditorActivity::class.java)
        val list = ComponentName(context, MainActivity::class.java)
        val map = ComponentName(context, MapActivity::class.java)
        val expanded = SplitAttributes.Builder().setSplitType(SplitAttributes.SplitType.SPLIT_TYPE_EXPAND).build()
        // Una regla por cada par, con su nombre: cada uno recuerda dónde quedó la división.
        fun rule(tag: String, filter: SplitPairFilter) = SplitPairRule.Builder(setOf(filter))
            .setTag(tag)
            .setDefaultSplitAttributes(attributes(context, SplitAttributes.LayoutDirection.LOCALE))
            // Parada, la P12 es más alta que 1,4 veces su ancho: sin esto no se dividiría.
            .setMaxAspectRatioInPortrait(EmbeddingAspectRatio.ALWAYS_ALLOW)
            .setMaxAspectRatioInLandscape(EmbeddingAspectRatio.ALWAYS_ALLOW)
            // Cerrar una mitad deja la otra en toda la ventana.
            .setFinishPrimaryWithSecondary(SplitRule.FinishBehavior.NEVER)
            .setFinishSecondaryWithPrimary(SplitRule.FinishBehavior.NEVER)
            .setClearTop(false)
            .build()
        RuleController.getInstance(context).setRules(
            setOf(
                // Desde una nota, otra al lado.
                rule(TAG_NOTES, SplitPairFilter(editor, editor, ACTION)),
                // Desde la lista («Abrir al lado»): la lista a un costado y la nota al otro.
                rule(TAG_LIST, SplitPairFilter(list, editor, ACTION)),
                // Desde el mapa: el mapa a un costado y el nodo al otro.
                rule(TAG_MAP, SplitPairFilter(map, editor, ACTION)),
            ),
        )
        // Parada, una arriba de la otra (de costado quedarían dos tiras de 430 dp), como la pantalla
        // dividida de Android.
        if (WindowSdkExtensions.getInstance().extensionVersion >= 2) {
            // Se arma cada vez: el color de la división sigue al de la barra de arriba. La proporción es
            // la de `defaultSplitAttributes`, que trae la que quedó al arrastrar la división (si se
            // pusiera otra acá, el sistema deshace el arrastre). Recién dividida viene la mitad: ahí
            // va la última que se dejó en ese par.
            SplitController.getInstance(context).setSplitAttributesCalculator { params ->
                val bounds = params.parentWindowMetrics.bounds
                val direction = if (bounds.height() > bounds.width()) SplitAttributes.LayoutDirection.TOP_TO_BOTTOM else SplitAttributes.LayoutDirection.LOCALE
                val dragged = params.defaultSplitAttributes.splitType
                val type = if (dragged == SplitAttributes.SplitType.SPLIT_TYPE_EQUAL) savedType(context, params.splitRuleTag) else dragged
                if (!params.areDefaultConstraintsSatisfied) expanded else attributes(context, direction, type)
            }
        }
    }

    /**
     * Mitades iguales; donde se puede, con una división fina que se arrastra (hasta que una mitad
     * quede en [MIN_RATIO] de la ventana). Llevarla hasta el borde deja una sola nota (versión 7).
     */
    @SuppressLint("RequiresWindowSdk") // ver sameSide
    private fun attributes(
        context: Context,
        direction: SplitAttributes.LayoutDirection,
        type: SplitAttributes.SplitType = SplitAttributes.SplitType.SPLIT_TYPE_EQUAL,
    ): SplitAttributes {
        val builder = SplitAttributes.Builder()
            .setSplitType(type)
            .setLayoutDirection(direction)
        val version = WindowSdkExtensions.getInstance().extensionVersion
        if (version >= 6) {
            val divider = DividerAttributes.DraggableDividerAttributes.Builder()
                .setColor(dividerColor(context))
                .setWidthDp(DIVIDER_DP)
                .setDragRange(DividerAttributes.DragRange.SplitRatioDragRange(MIN_RATIO, 1 - MIN_RATIO))
            if (version >= 7) divider.setDraggingToFullscreenAllowed(true)
            builder.setDividerAttributes(divider.build())
        }
        return builder.build()
    }

    /** El de la barra de arriba de las notas (el elegido, o el de siempre en claro u oscuro). */
    private fun dividerColor(context: Context): Int {
        val prefs = Prefs(context)
        prefs.topBarColor?.let { return it }
        val conf = Configuration(context.resources.configuration)
        val night = if (prefs.dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        conf.uiMode = (conf.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        return context.createConfigurationContext(conf).getColor(R.color.chrome)
    }

    /** La proporción que quedó la última vez en el par `tag` (la de la mitad de la izquierda o de arriba). */
    private fun savedType(context: Context, tag: String?): SplitAttributes.SplitType {
        val ratio = tag?.let { Prefs(context).splitRatio(it) } ?: return SplitAttributes.SplitType.SPLIT_TYPE_EQUAL
        return if (ratio in MIN_RATIO..1 - MIN_RATIO && ratio != 0.5f) SplitAttributes.SplitType.ratio(ratio) else SplitAttributes.SplitType.SPLIT_TYPE_EQUAL
    }

    /**
     * Mientras `activity` está a la vista, si es la mitad principal de una división (la que abrió la
     * otra), guarda dónde quedó la división cada vez que se arrastra, para la próxima vez.
     */
    fun watch(activity: ComponentActivity) {
        if (!available(activity)) return
        val tag = when (activity) {
            is MapActivity -> TAG_MAP
            is MainActivity -> TAG_LIST
            is EditorActivity -> TAG_NOTES
            else -> return
        }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SplitController.getInstance(activity).splitInfoList(activity).collect { list ->
                    val info = list.lastOrNull { it.primaryActivityStack.contains(activity) } ?: return@collect
                    ratioOf(info.splitAttributes.splitType)?.let { Prefs(activity).setSplitRatio(tag, it) }
                }
            }
        }
    }

    /** La proporción de `type` ("ratio:0.3"); la biblioteca no la da de otra forma. Null si no es una. */
    internal fun ratioOf(type: SplitAttributes.SplitType): Float? =
        RATIO.find(type.toString())?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f && it < 1f }

    private val RATIO = Regex("ratio:([0-9.]+)")

    private const val TAG_NOTES = "notas"
    private const val TAG_LIST = "lista"
    private const val TAG_MAP = "mapa"

    private const val TAG = "Tinta"

    /** Ancho de la división, en dp. */
    private const val DIVIDER_DP = 6

    /** Lo más angosta que puede quedar una mitad, como parte de la ventana. */
    private const val MIN_RATIO = 0.25f
}
