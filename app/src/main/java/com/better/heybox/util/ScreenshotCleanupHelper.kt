package com.better.heybox.util

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.ImageView
import android.widget.TextView
import com.better.heybox.App
import com.better.heybox.HeyboxPrefs
import java.util.ArrayDeque
import java.util.ArrayList
import java.util.HashSet
import java.util.Locale
import java.util.WeakHashMap

class ScreenshotCleanupHelper {

    private val hidden = WeakHashMap<View, Int>()

    fun hideInside(root: View?): Int {
        return hideInside(
            root,
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_TAGS, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_TIMESTAMPS, false),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_ACTIONS, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_IRRELEVANT, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_CLOSE, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_FOLLOW, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_LIKE_COUNT, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_IMAGE_COUNT, true),
            HeyboxPrefs.getString(App.KEY_SCREENSHOT_HIDE_CUSTOM, "")
        )
    }

    fun restore() {
        for ((view, visibility) in hidden) {
            try {
                view.visibility = visibility
            } catch (ignored: Throwable) {
            }
        }
        hidden.clear()
    }

    fun hideShareCardExtras(
        root: View?, level: Boolean, time: Boolean, like: Boolean,
        badges: Boolean, avatarFrame: Boolean
    ): Int {
        if (root == null || (!level && !time && !like && !badges && !avatarFrame)) {
            return 0
        }
        var count = 0
        val queue = ArrayDeque<View>()
        val depths = ArrayDeque<Int>()
        queue.add(root)
        depths.add(0)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val current: View = queue.poll() ?: break
            val depth = depths.poll() ?: 0
            if (current !== root && current.visibility != View.GONE) {
                val hit = (level && isLevelBadge(current)) ||
                        (time && isTimeLabel(current)) ||
                        (like && isLikeWidget(current)) ||
                        (badges && isBadge(current)) ||
                        (avatarFrame && isAvatarFrame(current))
                if (hit) {
                    hidden[current] = current.visibility
                    current.visibility = View.GONE
                    count++
                    continue
                }
            }
            if (depth < MAX_DEPTH && current is ViewGroup) {
                val group = current
                val childCount = group.childCount
                for (i in 0 until childCount) {
                    queue.add(group.getChildAt(i))
                    depths.add(depth + 1)
                }
            }
        }
        return count
    }

    private fun isLevelBadge(view: View): Boolean {
        val name = idName(view)
        return name == "bbs_user_level" || name == "bbs_medal" ||
                name == "tv_user_level" || name == "tv_level" ||
                name == "iv_user_level" || name == "tv_level_tag"
    }

    private fun isTimeLabel(view: View): Boolean {
        val name = idName(view)
        if (name == "tv_time" || name == "tv_comment_time" || name == "tv_publish_time") {
            return true
        }
        if (view !is TextView) {
            return false
        }
        val text = textOf(view)
        if (text.isEmpty() || text.length > 24) {
            return false
        }
        if (!text.contains("前") && !text.contains("昨天") && !text.contains("今天") &&
            !text.contains("刚刚") && !text.contains("月")
        ) {
            return false
        }
        return text.contains("·") || text.contains("前") || text.contains("昨天")
    }

    private fun isBadge(view: View): Boolean {
        val name = idName(view)
        if (name == "bbs_medal" || name.contains("medal") ||
            name.startsWith("tv_badge") || name.startsWith("iv_badge")
        ) {
            return true
        }
        if (view !is TextView) {
            return false
        }
        val text = textOf(view)
        return text.isNotEmpty() && text.length <= 4 && BADGE_TEXTS.contains(text)
    }

    private fun isAvatarFrame(view: View): Boolean {
        val name = idName(view)
        if (name.contains("avatar_frame") || name.contains("avartar_frame") ||
            name.contains("head_frame") || name.contains("avatar_decor") ||
            name.contains("avatar_border")
        ) {
            return true
        }
        val parent = view.parent as? ViewGroup ?: return false
        val parentName = idName(parent)
        if (parentName != "bbs_avartar" && parentName != "bbs_avatar") {
            return false
        }
        if (parent.childCount < 2) {
            return false
        }
        var maxArea = 0
        var maxChild: View? = null
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.visibility == View.GONE) {
                continue
            }
            val area = child.width * child.height
            if (area > maxArea) {
                maxArea = area
                maxChild = child
            }
        }
        return maxChild === view
    }

    private fun isLikeWidget(view: View): Boolean {
        val name = idName(view)
        if (name == "tv_like" || name == "tv_like_count" || name == "iv_like" ||
            name == "vg_like" || name == "bbs_like_button" || name == "ll_like"
        ) {
            return true
        }
        var type: Class<*>? = view.javaClass
        while (type != null && type !== View::class.java) {
            if ("BBSLinkListLikeComment" == type.simpleName) {
                return true
            }
            type = type.superclass
        }
        return false
    }

    private fun hideMatching(
        root: View, targets: Set<Int>, actions: Boolean,
        likeCount: Boolean, irrelevant: Boolean, imageCount: Boolean,
        customNames: Set<String>,
        customTexts: List<String>, follow: Boolean,
        candidates: MutableList<String>? = null
    ): Int {
        var count = 0
        val queue = ArrayDeque<View>()
        val depths = ArrayDeque<Int>()
        queue.add(root)
        depths.add(0)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val current: View = queue.poll() ?: break
            val depth = depths.poll() ?: 0

            if (current !== root && current.visibility != View.GONE) {
                val target = hideTarget(
                    current, targets, actions, likeCount, irrelevant,
                    imageCount, customNames, customTexts, follow
                )
                if (target != null && target.visibility != View.GONE) {
                    hidden[target] = target.visibility
                    target.visibility = View.GONE
                    count++
                    ScreenshotLog.i(
                        "截图诊断 隐藏 target=" + idName(target) +
                            " class=" + target.javaClass.simpleName +
                            " from=" + idName(current) +
                            " text=" + textOf(current).replace("\n", " ").take(20)
                    )
                    continue
                }
                if (candidates != null && irrelevant && candidates.size < 10
                    && current is TextView
                ) {
                    val text = textOf(current).replace(Regex("\\s+"), " ").trim()
                    if (text.isNotEmpty() && text.length <= 16 && containsAnyHint(text)) {
                        candidates.add(text + "@" + idName(current))
                    }
                }
            }

            if (depth < MAX_DEPTH && current is ViewGroup) {
                val group = current
                val childCount = group.childCount
                for (i in 0 until childCount) {
                    queue.add(group.getChildAt(i))
                    depths.add(depth + 1)
                }
            }
        }
        return count
    }

    fun hideInside(
        root: View?, tags: Boolean, timestamps: Boolean,
        actions: Boolean, irrelevant: Boolean
    ): Int {
        return hideInside(
            root, tags, timestamps, actions, irrelevant,
            false, false, false, false, null
        )
    }

    fun hideInside(
        root: View?, tags: Boolean, timestamps: Boolean,
        actions: Boolean, irrelevant: Boolean, closeIcons: Boolean,
        follow: Boolean, likeCount: Boolean, imageCount: Boolean, custom: String?
    ): Int {
        if (root == null) {
            return 0
        }
        val context: Context = root.context
        val targets = HashSet<Int>()
        if (tags) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.TAGS))
        }
        if (timestamps) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.TIMESTAMPS))
        }
        if (actions) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.ACTIONS))
        }
        if (irrelevant) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.IRRELEVANT))
        }
        if (closeIcons) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.CLOSE_ICONS))
        }
        if (follow) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.FOLLOW))
        }
        if (likeCount) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.LIKE_COUNT))
        }
        if (imageCount) {
            addAll(targets, ScreenshotIds.ids(context, ScreenshotIds.IMAGE_COUNT))
        }
        val customNames = HashSet<String>()
        val customTexts = ArrayList<String>()
        parseCustom(custom, customNames, customTexts)

        if (targets.isEmpty() && customNames.isEmpty() && customTexts.isEmpty()
            && !actions && !likeCount && !follow && !irrelevant && !imageCount
        ) {
            return 0
        }
        val candidates = if (irrelevant) ArrayList<String>() else null
        val count = hideMatching(
            root, targets, actions, likeCount, irrelevant, imageCount,
            customNames, customTexts, follow, candidates
        )
        if (candidates != null) {
            val joined = if (candidates.isEmpty()) "无" else candidates.joinToString(" | ")
            ScreenshotLog.i(
                "截图诊断 无关内容 隐藏=$count 候选=" + candidates.size + " [" + joined + "] 单元=" +
                    root.javaClass.simpleName
            )
        }
        return count
    }

    private fun hideTarget(
        view: View, targets: Set<Int>, actions: Boolean,
        likeCount: Boolean, irrelevant: Boolean, imageCount: Boolean,
        customNames: Set<String>,
        customTexts: List<String>, follow: Boolean
    ): View? {
        if (targets.isNotEmpty() && targets.contains(view.id)) {
            if (irrelevant && isSearchRowId(view)) {
                return searchCardContainer(view)
            }
            return view
        }
        if (isPostBodyText(view)) {
            return null
        }
        if (imageCount && view is TextView && isImageCountId(view) && isImageCountLabel(textOf(view))) {
            return smallContainer(view, 140)
        }
        if (irrelevant && isIrrelevantTitle(textOf(view))) {
            val row = view.parent as? ViewGroup
            val list = row?.parent as? ViewGroup
            if (row != null && list != null && isSimpleCardList(list, row)) {
                if (isSearchItem(row) && row.getChildAt(1) === view) {
                    return searchItemTarget(list, row)
                }
            } else if (row == null || !isPostBodyContainer(row)) {
                return irrelevantContainer(view)
            }
        }
        if (likeCount && isLikeControl(view)) {
            return view
        }
        if (likeCount && isIconStatGroup(view)) {
            return view
        }
        if (customNames.isNotEmpty()) {
            val entry = ScreenshotIds.entryName(view)
            if (entry != null && customNames.contains(entry.lowercase(Locale.ROOT))) {
                return view
            }
        }
        if (customTexts.isNotEmpty() && view is TextView) {
            val text = textOf(view)
            if (text.isNotEmpty()) {
                val lower = text.lowercase(Locale.ROOT)
                for (keyword in customTexts) {
                    if (lower.contains(keyword)) {
                        return smallContainer(view, 140)
                    }
                }
            }
        }
        if (follow && isFollowControl(view)) {
            return followContainer(view)
        }
        return null
    }

    private fun isImageCountLabel(text: String): Boolean {
        if (text.isEmpty() || text.length > 8) {
            return false
        }
        val slash = text.indexOf('/')
        if (slash > 0 && slash < text.length - 1) {
            val left = text.substring(0, slash).trim()
            val right = text.substring(slash + 1).trim()
            return isNumber(left) && isNumber(right)
        }
        var body = if (text.startsWith("共")) text.substring(1) else text
        if (body.endsWith("张")) {
            body = body.substring(0, body.length - 1).trim()
        } else {
            return false
        }
        return isNumber(body)
    }

    private fun isIrrelevantTitle(text: String): Boolean {
        if (text.isEmpty() || text.length > 14) {
            return false
        }
        val trimmed = text.trim().trimEnd(':', '：', '·', '.', '。', '>', '》', ' ')
        if (trimmed.isEmpty()) {
            return false
        }
        for (keyword in ScreenshotIds.IRRELEVANT_TITLES) {
            if (trimmed.startsWith(keyword)) {
                return true
            }
        }
        return false
    }

    private fun containsAnyHint(text: String): Boolean {
        for (hint in IRRELEVANT_HINTS) {
            if (text.contains(hint)) {
                return true
            }
        }
        return false
    }

    private fun idName(view: View): String {
        val entry = ScreenshotIds.entryName(view)
        if (!entry.isNullOrEmpty()) {
            return entry
        }
        return view.id.toString()
    }

    private fun searchCardContainer(rows: View): View {
        val parent: ViewParent? = rows.parent
        if (parent !is ViewGroup) {
            return rows
        }
        val card = parent
        if (card.childCount < 2 || card.childCount > 5) {
            return rows
        }
        val rowsHeight = rows.height
        val cardHeight = card.height
        if (rowsHeight <= 0 || cardHeight <= 0) {
            return rows
        }
        val slack = (rows.resources.displayMetrics.density * 96f).toInt()
        if (cardHeight > rowsHeight * 3 + slack) {
            return rows
        }
        val limit = (rows.resources.displayMetrics.heightPixels * 0.45f).toInt()
        if (cardHeight > limit) {
            return rows
        }
        return card
    }

    private fun isPostBodyText(view: View): Boolean {
        val name = ScreenshotIds.entryName(view) ?: return false
        return name == ScreenshotIds.POST_DESC || name == ScreenshotIds.POST_TEXT
    }

    private fun isPostBodyContainer(view: View): Boolean {
        return ScreenshotIds.entryName(view) == ScreenshotIds.POST_BODY
    }

    private fun containsPostBody(root: View): Boolean {
        if (isPostBodyText(root) || isPostBodyContainer(root)) {
            return true
        }
        if (root !is ViewGroup) {
            return false
        }
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 400) {
            val current: View = queue.poll() ?: break
            if (current !== root) {
                if (isPostBodyText(current) || isPostBodyContainer(current)) {
                    return true
                }
                if (current.visibility == View.GONE) {
                    continue
                }
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return false
    }

    private fun hasKnownIrrelevantChild(root: View): Boolean {
        if (root !is ViewGroup) {
            return false
        }
        val ids = ScreenshotIds.ids(root.context, ScreenshotIds.IRRELEVANT)
        if (ids.isEmpty()) {
            return false
        }
        val wanted = HashSet<Int>()
        for (id in ids) {
            wanted.add(id)
        }
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 400) {
            val current: View = queue.poll() ?: break
            if (current !== root && current.visibility == View.GONE) {
                continue
            }
            if (current !== root && wanted.contains(current.id)) {
                return true
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return false
    }

    private fun isImageCountId(view: View): Boolean {
        val name = ScreenshotIds.entryName(view) ?: return false
        return ScreenshotIds.IMAGE_COUNT.contains(name)
    }

    private fun isSearchRowId(view: View): Boolean {
        val name = ScreenshotIds.entryName(view) ?: return false
        for (rowId in SEARCH_ROW_IDS) {
            if (rowId == name) {
                return true
            }
        }
        return false
    }

    private fun isSimpleCardList(list: ViewGroup, row: ViewGroup): Boolean {
        if (ScreenshotIds.entryName(list) == "rv_simple_card") return true
        val parent = list.parent as? View ?: return false
        return isPostBodyContainer(parent) && isRecyclerView(list) && !isSearchRowId(list) &&
            hasSimpleCardShape(row)
    }

    private fun hasSimpleCardShape(item: ViewGroup): Boolean {
        if (item.childCount != 4) return false
        val divider = item.getChildAt(2)
        return item.getChildAt(0) is ImageView && item.getChildAt(1) is TextView &&
            divider !is ViewGroup && divider !is TextView && divider !is ImageView &&
            item.getChildAt(3) is TextView
    }

    private fun isSearchItem(item: View): Boolean {
        if (item !is ViewGroup || !hasSimpleCardShape(item)) return false
        val title = textOf(item.getChildAt(1)).trimEnd(':', '：', '·', '.', '。', '>', '》', ' ')
        return title in SEARCH_TITLES && textOf(item.getChildAt(3)).isNotEmpty() &&
            !containsPostBody(item)
    }

    private fun searchItemTarget(list: ViewGroup, row: ViewGroup): View {
        if (list.childCount > 16 || list.height > list.resources.displayMetrics.heightPixels * 0.55f ||
            list.canScrollHorizontally(-1) || list.canScrollHorizontally(1) ||
            list.canScrollVertically(-1) || list.canScrollVertically(1)
        ) return row
        for (i in 0 until list.childCount) {
            val item = list.getChildAt(i)
            if (item !== row && !isSearchItem(item)) return row
        }
        return list
    }

    private fun irrelevantContainer(title: View): View {
        var node = title
        var target: View? = null
        var withRow: View? = null
        for (i in 0 until 6) {
            val parent: ViewParent? = node.parent
            if (!(parent is ViewGroup)) {
                break
            }
            val group = parent
            if (group.childCount >= 2) {
                if (target == null) {
                    target = group
                }
                if (withRow == null && hasSearchRowChild(group)) {
                    withRow = group
                }
            }
            if (target != null && withRow != null) {
                break
            }
            node = group
        }
        if (target == null) {
            val parent: ViewParent? = title.parent
            target = if (parent is View) parent else title
        }
        val card = withRow ?: target
        val height = card.height
        val titleHeight = title.height

        if (containsPostBody(card)) {
            return title
        }
        if (height <= 0 || !card.isLaidOut) {
            return title
        }
        if (withRow == null && !hasKnownIrrelevantChild(card)) {
            return title
        }
        if (withRow == null && titleHeight > 0 && height > titleHeight * 24) {
            return title
        }
        val limit = (card.resources.displayMetrics.heightPixels * 0.55f).toInt()
        if (height > limit) {
            return title
        }
        return card
    }

    private fun hasSearchRowChild(group: ViewGroup): Boolean {
        val count = group.childCount
        for (i in 0 until count) {
            val child = group.getChildAt(i)
            if (isSearchRowId(child)) {
                return true
            }
            if (child is ViewGroup && hasSearchRowChild(child)) {
                return true
            }
        }
        return false
    }

    private fun smallContainer(view: View, maxHeight: Int): View {
        var target = view
        var current = view
        for (i in 0 until 2) {
            val parent: ViewParent? = current.parent
            if (parent !is ViewGroup) {
                break
            }
            val candidate = parent
            if (candidate.childCount > 4) {
                break
            }
            val height = candidate.height
            if (height <= 0 || !candidate.isLaidOut) {
                break
            }
            if (height > maxHeight) {
                break
            }
            if (containsPostBody(candidate)) {
                break
            }
            target = candidate
            current = candidate
        }
        return target
    }

    private fun isFollowControl(view: View): Boolean {
        if (view !is TextView) {
            return false
        }
        val text = textOf(view).replace("+", "").replace("＋", "").trim()
        val label = text == "关注" || text == "已关注" || text == "关注中"
        if (!label && !nameLooksLikeFollow(view)) {
            return false
        }
        return nameLooksLikeFollow(view) || isClickableNear(view, 3)
    }

    private fun nameLooksLikeFollow(view: View): Boolean {
        val id = ScreenshotIds.entryName(view)
        if (id != null && id.lowercase().contains("follow")) {
            return true
        }
        var parent: ViewParent? = view.parent
        var i = 0
        while (i < 3 && parent is View) {
            val name = parent.javaClass.simpleName.lowercase()
            if (name.contains("follow") || name.contains("subscribe")) {
                return true
            }
            parent = (parent as View).parent
            i++
        }
        return false
    }

    private fun isClickableNear(view: View, levels: Int): Boolean {
        var current: View? = view
        var i = 0
        while (i <= levels && current != null) {
            if (current.isClickable) {
                return true
            }
            val parent: ViewParent? = current.parent
            current = parent as? View
            i++
        }
        return false
    }

    private fun followContainer(view: View): View {
        var target = view
        var current = view
        for (i in 0 until 2) {
            val parent: ViewParent? = current.parent
            if (parent !is View) {
                break
            }
            val candidate = parent as View
            if (!candidate.isClickable) {
                break
            }
            val width = candidate.width
            val height = candidate.height
            if (width > 0 && (width > 460 || height > 160)) {
                break
            }
            target = candidate
            current = candidate
        }
        return target
    }

    private fun isLikeControl(view: View): Boolean {
        var type: Class<*>? = view.javaClass
        while (type != null && type !== View::class.java) {
            if ("BBSLinkListLikeComment" == type.simpleName) {
                return true
            }
            type = type.superclass
        }
        return false
    }

    private fun isIconStatGroup(view: View): Boolean {
        if (view !is ViewGroup) {
            return false
        }
        val group = view
        val childCount = group.childCount
        if (childCount < 2 || childCount > 3) {
            return false
        }
        var icon = false
        var number = false
        for (i in 0 until childCount) {
            val child = group.getChildAt(i)
            if (child.visibility == View.GONE) {
                continue
            }
            if (child is ViewGroup) {
                return false
            }
            if (child is TextView) {
                val text = textOf(child)
                if (text.isEmpty() || !isNumber(text)) {
                    return false
                }
                number = true
            } else {
                icon = true
            }
        }
        return icon && number
    }

    private fun textOf(view: View): String {
        if (view !is TextView) {
            return ""
        }
        val text: CharSequence? = view.text
        return text?.toString()?.trim() ?: ""
    }

    private fun isNumber(text: String): Boolean {
        val length = text.length
        if (length == 0 || length > 8) {
            return false
        }
        var digit = false
        for (element in text) {
            val c = element
            if (c >= '0' && c <= '9') {
                digit = true
            } else if (c != '.' && c != '+' && c != '万' && c != '亿' && c != 'k'
                && c != 'K' && c != 'w' && c != 'W'
            ) {
                return false
            }
        }
        return digit
    }

    companion object {

        private const val MAX_DEPTH = 40
        private const val MAX_NODES = 5000

        private val BADGE_TEXTS = arrayOf(
            "作者", "首评", "楼主", "置顶", "精华", "热评", "神评", "官方", "小编", "版主"
        )

        private val IRRELEVANT_HINTS = arrayOf(
            "相关", "搜索", "推荐", "都在", "猜你", "大家还", "相似", "话题", "合集", "活动"
        )

        private val SEARCH_TITLES = setOf("相关搜索", "都在搜", "大家还在搜", "相似搜索")

        private val SEARCH_ROW_IDS = arrayOf(
            "rv_search_query",
            "rv_relevant_search",
            "rv_search_recommend_v2",
        )

        @JvmStatic
        fun currentRules(): BooleanArray = booleanArrayOf(
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_TAGS, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_TIMESTAMPS, false),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_ACTIONS, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_IRRELEVANT, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_CLOSE, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_FOLLOW, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_LIKE_COUNT, true),
            HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_HIDE_IMAGE_COUNT, true),
        )

        @JvmStatic
        fun parseCustom(raw: String?, names: MutableSet<String>, texts: MutableList<String>) {
            if (raw.isNullOrEmpty()) {
                return
            }
            for (line in raw.split("[\n,，;；]".toRegex())) {
                val item = line.trim()
                if (item.isEmpty() || item.startsWith("#")) {
                    continue
                }
                val lower = item.lowercase(Locale.ROOT)
                if (lower.startsWith("text:") || lower.startsWith("文字:")) {
                    val keyword = item.substring(item.indexOf(':') + 1).trim()
                    if (keyword.isNotEmpty()) {
                        texts.add(keyword.lowercase(Locale.ROOT))
                    }
                } else {
                    names.add(lower)
                }
            }
        }

        private fun addAll(out: MutableSet<Int>, values: IntArray) {
            for (value in values) {
                if (value != 0) {
                    out.add(value)
                }
            }
        }
    }
}
