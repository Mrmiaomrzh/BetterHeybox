package com.better.heybox.liquidglass

import android.content.Context
import com.example.liquidglass.LiquidGlassTabBar

internal class ThemeAwareGlassTabBar(context: Context) :
    LiquidGlassTabBar(context, null, 0) {

    @Volatile
    private var mForcedOverLight: Boolean? = null

    fun setFollowAppDark(dark: Boolean) {
        mForcedOverLight = !dark
    }

    override fun onAppearanceChanged(isOverLight: Boolean) {
        super.onAppearanceChanged(mForcedOverLight ?: isOverLight)
    }
}
