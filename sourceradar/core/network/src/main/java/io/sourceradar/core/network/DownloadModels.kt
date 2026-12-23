package io.sourceradar.core.network

import java.io.File

/** 一次内置下载的生命周期状态。 */
enum class DownloadStatus {
    RUNNING, DONE, FAILED, CANCELLED,
}

/**
 * 一条内置下载任务。key 用 url，保证同一链接只下载一次。
 *
 * [progress] 是 0..100 的整数；[downloaded]/[total] 是字节数，total=0 表示探测阶段。
 * [file] 只在 DONE 且校验通过时非空——UI 的「安装」按钮只认这个文件。
 */
data class DownloadTask(
    val url: String,
    val name: String,
    val status: DownloadStatus,
    val downloaded: Long = 0L,
    val total: Long = 0L,
    val progress: Int = 0,
    val error: String? = null,
    val file: File? = null,
    val isApk: Boolean = false,
    /** 来源仓库：供下载历史直接跳回仓库详情页。 */
    val repoId: Long? = null,
    val repoFullName: String? = null,
) {
    val isActive: Boolean get() = status == DownloadStatus.RUNNING
}
