package ru.evilraider.upreinst.ui

import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable

/**
 * Renders an inline circular progress spinner inside a MaterialButton while an operation runs,
 * updates its label, and restores its original text/icon/enabled state afterwards.
 */
object ButtonProgressHelper {

    data class Snapshot(
        val text: CharSequence,
        val icon: android.graphics.drawable.Drawable?,
        val iconTint: android.content.res.ColorStateList?,
        val iconGravity: Int,
        val iconPadding: Int,
        val iconSize: Int,
        val enabled: Boolean
    )

    fun start(button: MaterialButton, activeLabel: String): Snapshot {
        val snap = Snapshot(
            text = button.text,
            icon = button.icon,
            iconTint = button.iconTint,
            iconGravity = button.iconGravity,
            iconPadding = button.iconPadding,
            iconSize = button.iconSize,
            enabled = button.isEnabled
        )
        val density = button.resources.displayMetrics.density
        val sizePx = (14f * density).toInt().coerceAtLeast(12)
        val trackPx = (2f * density).toInt().coerceAtLeast(2)
        val spec = CircularProgressIndicatorSpec(button.context, null).apply {
            indicatorSize = sizePx
            trackThickness = trackPx
            indicatorColors = intArrayOf(button.currentTextColor)
            trackColor = button.currentTextColor and 0x33FFFFFF
        }
        val drawable = IndeterminateDrawable.createCircularDrawable(button.context, spec)
        button.isEnabled = false
        button.icon = drawable
        button.iconTint = null
        button.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        button.iconPadding = (6f * density).toInt()
        button.iconSize = sizePx
        button.text = activeLabel
        return snap
    }

    fun stop(button: MaterialButton, snap: Snapshot) {
        button.icon = snap.icon
        button.iconTint = snap.iconTint
        button.text = snap.text
        button.iconGravity = snap.iconGravity
        button.iconPadding = snap.iconPadding
        button.iconSize = snap.iconSize
        button.isEnabled = snap.enabled
    }
}
