package com.octavio.tinta

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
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

/**
 * Dos notas una al lado de la otra dentro de la misma ventana de Tinta (activity embedding): la
 * nota que se abre «al lado» ocupa la otra mitad de la app, sin abrir otra ventana del sistema ni
 * otra Tinta en Recientes. En una tablet apaisada van de costado; parada, una arriba de la otra.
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
        val sideways = attributes(SplitAttributes.LayoutDirection.LOCALE)
        val stacked = attributes(SplitAttributes.LayoutDirection.TOP_TO_BOTTOM)
        val expanded = SplitAttributes.Builder().setSplitType(SplitAttributes.SplitType.SPLIT_TYPE_EXPAND).build()
        val rule = SplitPairRule.Builder(
            setOf(
                // Desde una nota, otra al lado.
                SplitPairFilter(editor, editor, ACTION),
                // Desde la lista («Abrir al lado»): la lista a un costado y la nota al otro.
                SplitPairFilter(list, editor, ACTION),
            ),
        )
            .setDefaultSplitAttributes(sideways)
            // Parada, la P12 es más alta que 1,4 veces su ancho: sin esto no se dividiría.
            .setMaxAspectRatioInPortrait(EmbeddingAspectRatio.ALWAYS_ALLOW)
            .setMaxAspectRatioInLandscape(EmbeddingAspectRatio.ALWAYS_ALLOW)
            // Cerrar una mitad deja la otra en toda la ventana.
            .setFinishPrimaryWithSecondary(SplitRule.FinishBehavior.NEVER)
            .setFinishSecondaryWithPrimary(SplitRule.FinishBehavior.NEVER)
            .setClearTop(false)
            .build()
        RuleController.getInstance(context).setRules(setOf(rule))
        // Parada, una arriba de la otra (de costado quedarían dos tiras de 430 dp), como la pantalla
        // dividida de Android.
        if (WindowSdkExtensions.getInstance().extensionVersion >= 2) {
            SplitController.getInstance(context).setSplitAttributesCalculator { params ->
                val bounds = params.parentWindowMetrics.bounds
                when {
                    !params.areDefaultConstraintsSatisfied -> expanded
                    bounds.height() > bounds.width() -> stacked
                    else -> sideways
                }
            }
        }
    }

    /** Mitades iguales; la división se puede arrastrar donde el sistema lo permite. */
    @SuppressLint("RequiresWindowSdk") // ver sameSide
    private fun attributes(direction: SplitAttributes.LayoutDirection): SplitAttributes {
        val builder = SplitAttributes.Builder()
            .setSplitType(SplitAttributes.SplitType.SPLIT_TYPE_EQUAL)
            .setLayoutDirection(direction)
        if (WindowSdkExtensions.getInstance().extensionVersion >= 6) {
            val divider = DividerAttributes.DraggableDividerAttributes.Builder().setColor(DIVIDER_COLOR)
            // Llevarla hasta el borde deja una sola nota (la otra se suma a sus pestañas).
            if (WindowSdkExtensions.getInstance().extensionVersion >= 7) divider.setDraggingToFullscreenAllowed(true)
            builder.setDividerAttributes(divider.build())
        }
        return builder.build()
    }

    private const val TAG = "Tinta"
    private const val DIVIDER_COLOR = 0xFF8C96A6.toInt()
}
