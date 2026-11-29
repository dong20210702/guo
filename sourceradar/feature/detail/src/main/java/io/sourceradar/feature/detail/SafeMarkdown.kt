package io.sourceradar.feature.detail

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import io.sourceradar.core.model.SubscriptionLinks

/**
 * 极简安全 Markdown：只渲染 标题 / 列表 / 粗体 / http(s) 链接文字。
 * 明确禁止：HTML 标签、图片（![...]）、自动加载远程内容 —— README 里可能藏追踪像素。
 * 链接只作为彩色文字展示，绝不自动打开（外链可能指向任意站点）；不安全 scheme 渲染为普通文字。
 */
internal fun renderSafeMarkdown(source: String, linkColor: Color): AnnotatedString =
    buildAnnotatedString {
        for (rawLine in source.lineSequence().take(MAX_LINES)) {
            val line = stripHtml(rawLine).trimEnd()
            if (line.startsWith("![")) continue // 图片整行丢弃
            if (line.isBlank()) { append("\n"); continue }

            val heading = line.startsWith("#")
            val body = line.trimStart('#').trim()
            val bullet = body.startsWith("- ") || body.startsWith("* ")
            val text = if (bullet) body.substring(2) else body

            if (heading) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 14.sp)) { append(text) }
            } else {
                appendInline(text, linkColor)
            }
            append("\n")
        }
    }

/** 去掉 <...> HTML 标签（含 <img>、<script>），不解析实体，宁可显示原文也不执行。 */
private fun stripHtml(line: String): String {
    val out = StringBuilder()
    var inTag = false
    for (c in line) {
        when {
            c == '<' -> inTag = true
            c == '>' -> inTag = false
            !inTag -> out.append(c)
        }
    }
    return out.toString()
}

/** 解析 **粗体** 与 [文字](url)；url 仅做 scheme 校验后决定文字颜色，不注册可点击注解。 */
private fun AnnotatedString.Builder.appendInline(line: String, linkColor: Color) {
    var bold = false
    var i = 0
    while (i < line.length) {
        when {
            line.startsWith("**", i) -> { bold = !bold; i += 2 }
            line[i] == '[' -> {
                val close = line.indexOf(']', i + 1)
                val openParen = if (close >= 0) line.indexOf('(', close + 1) else -1
                val endParen = if (openParen >= 0) line.indexOf(')', openParen + 1) else -1
                if (close > i && openParen > close && endParen > openParen) {
                    val text = line.substring(i + 1, close)
                    val url = line.substring(openParen + 1, endParen)
                    val safe = SubscriptionLinks.isSafeHttpUrl(url)
                    withStyle(
                        SpanStyle(
                            color = if (safe) linkColor else Color.Unspecified,
                            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                        ),
                    ) { append(text) }
                    i = endParen + 1
                } else {
                    withStyle(SpanStyle(fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)) { append(line[i]) }
                    i++
                }
            }
            else -> {
                withStyle(SpanStyle(fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)) { append(line[i]) }
                i++
            }
        }
    }
}

@Composable
internal fun SafeMarkdownText(source: String, modifier: Modifier = Modifier) {
    Text(
        text = renderSafeMarkdown(source, MaterialTheme.colorScheme.primary),
        modifier = modifier,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

private const val MAX_LINES = 200
