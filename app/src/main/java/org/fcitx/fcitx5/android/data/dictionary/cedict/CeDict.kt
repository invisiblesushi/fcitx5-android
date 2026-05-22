/*

 * SPDX-License-Identifier: LGPL-2.1-or-later

 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors

 */

package org.fcitx.fcitx5.android.data.dictionary.cedict



import android.content.Context

import android.database.sqlite.SQLiteDatabase

import android.util.LruCache

import kotlinx.coroutines.CoroutineScope

import kotlinx.coroutines.Dispatchers

import kotlinx.coroutines.launch

import timber.log.Timber

import java.io.File

import java.io.FileOutputStream

import java.util.concurrent.atomic.AtomicBoolean

import kotlin.math.min



/**

 * Read-only offline Chinese→English dictionary backed by a prebuilt SQLite asset at

 * `assets/cedict/cedict.sqlite` (see `:app:syncPrebuiltCeDict`).

 *

 * Expected schema: table `entries(simplified, traditional, pinyin, definitionsInEnglish)` with

 * indexes `idx_entries_simplified` / `idx_entries_traditional`. Multiple readings and glosses

 * within a row are pipe-separated (`|`).

 */

object CeDict {

    private const val ASSET_PATH = "cedict/cedict.sqlite"

    private const val DB_DIR = "cedict"

    private const val DB_NAME = "cedict.sqlite"

    /** Bump when the bundled asset changes so installed copies are refreshed on upgrade. */
    private const val ASSET_REVISION = 6

    /** Max code points to try per greedy step (CC-CEDICT phrases). */
    private const val MAX_WORD_CODEPOINTS = 12

    private const val COL_SIMP = "simplified"

    private const val COL_TRAD = "traditional"

    private const val COL_PINYIN = "pinyin"

    private const val COL_ENGLISH = "definitionsInEnglish"

    private const val WHERE_HAN = "$COL_SIMP=? OR $COL_TRAD=?"

    // Cache both hits and misses (miss is stored as empty string).
    private val senseShortCache = object : LruCache<String, String>(2500) {}

    private val existsCache = object : LruCache<String, Boolean>(4000) {}

    private val segmentCache = object : LruCache<String, List<String>>(500) {}



    @Volatile

    private var db: SQLiteDatabase? = null



    private val initScheduled = AtomicBoolean(false)



    fun initAsync(context: Context, scope: CoroutineScope) {

        if (!initScheduled.compareAndSet(false, true)) return

        scope.launch(Dispatchers.IO) {

            runCatching {

                ensureDbOpen(context)

            }.onFailure {

                Timber.w(it, "CE dict init failed")

            }

        }

    }



    /**

     * One-line gloss for the candidate bar: first sense only, no linguistic notes in parentheses,

     * optionally segmented (e.g. 我 · to like · you).

     */

    fun lookupBarShort(candidate: String): String? {

        val key = candidate.trim()

        if (key.isEmpty()) return null

        senseShortCache.get(key)?.let { return it.ifEmpty { null } }

        val gloss = when {

            hasEntry(key) -> firstSenseOnly(lookupRawEnglishShortest(key))

            else -> {

                val han = hanOnly(key)

                if (han.isEmpty()) {

                    firstSenseOnly(lookupRawEnglishShortest(key))

                } else {

                    val parts = greedySegmentHan(han)

                    val bits = parts.mapNotNull { w ->

                        firstSenseOnly(lookupRawEnglishShortest(w))

                    }.filter { it.isNotEmpty() }

                    when {

                        bits.isNotEmpty() -> bits.joinToString(" · ")

                        else -> firstSenseOnly(lookupRawEnglishShortest(key))

                    }

                }

            }

        }?.trim()?.takeIf { it.isNotEmpty() }

        senseShortCache.put(key, gloss ?: "")

        return gloss

    }


    /**

     * Structured long-press card (for themed UI or plain [CedictLongPressCard.toPlainText]).

     */

    fun buildLongPressCard(candidate: String): CedictLongPressCard? {

        val key = candidate.trim()

        if (key.isEmpty()) return null

        val han = hanOnly(key)

        if (han.isEmpty()) {

            if (!hasEntry(key)) return null

            val pyHead = lookupPrimaryPinyin(key)?.normalizePinyinLine()

            val seg = CedictLongPressSegment(key, segmentRowsForWord(key))

            return CedictLongPressCard(pyHead, key, listOf(seg))

        }

        val segmentWords = when {

            hasEntry(han) -> listOf(han)

            else -> greedySegmentHan(han)

        }

        if (segmentWords.isEmpty()) return null

        val pyHead = segmentWords.mapNotNull { w ->

            lookupPrimaryPinyin(w)?.normalizePinyinLine()

        }.joinToString(" ").takeIf { it.isNotBlank() }

        val segments = segmentWords.map { w -> CedictLongPressSegment(w, segmentRowsForWord(w)) }

        return CedictLongPressCard(pyHead, han, segments)

    }



    private fun segmentRowsForWord(word: String): List<CedictLongPressRow> {

        val rows = lookupAllRows(word)

        if (rows.isEmpty()) {

            return listOf(CedictLongPressRow("", listOf("—")))

        }

        return rows.flatMap { (pyRaw, enRaw) ->

            val senses = splitPipeList(enRaw)

            val readings = splitPipeList(pyRaw)

            when {

                readings.isEmpty() -> listOf(

                    CedictLongPressRow("", senses.ifEmpty { listOf("—") }),

                )

                else -> readings.map { py ->

                    CedictLongPressRow(py, senses.ifEmpty { listOf("—") })

                }

            }

        }

    }



    private fun String.normalizePinyinLine(): String =

        trim().replace(WHITESPACE_REGEX, " ")



    private fun lookupPrimaryPinyin(word: String): String? {

        val d = db ?: return null

        return runCatching {

            d.rawQuery(

                "SELECT $COL_PINYIN FROM entries WHERE $WHERE_HAN " +

                    "ORDER BY length($COL_ENGLISH) ASC LIMIT 1",

                arrayOf(word, word),

            ).use { c ->

                if (!c.moveToFirst()) null else firstPinyinReading(c.getString(0))

            }

        }.getOrNull()

    }



    /**

     * Multi-line explanation for long-press: pinyin + full English (all senses / rows), with

     * greedy segmentation when there is no single dictionary headword.

     */

    fun lookupBarDetailed(candidate: String): String? {

        val key = candidate.trim()

        if (key.isEmpty()) return null

        if (hasEntry(key)) {

            return formatWordBlock(key).trim().takeIf { it.isNotEmpty() }

        }

        val han = hanOnly(key)

        if (han.isEmpty()) return null

        if (hasEntry(han) && han == key) {

            return formatWordBlock(han).trim().takeIf { it.isNotEmpty() }

        }

        val parts = greedySegmentHan(han)

        if (parts.isEmpty()) return null

        val blocks = parts.mapNotNull { w ->

            formatWordBlock(w).trim().takeIf { it.isNotEmpty() }

        }

        return blocks.joinToString("\n\n").takeIf { it.isNotEmpty() }

    }



    private fun formatWordBlock(word: String): String {

        val rows = lookupAllRows(word)

        if (rows.isEmpty()) return ""

        return buildString {

            append('【').append(word).append("】\n")

            var first = true

            for ((pyRaw, enRaw) in rows) {

                val readings = splitPipeList(pyRaw)

                val senses = splitPipeList(enRaw)

                if (readings.isEmpty() && senses.isEmpty()) continue

                if (!first) append('\n')

                first = false

                if (readings.isNotEmpty()) {

                    append("Pinyin: ").append(readings.joinToString(" | ")).append('\n')

                }

                if (senses.isNotEmpty()) {

                    append(senses.joinToString("\n• ", prefix = "• "))

                }

            }

        }

    }



    private fun lookupAllRows(word: String): List<Pair<String, String>> {

        val d = db ?: return emptyList()

        return runCatching {

            d.rawQuery(

                "SELECT $COL_PINYIN, $COL_ENGLISH FROM entries WHERE $WHERE_HAN " +

                    "ORDER BY length($COL_ENGLISH) ASC",

                arrayOf(word, word),

            ).use { c ->

                buildList {

                    while (c.moveToNext()) {

                        val py = c.getString(0)?.trim().orEmpty()

                        val en = c.getString(1)?.trim().orEmpty()

                        if (en.isNotEmpty() || py.isNotEmpty()) add(py to en)

                    }

                }

            }

        }.getOrDefault(emptyList())

    }



    private fun lookupRawEnglishShortest(word: String): String? {

        val d = db ?: return null

        return runCatching {

            d.rawQuery(

                "SELECT $COL_ENGLISH FROM entries WHERE $WHERE_HAN " +

                    "ORDER BY length($COL_ENGLISH) ASC LIMIT 1",

                arrayOf(word, word),

            ).use { c ->

                if (!c.moveToFirst()) null else c.getString(0)

            }?.trim()?.takeIf { it.isNotEmpty() }

        }.getOrNull()

    }



    private fun hasEntry(word: String): Boolean {

        if (word.isEmpty()) return false

        existsCache.get(word)?.let { return it }

        val d = db ?: return false

        val v = runCatching {

            d.rawQuery(

                "SELECT 1 FROM entries WHERE $WHERE_HAN LIMIT 1",

                arrayOf(word, word),

            ).use { it.moveToFirst() }

        }.getOrDefault(false)

        existsCache.put(word, v)

        return v

    }



    private fun greedySegmentHan(han: String): List<String> {

        if (han.isEmpty()) return emptyList()

        segmentCache.get(han)?.let { return it }

        val cps = han.codePoints().toArray()

        val parts = mutableListOf<String>()

        var idx = 0

        while (idx < cps.size) {

            var matched = false

            val maxLen = min(MAX_WORD_CODEPOINTS, cps.size - idx)

            for (len in maxLen downTo 1) {

                val sub = String(cps, idx, len)

                if (hasEntry(sub)) {

                    parts.add(sub)

                    idx += len

                    matched = true

                    break

                }

            }

            if (!matched) {

                parts.add(String(intArrayOf(cps[idx]), 0, 1))

                idx++

            }

        }

        segmentCache.put(han, parts)

        return parts

    }



    private fun hanOnly(s: String): String = buildString {

        var i = 0

        while (i < s.length) {

            val cp = s.codePointAt(i)

            if (isCjkHan(cp)) appendCodePoint(cp)

            i += Character.charCount(cp)

        }

    }



    private fun isCjkHan(cp: Int): Boolean =

        Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN



    /** Pipe-separated gloss field → list (order preserved from DB). */

    private fun splitPipeList(raw: String): List<String> =

        raw.split('|').map { it.trim() }.filter { it.isNotEmpty() }



    private fun firstPinyinReading(raw: String?): String? =

        raw?.trim()?.takeIf { it.isNotEmpty() }?.let { splitPipeList(it).firstOrNull() }



    /** First gloss only: strip parenthetical notes, trim length (bar line). */

    private fun firstSenseOnly(raw: String?): String? {

        if (raw.isNullOrBlank()) return null

        var t = splitPipeList(raw).firstOrNull() ?: return null

        // Remove linguistic / usage notes in parentheses, e.g. "(subj.)", "(coll.)"

        t = t.replace(PAREN_NOTE_REGEX, "").replace(WHITESPACE_REGEX, " ").trim()

        if (t.length > 32) t = t.take(31) + "…"

        return t.takeIf { it.isNotEmpty() }

    }



    private fun ensureDbOpen(context: Context) {

        if (db != null) return

        val dbFile = installDbIfNeeded(context)

        val opened = SQLiteDatabase.openDatabase(

            dbFile.absolutePath,

            null,

            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,

        )

        db = opened

        Timber.d("CE dict opened: %s", dbFile.absolutePath)

    }



    private fun installDbIfNeeded(context: Context): File {

        val dir = File(context.noBackupFilesDir, DB_DIR).also { it.mkdirs() }

        val out = File(dir, DB_NAME)

        val rev = File(dir, "cedict.revision")

        val installedRev = rev.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()

        if (out.isFile && out.length() > 0L && installedRev == ASSET_REVISION) return out

        db?.close()
        db = null
        senseShortCache.evictAll()
        existsCache.evictAll()
        segmentCache.evictAll()

        context.assets.open(ASSET_PATH).use { input ->

            FileOutputStream(out).use { output ->

                input.copyTo(output)

            }

        }

        rev.writeText(ASSET_REVISION.toString())

        return out

    }



    private val PAREN_NOTE_REGEX = Regex("\\([^)]*\\)")

    private val WHITESPACE_REGEX = Regex("\\s+")

}

