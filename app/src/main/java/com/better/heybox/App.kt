package com.better.heybox

import android.app.Application
import android.content.Context
import android.os.Process
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

class App : Application(), XposedServiceHelper.OnServiceListener {

    override fun onCreate() {
        super.onCreate()
        sApp = this
        LogRecorder.setContext(this)
        Checkpoint.mark("模块进程启动 (pid=%d)", Process.myPid())
        Logs.i(TAG, "App.onCreate: pid=" + Process.myPid())

        SessionGuard.onProcessStart(this)

        XposedServiceHelper.registerListener(this)
        Logs.i(TAG, "已注册 XposedService 监听器")
    }

    override fun onServiceBind(service: XposedService) {
        sService = service
        Checkpoint.mark("XposedService 已绑定: %s", describe(service))
        LogRecorder.recordEvent("XposedService 已绑定: " + describe(service))
        Logs.i(TAG, "XposedService 已绑定: service=" + describe(service))
    }

    override fun onServiceDied(service: XposedService) {
        Checkpoint.mark("XposedService 断开: %s", describe(service))
        Logs.w(TAG, "XposedService 已断开: service=" + describe(service) + ", current=" + describe(sService))
        sService = null
    }

    companion object {

        private const val TAG = "BetterHeybox"

    const val PREFS_GROUP = "betterheybox"
    const val KEY_OPEN_SCREEN = "open_screen"
    const val KEY_FEED_AD = "feed_ad"
    const val KEY_BUBBLE_AD = "bubble_ad"
    const val KEY_CORNER_AD = "corner_ad"
    const val KEY_PROMOTE_AD = "promote_ad"
    const val KEY_BLOCK_BOTTOM_TAB_UPDATE = "block_bottom_tab_update"
    const val KEY_HIDE_TAB_HOME = "hide_tab_home"
    const val KEY_HIDE_TAB_HOT = "hide_tab_hot"
    const val KEY_HIDE_TAB_GAME = "hide_tab_game"
    const val KEY_HIDE_ADD = "hide_add"
    const val KEY_COPY_POST = "copy_post"
    const val KEY_CUSTOM_TEXT_SELECT = "custom_text_select"
    const val KEY_COMMENT_FREE_COPY = "comment_free_copy"
    const val KEY_COMMENT_REPLY_PANEL = "comment_reply_panel"
    const val KEY_COMMENT_BATCH_IMAGES = "comment_batch_images"
    const val KEY_POST_BATCH_IMAGES = "post_batch_images"
    const val KEY_VIEWER_BATCH_IMAGES = "viewer_batch_images"
    const val KEY_POST_IMAGE_SAVE_BUTTON = "post_image_save_button"
    const val KEY_SEARCH_HIDE_BANNER = "search_hide_banner"
    const val KEY_SEARCH_HIDE_DISCOVER = "search_hide_discover"
    const val KEY_SEARCH_HIDE_HOT_RANK = "search_hide_hot_rank"
    const val KEY_GAME_LIB_HIDE_BANNER = "game_lib_hide_banner"
    const val KEY_GAME_LIB_HIDE_MENU = "game_lib_hide_menu"
    const val KEY_GAME_LIB_HIDE_SECTIONS = "game_lib_hide_sections"
    const val KEY_GAME_LIB_HIDE_TYPES = "game_lib_hide_types"
    const val KEY_GAME_LIB_HIDE_ENTRIES = "game_lib_hide_entries"
    const val KEY_GAME_LIB_HIDE_SECTION_NAMES = "game_lib_hide_section_names"
    const val KEY_ME_HIDE_TASK = "me_hide_task"
    const val KEY_ME_HIDE_MINIPROGRAM = "me_hide_miniprogram"
    const val KEY_ME_HIDE_MALL = "me_hide_mall"
    const val KEY_ME_HIDE_GAME_CARD = "me_hide_game_card"
    const val KEY_ME_HIDE_BIND = "me_hide_bind"
    const val KEY_ME_HIDE_WISHLIST = "me_hide_wishlist"
    const val KEY_ME_HIDE_STATS = "me_hide_stats"
    const val KEY_ME_HIDE_HEAD = "me_hide_head"
    const val KEY_ARCHIVE_BUTTON = "archive_button"
    const val KEY_ARCHIVE_AUTO = "archive_auto"
    const val KEY_ARCHIVE_MAX_MB = "archive_max_mb"
    const val KEY_BLOCK_UPDATE = "block_update"
    const val KEY_SYSTEM_SHARE = "system_share"
    const val KEY_DAILY_TASK_ENABLED = "daily_task_enabled"
    const val KEY_DAILY_TASK_PICTURE = "daily_task_picture"
    const val KEY_DAILY_TASK_NORMAL = "daily_task_normal"
    const val KEY_DAILY_TASK_CHANNEL = "daily_task_channel"
    const val KEY_DAILY_TASK_DONE_DATE = "daily_task_done_date"
    const val KEY_DAILY_TASK_RESET = "daily_task_reset"
    const val KEY_SHARE_CHANNEL = "daily_task_channel_type"
    const val KEY_DAILY_TASK_BACK_HOME = "daily_task_back_home"

    const val KEY_MY_TASK_ENABLED = "my_task_enabled"

    const val KEY_MY_TASK_AUTO_POST = "my_task_auto_post"

    const val KEY_MY_TASK_AUTO_WARNED = "my_task_auto_warned"

    const val KEY_MY_TASK_TEXT = "my_task_text"

    const val KEY_MY_TASK_KEYWORDS = "my_task_keywords"

    const val KEY_MY_TASK_URGENT_ONLY = "my_task_urgent_only"

    const val KEY_MY_TASK_DELETE_AFTER = "my_task_delete_after"

    const val KEY_MY_TASK_CLAIM = "my_task_claim"

    const val KEY_MY_TASK_MAX_PER_DAY = "my_task_max_per_day"

    const val KEY_MY_TASK_DONE = "my_task_done"

    const val KEY_SCAN_SHORTCUT = "scan_shortcut"
    const val KEY_FAKE_NOTIFICATION = "fake_notification"
    const val KEY_VIDEO_DOWNLOAD = "video_download"
    const val KEY_VIDEO_DIR = "video_download_dir"
    const val KEY_VIDEO_TO_MP4 = "video_download_to_mp4"

    const val KEY_SCREENSHOT_ENABLED = "screenshot_enabled"

    const val KEY_SCREENSHOT_HIDE_TAGS = "screenshot_hide_tags"

    const val KEY_SCREENSHOT_HIDE_TIMESTAMPS = "screenshot_hide_timestamps"

    const val KEY_SCREENSHOT_HIDE_ACTIONS = "screenshot_hide_actions"

    const val KEY_SCREENSHOT_ADD_WATERMARK = "screenshot_add_watermark"

    const val KEY_SCREENSHOT_HIDE_IRRELEVANT = "screenshot_hide_irrelevant"

    const val KEY_SCREENSHOT_HIDE_CLOSE = "screenshot_hide_close"

    const val KEY_SCREENSHOT_HIDE_FOLLOW = "screenshot_hide_follow"

    const val KEY_SCREENSHOT_HIDE_LIKE_COUNT = "screenshot_hide_like_count"

    const val KEY_SCREENSHOT_HIDE_CUSTOM = "screenshot_hide_custom"

    const val KEY_SCREENSHOT_HIDE_IMAGE_COUNT = "screenshot_hide_image_count"

    const val KEY_PURIFY_SHARE_LINK = "purify_share_link"
    const val KEY_BROWSER_REDIRECT = "browser_redirect"
    const val KEY_BROWSER_REDIRECT_KNOWN = "browser_redirect_known_hosts"
    const val KEY_BROWSER_REDIRECT_FORCE = "browser_redirect_force_domains"
    const val KEY_BROWSER_REDIRECT_BLOCK = "browser_redirect_block_domains"
    const val KEY_BROWSER_TARGET = "browser_redirect_package"
    const val KEY_WEB_LOG = "web_log"
    const val KEY_WEB_LOG_DATA = "web_log_data"
    const val KEY_LOG = "log"
    const val KEY_WEBVIEW_DEVTOOLS = "webview_devtools"
    const val KEY_LIQUID_GLASS = "liquid_glass"
    const val KEY_GLASS_IMMERSIVE = "glass_immersive"
    const val KEY_GLASS_ADAPTIVE = "glass_adaptive"
    const val KEY_GLASS_DARK_COLOR = "glass_dark_color"
    const val KEY_GLASS_DARK_ALPHA = "glass_dark_alpha"
    const val KEY_GLASS_LIGHT_COLOR = "glass_light_color"
    const val KEY_GLASS_LIGHT_ALPHA = "glass_light_alpha"
    const val KEY_GLASS_BAR_HEIGHT = "glass_bar_height"
    const val KEY_GLASS_BAR_OFFSET = "glass_bar_offset"
    const val KEY_GLASS_SIDE_MARGIN = "glass_side_margin"
    const val KEY_GLASS_FIT_TABS = "glass_fit_tabs"
    const val KEY_GLASS_BAR_WIDTH_MODE = "glass_bar_width_mode"
    const val KEY_GLASS_BAR_WIDTH_PCT = "glass_bar_width_pct"
    const val KEY_GLASS_TAB_WIDTH_PCT = "glass_tab_width_pct"
    const val KEY_GLASS_BAR_LAYOUT = "glass_bar_layout"

    const val KEY_GLASS_SEARCH_IN_BAR = "glass_search_in_bar"

    const val KEY_GLASS_PROVIDER = "glass_provider"
    const val KEY_MIUIX_BOTTOM_BAR = "miuix_bottom_bar"
    const val KEY_SINGLE_COLUMN_FEED = "single_column_feed"
    const val KEY_POST_MIN_LEVEL = "post_min_level"
    const val KEY_POST_MIN_LIKE = "post_min_like"
    const val KEY_POST_MIN_COMMENT = "post_min_comment"
    const val KEY_POST_MIN_FAVOUR = "post_min_favour"
    const val KEY_TIME_FORMAT = "time_format"
    const val KEY_TIME_PATTERN = "time_pattern"
    const val KEY_GLASS_TAB_SELECT_COLOR = "glass_tab_select_color"
    const val KEY_GLASS_TAB_SELECT_ALPHA = "glass_tab_select_alpha"
    const val KEY_GLASS_TAB_ORDER = "glass_tab_order"
    const val KEY_POST_FILTER_SKIP_SEARCH = "post_filter_skip_search"
    const val KEY_POST_FILTER_SKIP_FOLLOW = "post_filter_skip_follow"
    const val KEY_POST_FILTER_FOLLOW_BLOCK = "post_filter_follow_block"
    const val KEY_POST_FILTER_HOME_FOLLOW_BLOCK = "post_filter_home_follow_block"
    const val KEY_IMAGE_AUTO_ORIGINAL = "image_auto_original"
    const val KEY_IMAGE_CACHE_DIR = "image_cache_dir"
    const val KEY_COMMENT_AUTO_EXPAND = "comment_auto_expand"
    const val KEY_SCREENSHOT_SHARE_NO_SAVE = "screenshot_share_no_save"
    const val KEY_SCREENSHOT_SPLIT_PAGES = "screenshot_split_pages"
    const val KEY_SCREENSHOT_WATERMARK_TEXT = "screenshot_watermark_text"
    const val KEY_SCREENSHOT_WATERMARK_LEFT = "screenshot_watermark_left"
    const val KEY_SCREENSHOT_QRCODE = "screenshot_qrcode"
    const val KEY_SHARE_CARD_DECOR = "share_card_decor"
    const val KEY_SHARE_CARD_WATERMARK = "share_card_watermark"
    const val KEY_SHARE_CARD_WATERMARK_TEXT = "share_card_watermark_text"
    const val KEY_SHARE_CARD_QR_TITLE = "share_card_qr_title"
    const val KEY_SHARE_CARD_QR_DESC = "share_card_qr_desc"
    const val KEY_SHARE_CARD_HIDE_LEVEL = "share_card_hide_level"
    const val KEY_SHARE_CARD_HIDE_TIME = "share_card_hide_time"
    const val KEY_SHARE_CARD_HIDE_LIKE = "share_card_hide_like"
    const val KEY_SHARE_CARD_HIDE_BADGE = "share_card_hide_badge"
    const val KEY_SHARE_CARD_HIDE_AVATAR_FRAME = "share_card_hide_avatar_frame"
    const val KEY_SHARE_CARD_SUB_MAIN_ONLY = "share_card_sub_main_only"
    const val KEY_IMAGE_SHARE_NO_SAVE = "image_share_no_save"
    const val KEY_EXPRESSION_EXPORT = "expression_export"

    const val KEY_POST_NO_LEVEL = "post_filter_no_level"
    const val KEY_POST_KEYWORDS = "post_filter_keywords"

    const val KEY_POST_TAGS = "post_filter_tags"

    const val KEY_POST_AI_ENABLED = "post_filter_ai_enabled"
    const val KEY_BLOCK_VIDEO_POST = "block_video_post"
    const val KEY_HOST_HIDE_CY = "host_hide_cy"
    const val KEY_BLOCK_CY_COMMENT = "block_cy_comment"
    const val KEY_COMMENT_KEYWORDS = "comment_filter_keywords"
    const val KEY_BLOCK_GAME_RELAY = "block_game_relay_comment"
    const val KEY_RELAY_IGNORE_EMOJI = "relay_ignore_emoji"

    const val KEY_CY_KEEP_FIRST = "cy_keep_first"

    const val KEY_FEED_REFRESH_UNDO = "feed_refresh_undo"

    const val KEY_FEED_KEEP_PREVIOUS = "feed_keep_previous"

    const val KEY_FLOW_DIAGNOSE = "flow_diagnose"
    const val KEY_VERBOSE_LOG = "verbose_log"

    const val KEY_POST_DETAIL_CLEAN = "post_detail_clean"

    const val KEY_POST_DETAIL_TOPIC_NO_CLICK = "post_detail_topic_no_click"

    const val KEY_POST_DETAIL_TOPIC_HIDE = "post_detail_topic_hide"

    const val KEY_POST_DETAIL_HIDE_IDS = "post_detail_hide_ids"

    const val KEY_FAKE_USAGE_ACCESS = "fake_usage_access"

    const val KEY_FAKE_USAGE_EMPTY_DATA = "fake_usage_empty_data"

    const val KEY_FAVOUR_AUTO_CLEAN = "favour_auto_clean"
    const val KEY_HIDE_MSG_DOT = "hide_msg_dot"
    const val KEY_HIDE_MSG_BADGE = "hide_msg_badge"
    const val KEY_MSG_BADGE_ENTRIES = "msg_badge_entries"
    const val KEY_MSG_FULL_HIDE_ENTRIES = "msg_full_hide_entries"
    const val KEY_AI_PROVIDER = "ai_provider"
    const val KEY_AI_BASE_URL = "ai_base_url"
    const val KEY_AI_MODEL = "ai_model"
    const val KEY_AI_TOKEN = "ai_token"
    const val KEY_AI_PROMPT = "ai_prompt"
    const val KEY_AI_MAX_TOKENS = "ai_max_tokens"
    const val KEY_GLASS_DARK_PRESET = "glass_dark_preset"
    const val KEY_GLASS_LIGHT_PRESET = "glass_light_preset"
    const val KEY_WEBVIEW_ENTRY_URL = "webview_entry_url"
    const val KEY_DISCLAIMER_ACCEPTED = "disclaimer_accepted"
    const val KEY_MODULE_VERSION_FLOOR = "module_version_floor"
    const val KEY_DEBUG_NO_DOWNGRADE = "debug_no_downgrade"
    const val KEY_TARGET_HINT_VISIBLE = "target_hint_visible"
    const val KEY_TRACKER_BLOCK_LOGS = "tracker_block_logs"
    const val KEY_TRACKER_BLOCK_RISK = "tracker_block_risk"
    const val KEY_WATCH_ENABLED = "watch_enabled"
    const val KEY_WATCH_USERS = "watch_users"
    const val KEY_WATCH_KEYWORDS = "watch_keywords"
    const val KEY_WATCH_BANNER = "watch_banner"
    const val KEY_WATCH_NOTIFY = "watch_notify"
    const val KEY_WATCH_INTERVAL_MIN = "watch_interval_min"
    const val KEY_WATCH_WINDOW_DAYS = "watch_window_days"
    const val KEY_WATCH_WINDOW_MIN = "watch_window_min"
    const val KEY_WATCH_TOPICS = "watch_topics"
    const val KEY_WATCH_RECENT_TOPICS = "watch_recent_topics"
    const val KEY_WATCH_TITLE_ONLY = "watch_title_only"
    const val KEY_WATCH_STREAM_FETCH = "watch_stream_fetch"
    const val KEY_WATCH_PUSH_ENABLED = "watch_push_enabled"
    const val KEY_WATCH_PUSH_DINGTALK = "watch_push_dingtalk"
    const val KEY_WATCH_PUSH_WXPUSHER = "watch_push_wxpusher"
    const val KEY_WATCH_PUSH_ONEBOT = "watch_push_onebot"
    const val KEY_WATCH_PUSH_CUSTOM = "watch_push_custom"
    const val KEY_WATCH_SEEN = "watch_seen"
    const val KEY_WATCH_LAST_CHECK = "watch_last_check"
    const val KEY_WATCH_BASELINED = "watch_baselined"

        @JvmField
        val booleanDefaults: Map<String, Boolean> = mapOf(
            KEY_OPEN_SCREEN to true,
            KEY_FEED_AD to true,
            KEY_BUBBLE_AD to true,
            KEY_CORNER_AD to true,
            KEY_PROMOTE_AD to true,
            KEY_BLOCK_BOTTOM_TAB_UPDATE to false,
            KEY_HIDE_TAB_HOME to false,
            KEY_HIDE_TAB_HOT to false,
            KEY_HIDE_TAB_GAME to false,
            KEY_HIDE_ADD to false,
            KEY_COPY_POST to true,
            KEY_CUSTOM_TEXT_SELECT to false,
            KEY_COMMENT_FREE_COPY to true,
            KEY_COMMENT_REPLY_PANEL to true,
            KEY_COMMENT_BATCH_IMAGES to false,
            KEY_POST_BATCH_IMAGES to false,
            KEY_VIEWER_BATCH_IMAGES to false,
            KEY_POST_IMAGE_SAVE_BUTTON to false,
            KEY_SEARCH_HIDE_BANNER to false,
            KEY_SEARCH_HIDE_DISCOVER to false,
            KEY_SEARCH_HIDE_HOT_RANK to false,
            KEY_GAME_LIB_HIDE_BANNER to false,
            KEY_GAME_LIB_HIDE_MENU to false,
            KEY_GAME_LIB_HIDE_SECTIONS to false,
            KEY_ME_HIDE_TASK to false,
            KEY_ME_HIDE_MINIPROGRAM to false,
            KEY_ME_HIDE_MALL to false,
            KEY_ME_HIDE_GAME_CARD to false,
            KEY_ME_HIDE_BIND to false,
            KEY_ME_HIDE_WISHLIST to false,
            KEY_ME_HIDE_STATS to false,
            KEY_ME_HIDE_HEAD to false,
            KEY_ARCHIVE_BUTTON to false,
            KEY_ARCHIVE_AUTO to false,
            KEY_SYSTEM_SHARE to true,
            KEY_VIDEO_DOWNLOAD to true,
            KEY_VIDEO_TO_MP4 to true,
            KEY_SCREENSHOT_ENABLED to true,
            KEY_SCREENSHOT_HIDE_TAGS to true,
            KEY_SCREENSHOT_HIDE_TIMESTAMPS to false,
            KEY_SCREENSHOT_HIDE_ACTIONS to true,
            KEY_SCREENSHOT_ADD_WATERMARK to false,
            KEY_SCREENSHOT_WATERMARK_LEFT to false,
            KEY_SCREENSHOT_QRCODE to false,
            KEY_SCREENSHOT_SPLIT_PAGES to false,
            KEY_SHARE_CARD_DECOR to false,
            KEY_SHARE_CARD_WATERMARK to false,
            KEY_SHARE_CARD_HIDE_LEVEL to false,
            KEY_SHARE_CARD_HIDE_TIME to false,
            KEY_SHARE_CARD_HIDE_LIKE to false,
            KEY_SHARE_CARD_HIDE_BADGE to false,
            KEY_SHARE_CARD_HIDE_AVATAR_FRAME to false,
            KEY_SHARE_CARD_SUB_MAIN_ONLY to false,
            KEY_SCREENSHOT_HIDE_IRRELEVANT to true,
            KEY_SCREENSHOT_HIDE_CLOSE to true,
            KEY_SCREENSHOT_HIDE_FOLLOW to true,
            KEY_SCREENSHOT_HIDE_LIKE_COUNT to true,
            KEY_SCREENSHOT_HIDE_IMAGE_COUNT to true,
            KEY_PURIFY_SHARE_LINK to true,
            KEY_BROWSER_REDIRECT to false,
            KEY_BROWSER_REDIRECT_KNOWN to false,
            KEY_WEB_LOG to false,
            KEY_BLOCK_UPDATE to false,
            KEY_DAILY_TASK_ENABLED to false,
            KEY_DAILY_TASK_BACK_HOME to true,
            KEY_MY_TASK_ENABLED to false,
            KEY_MY_TASK_AUTO_POST to false,
            KEY_MY_TASK_AUTO_WARNED to false,
            KEY_MY_TASK_URGENT_ONLY to true,
            KEY_MY_TASK_DELETE_AFTER to true,
            KEY_MY_TASK_CLAIM to true,
            KEY_SCAN_SHORTCUT to false,
            KEY_FAKE_NOTIFICATION to false,
            KEY_LOG to false,
            KEY_WEBVIEW_DEVTOOLS to false,
            KEY_LIQUID_GLASS to true,
            KEY_GLASS_IMMERSIVE to true,
            KEY_GLASS_ADAPTIVE to true,
            KEY_GLASS_FIT_TABS to false,
            KEY_GLASS_SEARCH_IN_BAR to false,
            KEY_MIUIX_BOTTOM_BAR to false,
            KEY_SINGLE_COLUMN_FEED to false,
            KEY_POST_AI_ENABLED to false,
            KEY_POST_NO_LEVEL to false,
            KEY_BLOCK_VIDEO_POST to false,
            KEY_HOST_HIDE_CY to true,
            KEY_BLOCK_CY_COMMENT to false,
            KEY_CY_KEEP_FIRST to false,
            KEY_BLOCK_GAME_RELAY to false,
            KEY_RELAY_IGNORE_EMOJI to false,
            KEY_FEED_REFRESH_UNDO to false,
            KEY_FEED_KEEP_PREVIOUS to false,
            KEY_FLOW_DIAGNOSE to false,
            KEY_VERBOSE_LOG to false,
            KEY_POST_DETAIL_CLEAN to false,
            KEY_POST_DETAIL_TOPIC_NO_CLICK to false,
            KEY_POST_DETAIL_TOPIC_HIDE to false,
            KEY_FAKE_USAGE_ACCESS to false,
            KEY_FAKE_USAGE_EMPTY_DATA to false,
            KEY_FAVOUR_AUTO_CLEAN to false,
            KEY_HIDE_MSG_DOT to false,
            KEY_HIDE_MSG_BADGE to false,
            KEY_DISCLAIMER_ACCEPTED to false,
            KEY_TARGET_HINT_VISIBLE to true,
            KEY_DEBUG_NO_DOWNGRADE to false,
            KEY_TRACKER_BLOCK_LOGS to false,
            KEY_TRACKER_BLOCK_RISK to false,
            KEY_WATCH_ENABLED to false,
            KEY_WATCH_BANNER to true,
            KEY_WATCH_NOTIFY to true,
            KEY_WATCH_PUSH_ENABLED to false,
            KEY_WATCH_TITLE_ONLY to false,
            KEY_WATCH_STREAM_FETCH to false,
            KEY_POST_FILTER_SKIP_SEARCH to true,
            KEY_POST_FILTER_SKIP_FOLLOW to true,
            KEY_POST_FILTER_FOLLOW_BLOCK to false,
            KEY_POST_FILTER_HOME_FOLLOW_BLOCK to false,
            KEY_IMAGE_AUTO_ORIGINAL to false,
            KEY_COMMENT_AUTO_EXPAND to false,
            KEY_SCREENSHOT_SHARE_NO_SAVE to true,
            KEY_IMAGE_SHARE_NO_SAVE to true,
            KEY_EXPRESSION_EXPORT to true
        )

        @Volatile private var sService: XposedService? = null

        @Volatile private var sApp: App? = null

        private fun describe(service: XposedService?): String =
            if (service == null) "null"
            else service.javaClass.name + "@" + Integer.toHexString(System.identityHashCode(service))

        @JvmStatic
        fun getService(): XposedService? = sService

        @JvmStatic
        fun getAppContext(): Context? = sApp

        @JvmStatic
        fun resolveAppContext(): Context? {
            return try {
                val activityThread = Class.forName("android.app.ActivityThread")
                val app = activityThread.getMethod("currentApplication").invoke(null)
                app as? Context
            } catch (ignored: Throwable) {
                null
            }
        }

        @JvmStatic
        fun currentProcessName(): String {
            return try {
                val activityThread = Class.forName("android.app.ActivityThread")
                val name = activityThread.getMethod("currentProcessName").invoke(null)
                name?.toString() ?: Process.myPid().toString()
            } catch (ignored: Throwable) {
                Process.myPid().toString()
            }
        }
    }
}
