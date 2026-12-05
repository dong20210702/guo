package io.sourceradar.core.data

import io.sourceradar.core.model.TechTier

/**
 * 本地兜底分档（与 guo scanner 的 tech_tier 段口径一致）。
 *
 * 扫描器会在快照里下发 tier 字段；这里用于旧快照 / 种子 / 自定义仓库
 * （它们没有 tier 字段）。本地只有 description + hits.P0 可用，
 * 判定比扫描器保守（拿不到 README 强信号），因此只作为退路。
 */
object TierClassifier {
    // 与 guo/config.json 的 tech_tier.A_p0 / B_p0 对齐
    private val A_P0 = listOf("cenc", "解密", "取流")
    private val B_P0 = listOf(
        "video_model", "video_detail", "medusa", "bookapi", "klink_egdi",
        "v1_", "directory", "接口变更",
    )
    // description 里出现这些也算 A（覆盖扫描器 README 读到但快照字段缺失的场景）
    private val A_DESC = listOf("cenc", "aes-ctr", "aesctr", "moov", "decrypt", "取流", "widevine", "cdm", "pssh")
    private val B_DESC = listOf("m3u8", "mpd", "dash")

    /** 本地兜底分档。@param description 仓库描述；@param p0 hits.P0 列表。 */
    fun classify(description: String?, p0: List<String>): TechTier {
        val blob = (description ?: "").lowercase()
        val p0Lower = p0.map { it.lowercase() }
        if (A_DESC.any { it in blob } || A_P0.any { it in p0Lower }) return TechTier.A
        if (B_DESC.any { it in blob } || B_P0.any { it in p0Lower }) return TechTier.B
        return TechTier.C
    }
}
