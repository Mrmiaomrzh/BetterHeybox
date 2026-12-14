package com.better.heybox

import android.content.Context

object HeyboxBuilds {

    data class Build(val versionName: String, val versionCode: Long)

    @JvmField
    val VERIFIED: List<Build> = listOf(
        Build("1.3.400", 1149L),
        Build("1.3.401", 1150L),
        Build("1.3.401", 1151L),
        Build("1.3.402", 1152L),
        Build("1.3.402", 1153L),
        Build("1.3.402", 1154L),
        Build("1.3.402", 1155L),
        Build("1.3.403", 1156L),
        Build("1.3.403", 1157L),
        Build("1.3.404", 1159L),
        Build("1.3.405", 1162L),
        Build("1.3.406", 1163L),
        Build("1.3.406", 1164L)
    )

    @JvmField
    val SINGLE_COLUMN_FEED: List<Build> = listOf(
        Build("1.3.402", 1155L),
        Build("1.3.403", 1156L),
        Build("1.3.403", 1157L),
        Build("1.3.404", 1159L),
        Build("1.3.405", 1162L),
        Build("1.3.406", 1163L),
        Build("1.3.406", 1164L)
    )

    private const val SINGLE_COLUMN_FEED_MIN_VERSION = "1.3.396"
    private const val SINGLE_COLUMN_FEED_MIN_CODE = 1134L

    @JvmField
    val SUPPORTED_VERSIONS: Set<String> = buildSet {
        add("1.3.396")
        add("1.3.397")
        add("1.3.398")
        add("1.3.399")
        VERIFIED.forEach { add(it.versionName) }
    }

    fun isVerified(context: Context?): Boolean = matches(context, VERIFIED)

    fun supportsSingleColumnFeed(context: Context?): Boolean {
        return VersionUtils.isHeyboxBuildAtLeast(
            context, SINGLE_COLUMN_FEED_MIN_VERSION, SINGLE_COLUMN_FEED_MIN_CODE
        ) || matches(context, SINGLE_COLUMN_FEED)
    }

    fun describe(builds: List<Build> = VERIFIED): String {
        val text = StringBuilder()
        var i = 0
        while (i < builds.size) {
            val name = builds[i].versionName
            val codes = ArrayList<Long>()
            while (i < builds.size && builds[i].versionName == name) {
                codes.add(builds[i].versionCode)
                i++
            }
            if (text.isNotEmpty()) {
                text.append("、")
            }
            text.append(name).append(" (").append(codes.joinToString("/")).append(")")
        }
        return text.toString()
    }

    private fun matches(context: Context?, builds: List<Build>): Boolean {
        if (context == null) {
            return false
        }
        return builds.any { VersionUtils.isHeyboxBuild(context, it.versionName, it.versionCode) }
    }
}
