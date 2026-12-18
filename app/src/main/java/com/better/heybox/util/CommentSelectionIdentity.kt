package com.better.heybox.util

internal object CommentSelectionIdentity {
    private val absoluteTime = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")

    fun key(kind: String, id: String?, author: String, stamp: String, body: String): String? {
        val commentId = id?.trim().orEmpty()
        if (commentId.isNotEmpty() && commentId != "0" && commentId != "-1" &&
            !commentId.equals("null", ignoreCase = true)
        ) return "c:id:$commentId"

        val time = stamp.substringBefore('·').trim()
        val name = author.trim()
        val text = body.trim()
        if (name.isEmpty() || text.isEmpty() || !absoluteTime.matches(time)) return null
        return "c:fields:$kind:${name.length}:$name:$time:$text"
    }
}
