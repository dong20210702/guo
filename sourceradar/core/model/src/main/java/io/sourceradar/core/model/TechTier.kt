package io.sourceradar.core.model

/**
 * 技术分档：项目目的是找 CENC/aes-ctr 逐帧解密 + moov 补丁的相同实现与修复参考。
 * A = 有解密/取流实现证据；B = 仅有接口痕迹；C = 未命中任何技术信号（兜底档）。
 *
 * C 的判定条件是「A/B 信号命中数为 0」，并不保证仓库是客户端——
 * 数据源、监控、DNS、下载器等工具同样会落进这一档，故文案用「无技术信号」
 * 而非「纯客户端」，避免把非客户端误读成客户端。
 *
 * 由 guo 扫描器在快照里下发 tier 字段；旧快照/种子由 TierClassifier 本地兜底。
 */
enum class TechTier(val label: String) {
    A("解密实现"),
    B("接口痕迹"),
    C("无技术信号"),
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
