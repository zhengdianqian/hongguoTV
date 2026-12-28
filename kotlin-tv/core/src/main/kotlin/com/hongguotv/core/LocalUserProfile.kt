// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

// 本地用户画像：从搜索、观看与收藏记录提取题材偏好与关键词，驱动随心看内容的个性化排序。

/**
 * 三层信号：
 * 1. 题材词（[GenreTopics]）：搜索、收藏标签、观看历史标签与标题中反复出现的题材，权重最高且随观看频次累加；
 * 2. 短语：搜索词、作品整名与普通标签，命中时上浮；
 * 3. 标题相邻二字组：仅作低权重相似补充，且单次打分封顶，防止标题碎片压过真实题材。
 *
 * 画像只改推送顺序、不删改上游内容；空画像原样返回上游列表。
 */
class LocalUserProfile private constructor(private val terms: List<Term>) {
    private enum class Kind { GENRE, PHRASE, BIGRAM }

    private data class Term(val text: String, val weight: Int, val kind: Kind)

    private data class Scored(val index: Int, val score: Int, val series: Series)

    /** 按权重降序的题材偏好；供设置页展示与随心看判断是否命中兴趣。 */
    val interests: List<String>
        get() =
            terms.filter { it.kind == Kind.GENRE }
                .sortedByDescending { it.weight }
                .take(12)
                .map { it.text }

    fun hasInterests(): Boolean = interests.isNotEmpty()

    /** 作品与画像的相关度：题材命中为主，标题碎片最多贡献 3 分。 */
    fun affinity(series: Series): Int {
        if (terms.isEmpty()) return 0
        val title = series.title
        val tags = series.tags
        val genreTokens = tags.split(TAG_DELIMITER).map(String::trim).toSet()
        var genreScore = 0
        var phraseScore = 0
        var bigramHits = 0
        for (term in terms) {
            val hit =
                when (term.kind) {
                    Kind.GENRE -> term.text in genreTokens || title.contains(term.text)
                    Kind.PHRASE -> title.contains(term.text) || tags.contains(term.text)
                    Kind.BIGRAM -> title.contains(term.text)
                }
            if (!hit) continue
            when (term.kind) {
                Kind.GENRE -> genreScore += term.weight
                Kind.PHRASE -> phraseScore += term.weight
                Kind.BIGRAM -> bigramHits++
            }
        }
        return genreScore + phraseScore + minOf(bigramHits, 3)
    }

    /** 是否命中任一高权重题材：用于随心看把相关作品优先推送给用户。 */
    fun isRelevant(series: Series): Boolean {
        if (terms.isEmpty()) return false
        val title = series.title
        val genreTokens = series.tags.split(TAG_DELIMITER).map(String::trim).toSet()
        return terms.any { it.kind == Kind.GENRE && (it.text in genreTokens || title.contains(it.text)) }
    }

    fun rank(items: List<Series>): List<Series> {
        if (terms.isEmpty() || items.size < 2) return items
        val scored = items.mapIndexed { index, series -> Scored(index, affinity(series), series) }
        if (scored.all { it.score == 0 }) return items
        // 同分按原始下标兜底：永远保持上游原序。
        return scored
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.index })
            .map { it.series }
    }

    /** 供设置页展示：题材优先，其次按权重排列的关键词。 */
    fun keywords(limit: Int = 30): List<String> =
        terms
            .sortedWith(
                compareByDescending<Term> { if (it.kind == Kind.GENRE) 1 else 0 }
                    .thenByDescending { it.weight },
            )
            .take(limit)
            .map { it.text }

    companion object {
        val EMPTY = LocalUserProfile(emptyList())

        // 分三轮写入，题材词先占位：截断时先丢低权重的二字组，不丢题材、搜索词与整名/标签。
        private const val MAX_TERMS = 1400
        private const val MAX_TERM_LENGTH = 80
        private const val MAX_GENRE_WEIGHT = 40
        private val TAG_DELIMITER = Regex("[、,，/|·\\s]+")

        fun from(
            searches: List<RecentSearch>,
            history: List<BackupProgress>,
            favorites: List<Series>,
        ): LocalUserProfile {
            val weights = linkedMapOf<String, Term>()
            fun add(text: String, weight: Int, kind: Kind) {
                val clean = text.trim()
                if (clean.isEmpty() || clean.length > MAX_TERM_LENGTH) return
                val previous = weights[clean]
                if (previous != null) {
                    val nextKind = if (kind.ordinal < previous.kind.ordinal) kind else previous.kind
                    val nextWeight =
                        if (nextKind == Kind.GENRE) {
                            if (previous.kind == Kind.GENRE)
                                minOf(MAX_GENRE_WEIGHT, previous.weight + weight)
                            else maxOf(previous.weight, weight)
                        } else if (kind == previous.kind) {
                            maxOf(previous.weight, weight)
                        } else {
                            previous.weight
                        }
                    weights[clean] = Term(clean, nextWeight, nextKind)
                    return
                }
                if (weights.size >= MAX_TERMS) return
                weights[clean] = Term(clean, minOf(weight, MAX_GENRE_WEIGHT), kind)
            }
            fun addGenresIn(text: String, weight: Int) {
                val clean = text.trim()
                if (clean in GenreTopics.ALL) {
                    add(clean, weight, Kind.GENRE)
                } else {
                    GenreTopics.ALL.forEach { topic ->
                        if (clean.contains(topic)) add(topic, weight, Kind.GENRE)
                    }
                }
            }

            val works = history.map { it.series } + favorites

            // 第一轮：题材信号（搜索词、标签、标题中出现的题材），反复观看同一类型持续加权。
            searches.forEach { addGenresIn(it.query, 10) }
            works.forEach { work ->
                work.tags.split(TAG_DELIMITER).forEach { tag ->
                    if (tag.trim() in GenreTopics.ALL) add(tag.trim(), 8, Kind.GENRE)
                }
                addGenresIn(work.title, 3)
            }

            // 第二轮：搜索词、作品整名与普通标签。
            searches.forEach { add(it.query, 3, Kind.PHRASE) }
            works.forEach { work ->
                add(work.title, 2, Kind.PHRASE)
                work.tags.split(TAG_DELIMITER).forEach { tag ->
                    val clean = tag.trim()
                    if (clean.isNotEmpty() && clean !in GenreTopics.ALL) add(clean, 3, Kind.PHRASE)
                }
            }

            // 第三轮：中文标题没有分词边界，相邻二字组捕捉局部相似标题。
            works.forEach { work -> work.title.windowed(2).forEach { add(it, 1, Kind.BIGRAM) } }
            return LocalUserProfile(weights.values.toList())
        }
    }
}
