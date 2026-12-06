package com.better.heybox.liquidglass

import android.content.Context
import com.example.liquidglass.LiquidGlassTabBar

internal class ThemeAwareGlassTabBar(context: Context) :
    LiquidGlassTabBar(context, null, 0) {

    @Volatile
    private var mForcedOverLight: Boolean? = null

    @Volatile
    private var mAppliedOverLight: Boolean? = null

    fun setFollowAppDark(enabled: Boolean, dark: Boolean) {
        if (!enabled) {
            mForcedOverLight = null
            mAppliedOverLight = null
            return
        }
        val target = !dark
        mForcedOverLight = target
        if (mAppliedOverLight == target) return
        mAppliedOverLight = target
        onAppearanceChanged(target)
    }

    override fun onAppearanceChanged(isOverLight: Boolean) {
        super.onAppearanceChanged(mForcedOverLight ?: isOverLight)
    }
}
