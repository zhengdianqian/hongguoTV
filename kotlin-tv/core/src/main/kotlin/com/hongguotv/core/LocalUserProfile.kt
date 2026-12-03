// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

// 本地用户画像：从搜索历史与观看/收藏记录提取关键词，为推荐列表做个性化重排。

/**
 * 只重排、不增删：命中用户搜索词或观看过/收藏过的作品关键词的条目上浮，
 * 其余条目保持上游返回的原始顺序；空画像（无搜索、无观看、无收藏）原样返回。
 */
class LocalUserProfile private constructor(private val terms: List<Term>) {
    private data class Term(val text: String, val weight: Int)

    private data class Scored(val index: Int, val score: Int, val series: Series)

    fun rank(items: List<Series>): List<Series> {
        if (terms.isEmpty() || items.size < 2) return items
        val scored =
            items.mapIndexed { index, series ->
                var score = 0
                for (term in terms) {
                    if (series.title.contains(term.text) || series.tags.contains(term.text))
                        score += term.weight
                }
                Scored(index, score, series)
            }
        // 显式按原始下标兜底同分：同分条目永远保持上游原序。
        return scored
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.index })
            .map { it.series }
    }

    /** 供设置页展示的兴趣关键词，按权重从高到低，去重后最多 [limit] 个。 */
    fun keywords(limit: Int = 30): List<String> =
        terms.sortedByDescending { it.weight }.take(limit).map { it.text }

    companion object {
        val EMPTY = LocalUserProfile(emptyList())

        // 分三轮写入，高权重词先占位：截断时先丢低权重的二字组，不丢搜索词与整名/标签。
        private const val MAX_TERMS = 1400
        private const val MAX_TERM_LENGTH = 80

        fun from(
            searches: List<RecentSearch>,
            history: List<BackupProgress>,
            favorites: List<Series>,
        ): LocalUserProfile {
            val weights = linkedMapOf<String, Int>()
            fun add(text: String, weight: Int) {
                val clean = text.trim()
                if (clean.isEmpty() || clean.length > MAX_TERM_LENGTH) return
                val previous = weights[clean]
                if (previous != null) {
                    if (weight > previous) weights[clean] = weight
                    return
                }
                if (weights.size >= MAX_TERMS) return
                weights[clean] = weight
            }

            val series = history.map { it.series } + favorites
            searches.forEach { add(it.query, 3) }
            series.forEach { work ->
                add(work.title, 2)
                work.tags.split(Regex("[、,，/|\\s]+")).forEach { add(it, 2) }
            }
            // 中文标题没有分词边界：相邻二字组捕捉「局部相似」的标题。
            series.forEach { work -> work.title.windowed(2).forEach { add(it, 1) } }
            return LocalUserProfile(weights.map { Term(it.key, it.value) })
        }
    }
}
