package com.better.heybox.archive

data class ArchiveBlock(
    val type: String,
    val text: String? = null,
    val image: String? = null,
    val html: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val url: String? = null,
)

data class ArchiveComment(
    val id: String,
    val author: String,
    val authorId: String,
    val text: String,
    val createdAt: Long,
    val floor: String,
    val childNum: Int,
    val up: Int = 0,
    val ip: String = "",
    val children: MutableList<ArchiveComment> = mutableListOf(),
)

data class ArchivedPost(
    val linkId: String,
    val title: String,
    val author: String,
    val authorId: String,
    val createdAt: Long,
    val rawText: String,
    val blocks: List<ArchiveBlock>,
    val images: List<String>,
    val localImages: Map<String, String>,
    val comments: List<ArchiveComment>,
    val commentCount: Int,
    val favourCount: String,
    val shareUrl: String = "",
    val savedAt: Long,
)

data class ArchiveMeta(
    val linkId: String,
    val title: String,
    val author: String,
    val savedAt: Long,
    val commentCount: Int,
    val imageCount: Int,
)
