package com.alphaassets.wfa

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.MotionDurationScale

/** How fast things move in the app: as the phone says. On a phone with its animations off nothing moves, unless the person let it move here. */
class Pace : MotionDurationScale {
    private var phone by mutableFloatStateOf(1f)
    /** The person wants the app to move although the phone doesn't. */
    var anyway by mutableStateOf(false)
    /** The phone's animations are off. */
    val still: Boolean get() = phone == 0f
    override val scaleFactor: Float get() = if (still && anyway) 1f else phone

    /** Asked again whenever the app comes back, since this is changed in the phone's settings. */
    fun ask(context: Context) { phone = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
}

val LocalPace = staticCompositionLocalOf { Pace() }
