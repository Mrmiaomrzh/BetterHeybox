package com.better.heybox.yuki

import com.better.heybox.App
import com.better.heybox.BuildFlags
import com.better.heybox.HeyboxPrefs
import com.better.heybox.MainModule
import com.better.heybox.ModuleResourceCleanup
import com.highcapable.yukihookapi.annotation.xposed.YukiHookLibXposedEntry
import com.highcapable.yukihookapi.hook.factory.configure
import com.highcapable.yukihookapi.hook.factory.encase
import com.highcapable.yukihookapi.hook.log.YLog
import com.highcapable.yukihookapi.hook.xposed.YukiHookXposedModule
import com.highcapable.yukihookapi.hook.xposed.reload.lifecycle.registerModuleLifecycle

@YukiHookLibXposedEntry(
    minApiVersion = 102,
    targetApiVersion = 102,
    staticScope = true,
    hotReload = YukiHookLibXposedEntry.HotReload.MANUAL,
    scope = [MainModule.TARGET_PKG]
)
object HookEntry : YukiHookXposedModule {

    override fun onInit() {
        val verboseLog = BuildFlags.DEBUG && runCatching {
            HeyboxPrefs.getBoolean(App.KEY_VERBOSE_LOG, false)
        }.getOrDefault(false)
        configure {
            debug = verboseLog
            logging {
                level = if (verboseLog) YLog.Level.DEBUG else YLog.Level.INFO
            }
        }
        registerModuleLifecycle {
            onDispose { ModuleResourceCleanup.releaseAll() }
        }
    }

    override fun onHook() = encase {
        loadApp(MainModule.TARGET_PKG) {
            MainModule.attach(this)
        }
    }
}
