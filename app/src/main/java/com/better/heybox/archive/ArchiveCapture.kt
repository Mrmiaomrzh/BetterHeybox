package com.better.heybox.archive

import android.util.Log
import com.better.heybox.MainModule
import java.lang.reflect.Method
import java.net.URLDecoder

object ArchiveCapture {

    private const val TAG = "ArchiveCapture"
    private const val PEEK_LIMIT = 8L * 1024L * 1024L

    private const val MAX_CACHE_CHARS = 16 * 1024 * 1024
    private val cacheLock = Any()
    private val entries = LinkedHashMap<String, String>(32, 0.75f, true)
    private var cacheChars = 0

    @Volatile private var installed = false


    fun pagesOf(linkId: String): List<String> = values("tree:$linkId:")

    fun childrenOf(rootId: String): List<String> = values("child:$rootId:")

    fun hasAny(linkId: String): Boolean = pagesOf(linkId).isNotEmpty()

    fun webPageOf(linkId: String): String? = synchronized(cacheLock) { entries["web:$linkId"] }

    private fun values(prefix: String): List<String> = synchronized(cacheLock) {
        entries.filterKeys { it.startsWith(prefix) }.values.toList()
    }

    private fun remember(key: String, body: String) = synchronized(cacheLock) {
        entries.remove(key)?.let { cacheChars -= it.length }
        if (body.length > MAX_CACHE_CHARS) return@synchronized
        entries[key] = body
        cacheChars += body.length
        val iterator = entries.entries.iterator()
        while (cacheChars > MAX_CACHE_CHARS && iterator.hasNext()) {
            cacheChars -= iterator.next().value.length
            iterator.remove()
        }
    }

    fun install(module: MainModule, cl: ClassLoader?) {
        if (installed || cl == null) {
            return
        }
        try {
            val realCall = Class.forName("okhttp3.internal.connection.RealCall", false, cl)
            val target = realCall.declaredMethods.firstOrNull {
                it.name.startsWith("getResponseWithInterceptorChain") && it.parameterCount == 0
            }
            if (target == null) {
                Log.w(TAG, "未找到 RealCall#getResponseWithInterceptorChain")
                return
            }
            target.isAccessible = true
            val responseClass = target.returnType
            val peek = responseClass.declaredMethods.firstOrNull {
                it.parameterCount == 1 && it.parameterTypes[0] == java.lang.Long.TYPE && it.returnType != Void.TYPE
            }
            if (peek == null) {
                Log.w(TAG, "未找到 Response 的 peekBody 方法: " + responseClass.name)
                return
            }
            peek.isAccessible = true
            val stringMethod = peek.returnType.declaredMethods.firstOrNull {
                it.parameterCount == 0 && it.returnType == String::class.java
            }
            if (stringMethod == null) {
                Log.w(TAG, "未找到 ResponseBody 的 string 方法: " + peek.returnType.name)
                return
            }
            stringMethod.isAccessible = true
            val urlClass = listOf("okhttp3.HttpUrl", "okhttp3.t").firstNotNullOfOrNull { name ->
                try { Class.forName(name, false, cl) } catch (_: ClassNotFoundException) { null }
            } ?: throw IllegalStateException("未找到 HttpUrl 类型")
            val requestClass = listOf("okhttp3.Request", "okhttp3.a0").firstNotNullOfOrNull { name ->
                try { Class.forName(name, false, cl) } catch (_: ClassNotFoundException) { null }
            } ?: throw IllegalStateException("未找到 Request 类型")
            fun accessor(owner: Class<*>, result: Class<*>, names: List<String>): Method {
                val methods = owner.declaredMethods.filter { it.parameterCount == 0 && it.returnType == result && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
                val method = names.firstNotNullOfOrNull { name -> methods.firstOrNull { it.name == name } }
                    ?: methods.singleOrNull() ?: throw IllegalStateException("无法确定访问方法: " + owner.name + " -> " + result.name)
                method.isAccessible = true
                return method
            }
            val responseRequest = accessor(responseClass, requestClass, listOf("request", "getRequest", "q", "U"))
            val requestUrl = accessor(requestClass, urlClass, listOf("url", "getUrl", "q", "e"))
            module.hook(target).intercept { chain ->
                val response = chain.proceed() ?: return@intercept null
                try {
                    if (module.isEnabled(com.better.heybox.App.KEY_ARCHIVE_BUTTON, false) ||
                        module.isEnabled(com.better.heybox.App.KEY_ARCHIVE_AUTO, false))
                        handle(response, peek, stringMethod, responseRequest, requestUrl)
                } catch (t: Throwable) {
                    Log.w(TAG, "捕获响应失败: " + t)
                }
                response
            }
            installed = true
            module.logd(Log.INFO, MainModule.TAG, "✔ 帖子响应捕获 Hook 已安装")
            Log.i(TAG, "请求访问方法: " + responseRequest.name + " → " + requestUrl.name)
        } catch (t: Throwable) {
            Log.w(TAG, "安装失败: " + t)
        }
    }

    private fun handle(
        response: Any, peek: Method, stringMethod: Method, responseRequest: Method, requestUrl: Method,
    ) {
        val request = responseRequest.invoke(response) ?: return
        val urlText = requestUrl.invoke(request)?.toString() ?: return
        val isTree = urlText.contains("/bbs/app/link/tree")
        val isChild = urlText.contains("/bbs/app/comment/sub/comments")
        val isWeb = urlText.contains("/bbs/app/link/web/view")
        if (!isTree && !isChild && !isWeb) {
            return
        }
        val body = try {
            val bodyObj = peek.invoke(response, PEEK_LIMIT) ?: return
            stringMethod.invoke(bodyObj) as? String
        } catch (t: Throwable) {
            Log.w(TAG, "读取响应失败: " + t)
            null
        }
        if (body.isNullOrEmpty()) {
            Log.w(TAG, "空响应 " + urlText.take(80))
            return
        }
        if (body.contains("show_captcha") || body.contains("need_captcha")) {
            return
        }
        if (isWeb) {
            val linkId = queryParam(urlText, "link_id") ?: return
            if (body.length > 200) remember("web:$linkId", body)
            Log.i(TAG, "保存网页正文 link=" + linkId + " len=" + body.length)
            return
        }
        if (isTree) {
            val linkId = queryParam(urlText, "link_id") ?: return
            Log.i(TAG, "保存主帖 link=" + linkId + " len=" + body.length)
            val page = queryParam(urlText, "page") ?: "1"
            remember("tree:$linkId:$page", body)
        } else {
            val rootId = queryParam(urlText, "root_comment_id") ?: return
            Log.i(TAG, "保存楼中楼 root=" + rootId + " len=" + body.length)
            val page = queryParam(urlText, "lastval") ?: queryParam(urlText, "last_val") ?: queryParam(urlText, "page") ?: "first"
            remember("child:$rootId:$page", body)
        }
    }


    private fun queryParam(url: String, key: String): String? {
        return try {
            val match = Regex("[?&]" + Regex.escape(key) + "=([^&]*)").find(url) ?: return null
            URLDecoder.decode(match.groupValues[1], "UTF-8")
        } catch (t: Throwable) {
            null
        }
    }
}
