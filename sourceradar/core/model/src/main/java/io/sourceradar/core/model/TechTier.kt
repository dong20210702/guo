package io.sourceradar.core.model

/**
 * 技术分档：项目目的是找 CENC/aes-ctr 逐帧解密 + moov 补丁的相同实现与修复参考。
 * A = 有解密/取流实现证据；B = 仅有接口痕迹；C = 纯客户端壳子。
 *
 * 由 guo 扫描器在快照里下发 tier 字段；旧快照/种子由 TierClassifier 本地兜底。
 */
enum class TechTier(val label: String) {
    A("解密实现"),
    B("接口痕迹"),
    C("纯客户端"),
    ;

    companion object {
        fun from(value: String?): TechTier? = when (value?.trim()?.uppercase()) {
            "A" -> A
            "B" -> B
            "C" -> C
            else -> null
        }
    }
}
