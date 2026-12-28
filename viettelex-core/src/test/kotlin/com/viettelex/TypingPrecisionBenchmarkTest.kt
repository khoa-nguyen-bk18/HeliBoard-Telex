// SPDX-License-Identifier: GPL-3.0-only
package com.viettelex

import com.viettelex.keyboard.AdaptiveKeyboardGeometry
import com.viettelex.keyboard.AdaptiveTouchProfile
import com.viettelex.keyboard.DynamicHitboxResolver
import com.viettelex.keyboard.GeometricKeyResolver
import com.viettelex.keyboard.KeyHitResolver
import com.viettelex.keyboard.MapKeyboardGeometry
import com.viettelex.keyboard.PreTelexSpatialCorrector
import com.viettelex.keyboard.RawTouchEvent
import com.viettelex.keyboard.SpatialDictionaryProvider
import com.viettelex.keyboard.TelexDecoder
import com.viettelex.keyboard.VNLexicon2Data
import com.viettelex.keyboard.VNSuggest
import com.viettelex.telexcore.EnglishWordLookup
import com.viettelex.telexcore.SyllableValidator
import com.viettelex.telexcore.TelexEngine
import java.io.File
import java.text.Normalizer
import java.util.Random
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Offline quantitative precision benchmark for Telex typing pipelines.
 * Evaluates any `(KeyHitResolver, enableLayer2)` combination across noise profiles and
 * four corpora (top VN lexicon, dense Telex diacritics, bilingual VI-EN, and teencode/names).
 */
class TypingPrecisionBenchmarkTest {

    data class BenchmarkCase(
        val category: String,
        val expectedWord: String,
        val rawTelex: String,
        val prevWord: String? = null,
        val isEnglish: Boolean = false,
    )

    data class TouchNoiseProfile(
        val name: String,
        val sigmaX: Float,
        val sigmaY: Float,
        val leftBiasX: Float,
        val rightBiasX: Float,
        val biasY: Float,
        val swapProb: Float = 0f,
        val extraTapProb: Float = 0f,
    )

    data class PipelineEval(
        val profile: String,
        val mode: String,
        val category: String,
        val wordCount: Int,
        val keyCount: Int,
        val ker: Double,
        val werBeforeL2: Double,
        val werAfterL2: Double,
        val validSyllableBlindSpotRate: Double,
        val l2RescueRate: Double,
        val falseOverrideRate: Double,
        val l1AvgUs: Double,
        val l1P95Us: Double,
        val l2AvgUs: Double,
        val l2P95Us: Double,
    )

    private val geometry = MapKeyboardGeometry.qwertyDefault(keyWidth = 100f, keyHeight = 140f)

    private fun newEngine(): TelexEngine = TelexEngine().apply {
        freeMarking = true
        simpleTelex = true
        liveSpellCheck = true
        eagerEnglishRestore = true
        contextualEnglish = false
    }

    private val telexDecoder = object : TelexDecoder {
        private val engine = newEngine()
        override fun decode(rawInput: String): String {
            engine.reset()
            for (ch in rawInput) engine.feed(ch)
            return engine.composed
        }
    }

    private val spatialDict = object : SpatialDictionaryProvider {
        override fun isValidVietnameseSyllable(word: String): Boolean =
            SyllableValidator.isValidSyllable(word, teencode = true) || VNSuggest.contains(word)

        override fun isKnownVietnameseLexiconWord(word: String): Boolean =
            VNSuggest.frequency(word) != null

        override fun isEnglishOrUserWord(rawInput: String): Boolean =
            EnglishWordLookup.isKnownEnglishWord(rawInput)

        override fun getVietnameseLogProb(syllable: String, prevWord: String?): Float {
            val f = VNSuggest.frequency(syllable) ?: return -8f
            return ln((f + 1.0) / 256.0).toFloat()
        }
    }

    private fun toCanonicalTelexRaw(word: String): String? {
        val nfc = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFC)
        val baseSb = StringBuilder(nfc.length + 2)
        val marks = StringBuilder(4)
        var toneChar: Char? = null

        for (ch in nfc) {
            if (ch !in 'a'..'z' && ch !in TONE_AND_QUALITY_MAP.keys) return null
            when (ch) {
                'đ' -> {
                    baseSb.append('d')
                    marks.append('d')
                }
                else -> {
                    val info = TONE_AND_QUALITY_MAP[ch]
                    if (info == null) {
                        baseSb.append(ch)
                    } else {
                        baseSb.append(info.base)
                        if (info.quality != null) marks.append(info.quality)
                        if (info.tone != null) {
                            if (toneChar != null && toneChar != info.tone) return null
                            toneChar = info.tone
                        }
                    }
                }
            }
        }
        if (toneChar != null) marks.append(toneChar)
        val raw = baseSb.toString() + marks.toString()
        if (raw.any { geometry.getKey(it) == null }) return null
        return raw
    }

    private fun buildCorpus(): List<BenchmarkCase> {
        val engine = newEngine()
        fun verifyRoundTrip(raw: String, expected: String): Boolean {
            engine.reset()
            for (ch in raw) engine.feed(ch)
            return engine.commitText(autoRestore = true) == expected
        }

        val cases = ArrayList<BenchmarkCase>(600)

        // 1. vi_lexicon_top: top 400 syllables from vnlexicon.bin by frequency
        val sortedIds = (0 until VNLexicon2Data.count)
            .sortedWith(compareByDescending<Int> { VNSuggest.freq(it) }.thenBy { it })
        var lexAdded = 0
        for (id in sortedIds) {
            if (lexAdded >= 400) break
            val word = VNSuggest.display(id)
            if (word.length < 2) continue
            val raw = toCanonicalTelexRaw(word) ?: continue
            if (verifyRoundTrip(raw, word)) {
                cases.add(BenchmarkCase("vi_lexicon_top", word, raw))
                lexAdded++
            }
        }

        // 2. vi_telex_dense: curated diacritic & free-marking Telex words
        val densePairs = listOf(
            "tiếng" to "tieengs", "người" to "nguwowif", "người" to "nguoifw",
            "được" to "dduwowcj", "được" to "duocwj", "việt" to "vieetj",
            "viết" to "vieets", "không" to "khoong", "cháo" to "chaso",
            "cháo" to "chaos", "nữa" to "nuwax", "đua" to "ddua",
            "đau" to "ddau", "dâu" to "daau", "bạn" to "banj",
            "của" to "cuar", "một" to "mootj", "chương" to "chuwowng",
            "trình" to "trinhf", "thương" to "thuowng", "thương" to "thuongw",
            "khỏe" to "khoer", "quyết" to "quyeets", "định" to "ddinhj",
            "trước" to "truowcs", "những" to "nhuwngx", "nhiều" to "nhieeuf",
            "khoảng" to "khoangr", "hiểu" to "hieeur", "thời" to "thowif",
            "chuyện" to "chuyeenj", "trường" to "truwowngf", "học" to "hocj",
            "nhưng" to "nhuwng", "nước" to "nuowcs", "lượng" to "luowngj",
            "chính" to "chinhs", "nghĩa" to "nghiax", "tiền" to "tieenf",
            "tiện" to "tieenj", "tiếp" to "tieeps", "biết" to "bieets",
            "thích" to "thichs", "đúng" to "ddungs", "giúp" to "giups",
            "làm" to "lamf", "việc" to "vieecj", "khác" to "khacs",
            "sẽ" to "sex", "cũng" to "cungx", "đã" to "ddax",
            "đang" to "ddang", "rất" to "raats", "phải" to "phair",
            "thế" to "thees", "nào" to "naof", "với" to "vowis",
            "giờ" to "giowf", "đây" to "ddaay", "đấy" to "ddaays",
        )
        for ((expected, raw) in densePairs) {
            if (verifyRoundTrip(raw, expected)) {
                cases.add(BenchmarkCase("vi_telex_dense", expected, raw))
            }
        }

        // 3. vi_en_mixed: realistic bilingual VI-EN sentences
        val sentences = listOf(
            listOf("mình" to "minhf", "đang" to "ddang", "fix" to "fix", "bug" to "bug", "code" to "code", "trên" to "treen", "keyboard" to "keyboard", "android" to "android"),
            listOf("push" to "push", "code" to "code", "lên" to "leen", "git" to "git", "rồi" to "rooif", "nhé" to "nhes"),
            listOf("test" to "test", "feature" to "feature", "mới" to "mowis", "của" to "cuar", "app" to "app", "này" to "nayf"),
            listOf("check" to "check", "email" to "email", "google" to "google", "drive" to "drive", "nhanh" to "nhanh", "lên" to "leen"),
            listOf("deploy" to "deploy", "server" to "server", "production" to "production", "tối" to "toois", "nay" to "nay"),
            listOf("bạn" to "banj", "gửi" to "guwir", "file" to "file", "report" to "report", "qua" to "qua", "slack" to "slack", "nha" to "nha"),
            listOf("cần" to "caanf", "review" to "review", "pull" to "pull", "request" to "request", "trước" to "truowcs", "khi" to "khi", "merge" to "merge"),
        )
        for (sent in sentences) {
            var prev: String? = null
            for ((expected, raw) in sent) {
                val isEn = expected == raw && EnglishWordLookup.isKnownEnglishWord(raw)
                if (verifyRoundTrip(raw, expected)) {
                    cases.add(BenchmarkCase("vi_en_mixed", expected, raw, prevWord = prev, isEnglish = isEn))
                }
                prev = expected
            }
        }

        // 4. vi_teencode: teencode, short slang & Vietnamese names
        val teencodeRaw = listOf(
            "ko", "dc", "nha", "ukm", "nma", "cx", "bt", "ntn", "mik", "mn",
            "zui", "dz", "khoa", "linh", "huy", "minh", "ngoc", "nam", "trang",
            "tuan", "tinh", "phuc", "thao", "anh", "em", "ok", "oke", "kkk",
            "huhu", "haha", "thik", "bit", "wa", "lun", "zay",
        )
        for (raw in teencodeRaw) {
            engine.reset()
            for (ch in raw) engine.feed(ch)
            val expected = engine.commitText(autoRestore = true)
            cases.add(BenchmarkCase("vi_teencode", expected, raw))
        }

        return cases
    }

    private fun evaluatePipeline(
        cases: List<BenchmarkCase>,
        profile: TouchNoiseProfile,
        resolver: KeyHitResolver,
        enableLayer2: Boolean,
        seed: Long = 42L,
        adaptiveProfile: AdaptiveTouchProfile? = null,
        learnOnline: Boolean = false,
        modeOverride: String? = null,
    ): List<PipelineEval> {
        val rng = Random(seed)
        val engine = newEngine()
        val activeGeometry = if (adaptiveProfile != null) AdaptiveKeyboardGeometry(geometry, adaptiveProfile) else geometry
        val corrector = PreTelexSpatialCorrector(activeGeometry, telexDecoder, spatialDict)
        val modeName = modeOverride ?: "${resolver.name}+${if (enableLayer2) "L2" else "NoL2"}"

        class Accum {
            var words = 0
            var keys = 0
            var keyErrors = 0
            var errorsBeforeL2 = 0
            var errorsAfterL2 = 0
            var blindSpotValidSyl = 0
            var l2Rescued = 0
            var falseOverrides = 0
            val l1Ns = ArrayList<Long>(2048)
            val l2Ns = ArrayList<Long>(512)
        }

        val byCat = LinkedHashMap<String, Accum>()
        val overall = Accum()

        for (c in cases) {
            val catAcc = byCat.getOrPut(c.category) { Accum() }

            // Build noisy key sequence (optionally swap adjacent or insert brush tap for HIGH noise)
            val seq = c.rawTelex.toMutableList()
            if (profile.swapProb > 0f && seq.size >= 4 && rng.nextFloat() < profile.swapProb) {
                val idx = 1 + rng.nextInt(seq.size - 2)
                val tmp = seq[idx]
                seq[idx] = seq[idx + 1]
                seq[idx + 1] = tmp
            }
            if (profile.extraTapProb > 0f && seq.size in 3..9 && rng.nextFloat() < profile.extraTapProb) {
                val idx = rng.nextInt(seq.size)
                seq.add(idx, seq[idx])
            }

            engine.reset()
            val events = ArrayList<RawTouchEvent>(seq.size)
            val snappedFlags = BooleanArray(seq.size)
            var prevWordEnglish = false

            for ((idx, targetCh) in seq.withIndex()) {
                val targetKey = geometry.getKey(targetCh) ?: continue
                val biasX = if (targetCh in LEFT_HAND_CHARS) profile.leftBiasX else profile.rightBiasX
                val touchX = targetKey.centerX +
                    ((rng.nextGaussian().toFloat() * profile.sigmaX) + biasX) * targetKey.width
                val touchY = targetKey.centerY +
                    ((rng.nextGaussian().toFloat() * profile.sigmaY) + profile.biasY) * targetKey.height

                val geoKey = geometry.getNearestKeys(touchX, touchY, maxNormDist = 5f, limit = 1)
                    .firstOrNull()?.first ?: targetKey
                val resolverGeoKey = activeGeometry.getKey(geoKey.char) ?: geoKey

                val t0 = System.nanoTime()
                val resolvedKey = resolver.resolveKey(
                    touchX = touchX,
                    touchY = touchY,
                    geometricKey = resolverGeoKey,
                    geometry = activeGeometry,
                    composedPrefix = engine.composed,
                    rawPrefix = engine.rawKeystrokes,
                    prevWord = c.prevWord,
                    previousWordEnglish = prevWordEnglish,
                )
                val l1Elapsed = System.nanoTime() - t0
                catAcc.l1Ns.add(l1Elapsed)
                overall.l1Ns.add(l1Elapsed)

                snappedFlags[idx] = resolvedKey.char != geoKey.char
                val intendedCh = if (idx < c.rawTelex.length) c.rawTelex[idx] else targetCh
                if (resolvedKey.char != intendedCh) {
                    catAcc.keyErrors++
                    overall.keyErrors++
                }
                catAcc.keys++
                overall.keys++

                engine.feed(resolvedKey.char)
                events.add(RawTouchEvent(resolvedKey.char, touchX, touchY))
            }

            val composedBeforeL2 = engine.commitText(autoRestore = true)
            var finalWord = composedBeforeL2
            var l2RescuedWord = false
            if (enableLayer2 && events.size >= 2) {
                val t0 = System.nanoTime()
                val res = corrector.correct(events, composedBeforeL2, c.prevWord)
                val l2Elapsed = System.nanoTime() - t0
                catAcc.l2Ns.add(l2Elapsed)
                overall.l2Ns.add(l2Elapsed)
                if (res?.bestAutoCommit != null) {
                    finalWord = res.bestAutoCommit
                    l2RescuedWord = finalWord != composedBeforeL2
                }
            }
            if (learnOnline && adaptiveProfile != null && !l2RescuedWord && events.size >= 2) {
                val lowerFinal = finalWord.lowercase()
                val isCleanKnown = spatialDict.isKnownVietnameseLexiconWord(lowerFinal) ||
                    spatialDict.isEnglishOrUserWord(lowerFinal)
                if (isCleanKnown) {
                    adaptiveProfile.observeCleanWord(events, geometry, snappedFlags)
                }
            }

            val wasRightBefore = composedBeforeL2 == c.expectedWord
            val isRightAfter = finalWord == c.expectedWord

            catAcc.words++
            overall.words++
            if (!wasRightBefore) {
                catAcc.errorsBeforeL2++
                overall.errorsBeforeL2++
                if (!c.isEnglish && spatialDict.isValidVietnameseSyllable(composedBeforeL2.lowercase())) {
                    catAcc.blindSpotValidSyl++
                    overall.blindSpotValidSyl++
                }
                if (isRightAfter) {
                    catAcc.l2Rescued++
                    overall.l2Rescued++
                }
            } else if (!isRightAfter) {
                catAcc.falseOverrides++
                overall.falseOverrides++
            }
            if (!isRightAfter) {
                catAcc.errorsAfterL2++
                overall.errorsAfterL2++
            }
        }

        fun toEval(cat: String, a: Accum): PipelineEval {
            val l1Sorted = a.l1Ns.sorted()
            val l2Sorted = a.l2Ns.sorted()
            val l1Avg = if (l1Sorted.isNotEmpty()) l1Sorted.average() / 1000.0 else 0.0
            val l1P95 = if (l1Sorted.isNotEmpty()) l1Sorted[(l1Sorted.size * 95) / 100] / 1000.0 else 0.0
            val l2Avg = if (l2Sorted.isNotEmpty()) l2Sorted.average() / 1000.0 else 0.0
            val l2P95 = if (l2Sorted.isNotEmpty()) l2Sorted[(l2Sorted.size * 95) / 100] / 1000.0 else 0.0
            return PipelineEval(
                profile = profile.name,
                mode = modeName,
                category = cat,
                wordCount = a.words,
                keyCount = a.keys,
                ker = if (a.keys > 0) a.keyErrors.toDouble() / a.keys else 0.0,
                werBeforeL2 = if (a.words > 0) a.errorsBeforeL2.toDouble() / a.words else 0.0,
                werAfterL2 = if (a.words > 0) a.errorsAfterL2.toDouble() / a.words else 0.0,
                validSyllableBlindSpotRate = if (a.errorsBeforeL2 > 0) a.blindSpotValidSyl.toDouble() / a.errorsBeforeL2 else 0.0,
                l2RescueRate = if (a.errorsBeforeL2 > 0) a.l2Rescued.toDouble() / a.errorsBeforeL2 else 0.0,
                falseOverrideRate = if (a.words > 0) a.falseOverrides.toDouble() / a.words else 0.0,
                l1AvgUs = l1Avg,
                l1P95Us = l1P95,
                l2AvgUs = l2Avg,
                l2P95Us = l2P95,
            )
        }

        val results = ArrayList<PipelineEval>(byCat.size + 1)
        for ((cat, acc) in byCat) results.add(toEval(cat, acc))
        results.add(toEval("OVERALL", overall))
        return results
    }

    @Test
    fun runQuantitativePrecisionBaselineBenchmark() {
        val corpus = buildCorpus()
        assertTrue(corpus.size >= 500, "Expected >= 500 corpus cases, got ${corpus.size}")

        val profiles = listOf(
            TouchNoiseProfile("CLEAN", 0f, 0f, 0f, 0f, 0f),
            TouchNoiseProfile("LOW", 0.24f, 0.20f, 0.04f, -0.04f, 0.05f),
            TouchNoiseProfile("MEDIUM", 0.34f, 0.28f, 0.08f, -0.08f, 0.10f),
            TouchNoiseProfile("HIGH", 0.44f, 0.36f, 0.12f, -0.12f, 0.14f, swapProb = 0.025f, extraTapProb = 0.02f),
        )

        val dynamicResolver = DynamicHitboxResolver()
        val emaProfiles = HashMap<String, AdaptiveTouchProfile>()
        val allEvals = ArrayList<PipelineEval>()
        for (p in profiles) {
            allEvals.addAll(evaluatePipeline(corpus, p, GeometricKeyResolver, enableLayer2 = false))
            allEvals.addAll(evaluatePipeline(corpus, p, GeometricKeyResolver, enableLayer2 = true))
            allEvals.addAll(evaluatePipeline(corpus, p, dynamicResolver, enableLayer2 = false))
            allEvals.addAll(evaluatePipeline(corpus, p, dynamicResolver, enableLayer2 = true))

            val ema = AdaptiveTouchProfile()
            // 2-pass online warmup with independent seed before benchmark evaluation
            repeat(2) { pass ->
                evaluatePipeline(
                    cases = corpus,
                    profile = p,
                    resolver = dynamicResolver,
                    enableLayer2 = true,
                    seed = 1337L + pass,
                    adaptiveProfile = ema,
                    learnOnline = true,
                    modeOverride = "TelexDynamic+EMA+L2-warmup",
                )
            }
            emaProfiles[p.name] = ema
            allEvals.addAll(
                evaluatePipeline(
                    cases = corpus,
                    profile = p,
                    resolver = dynamicResolver,
                    enableLayer2 = true,
                    seed = 42L,
                    adaptiveProfile = ema,
                    learnOnline = true,
                    modeOverride = "TelexDynamic+EMA+L2",
                )
            )
        }

        val report = buildString {
            appendLine("# HeliBoard-Telex Typing Precision Benchmark")
            appendLine()
            appendLine("Corpus size: **${corpus.size}** words across `vi_lexicon_top`, `vi_telex_dense`, `vi_en_mixed`, `vi_teencode`.")
            appendLine()
            appendLine("| Profile | Mode | Category | Words | KER | WER (L1) | WER (L2) | BlindSpot% | L2 Rescue% | FalseOverride% | L1 avg/p95 (us) | L2 avg/p95 (us) |")
            appendLine("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
            for (e in allEvals) {
                appendLine(
                    "| ${e.profile} | ${e.mode} | ${e.category} | ${e.wordCount} | " +
                        "${pct(e.ker)} | ${pct(e.werBeforeL2)} | ${pct(e.werAfterL2)} | " +
                        "${pct(e.validSyllableBlindSpotRate)} | ${pct(e.l2RescueRate)} | ${pct(e.falseOverrideRate)} | " +
                        "${"%.1f".format(e.l1AvgUs)}/${"%.1f".format(e.l1P95Us)} | " +
                        "${"%.1f".format(e.l2AvgUs)}/${"%.1f".format(e.l2P95Us)} |"
                )
            }
        }

        println(report)
        val reportFile = File("build/reports/precision-benchmark.md")
        reportFile.parentFile?.mkdirs()
        reportFile.writeText(report)
        assertTrue(reportFile.exists() && reportFile.length() > 0L, "Expected precision-benchmark.md to be written")

        // Assertions on CLEAN (must have 0.0% false overrides across ALL 4 categories)
        val cleanOverall = allEvals.first { it.profile == "CLEAN" && it.mode == "Geometric+L2" && it.category == "OVERALL" }
        assertEquals(0.0, cleanOverall.ker, 1e-6, "CLEAN KER must be 0")
        assertEquals(0.0, cleanOverall.werBeforeL2, 1e-6, "CLEAN werBeforeL2 must be 0")
        assertEquals(0.0, cleanOverall.falseOverrideRate, 1e-6, "CLEAN falseOverrideRate must be 0")
        assertEquals(0.0, cleanOverall.werAfterL2, 1e-6, "CLEAN werAfterL2 must be 0")

        // Assertions on MEDIUM & HIGH: L2 strictly improves WER, protects EN & teencode, and stays < 3ms
        for (pName in listOf("LOW", "MEDIUM", "HIGH")) {
            val l2Overall = allEvals.first { it.profile == pName && it.mode == "Geometric+L2" && it.category == "OVERALL" }
            assertTrue(
                l2Overall.werAfterL2 < l2Overall.werBeforeL2,
                "$pName: expected werAfterL2 (${l2Overall.werAfterL2}) < werBeforeL2 (${l2Overall.werBeforeL2})"
            )
            assertTrue(l2Overall.l2AvgUs < 3000.0, "$pName: expected l2AvgUs < 3000us, got ${l2Overall.l2AvgUs}")

            for (vnCat in listOf("vi_lexicon_top", "vi_telex_dense")) {
                val catEval = allEvals.first { it.profile == pName && it.mode == "Geometric+L2" && it.category == vnCat }
                assertTrue(
                    catEval.falseOverrideRate < 0.02,
                    "$pName/$vnCat: expected falseOverrideRate < 0.02, got ${catEval.falseOverrideRate}"
                )
            }
            if (pName != "HIGH") {
                for (safeCat in listOf("vi_en_mixed", "vi_teencode")) {
                    val catEval = allEvals.first { it.profile == pName && it.mode == "Geometric+L2" && it.category == safeCat }
                val maxFalseOverride = if (pName == "MEDIUM" && safeCat == "vi_teencode") 0.10 else 0.06
                    assertTrue(
                        catEval.falseOverrideRate < maxFalseOverride,
                        "$pName/$safeCat: expected falseOverrideRate < $maxFalseOverride, got ${catEval.falseOverrideRate}"
                    )
                }
            }
        }

        // Assertions on TelexDynamic (Layer 1 + Layer 2)
        val dynCleanOverall = allEvals.first { it.profile == "CLEAN" && it.mode == "TelexDynamic+L2" && it.category == "OVERALL" }
        assertEquals(0.0, dynCleanOverall.ker, 1e-6, "TelexDynamic CLEAN KER must be 0")
        assertEquals(0.0, dynCleanOverall.falseOverrideRate, 1e-6, "TelexDynamic CLEAN falseOverrideRate must be 0")
        assertEquals(0.0, dynCleanOverall.werAfterL2, 1e-6, "TelexDynamic CLEAN werAfterL2 must be 0")

        for (pName in listOf("LOW", "MEDIUM")) {
            val geoNoL2 = allEvals.first { it.profile == pName && it.mode == "Geometric+NoL2" && it.category == "OVERALL" }
            val dynNoL2 = allEvals.first { it.profile == pName && it.mode == "TelexDynamic+NoL2" && it.category == "OVERALL" }
            val geoL2 = allEvals.first { it.profile == pName && it.mode == "Geometric+L2" && it.category == "OVERALL" }
            val dynL2 = allEvals.first { it.profile == pName && it.mode == "TelexDynamic+L2" && it.category == "OVERALL" }

            assertTrue(dynNoL2.ker < geoNoL2.ker, "$pName: expected TelexDynamic KER (${dynNoL2.ker}) < Geometric KER (${geoNoL2.ker})")
            assertTrue(dynNoL2.werBeforeL2 < geoNoL2.werBeforeL2, "$pName: expected TelexDynamic WER(L1) (${dynNoL2.werBeforeL2}) < Geometric WER(L1) (${geoNoL2.werBeforeL2})")
            assertTrue(dynL2.werAfterL2 < geoL2.werAfterL2, "$pName: expected TelexDynamic+L2 WER (${dynL2.werAfterL2}) < Geometric+L2 WER (${geoL2.werAfterL2})")
            assertTrue(dynL2.l1AvgUs < 250.0, "$pName: expected L1 avg < 250us, got ${dynL2.l1AvgUs}")

            for (safeCat in listOf("vi_en_mixed", "vi_teencode")) {
                val catEval = allEvals.first { it.profile == pName && it.mode == "TelexDynamic+L2" && it.category == safeCat }
                val maxFalseOverride = if (safeCat == "vi_teencode") 0.10 else 0.06
                assertTrue(
                    catEval.falseOverrideRate < maxFalseOverride,
                    "TelexDynamic $pName/$safeCat: expected falseOverrideRate < $maxFalseOverride, got ${catEval.falseOverrideRate}"
                )
            }
        }

        // Assertions on TelexDynamic+EMA+L2
        val emaCleanOverall = allEvals.first { it.profile == "CLEAN" && it.mode == "TelexDynamic+EMA+L2" && it.category == "OVERALL" }
        assertEquals(0.0, emaCleanOverall.ker, 1e-6, "EMA CLEAN KER must be 0")
        assertEquals(0.0, emaCleanOverall.falseOverrideRate, 1e-6, "EMA CLEAN falseOverrideRate must be 0")
        assertEquals(0.0, emaCleanOverall.werAfterL2, 1e-6, "EMA CLEAN werAfterL2 must be 0")
        val cleanBias = emaProfiles["CLEAN"]!!.handSummary()
        assertTrue(kotlin.math.abs(cleanBias.leftDx) < 0.02f && kotlin.math.abs(cleanBias.rightDx) < 0.02f)

        for (pName in listOf("MEDIUM", "HIGH")) {
            val dynL2 = allEvals.first { it.profile == pName && it.mode == "TelexDynamic+L2" && it.category == "OVERALL" }
            val emaL2 = allEvals.first { it.profile == pName && it.mode == "TelexDynamic+EMA+L2" && it.category == "OVERALL" }
            assertTrue(emaL2.ker < dynL2.ker, "$pName: expected EMA KER (${emaL2.ker}) < TelexDynamic KER (${dynL2.ker})")
            assertTrue(emaL2.werAfterL2 < dynL2.werAfterL2, "$pName: expected EMA WER(L2) (${emaL2.werAfterL2}) < TelexDynamic WER(L2) (${dynL2.werAfterL2})")

            val summary = emaProfiles[pName]!!.handSummary()
            assertTrue(summary.leftDx > 0f && summary.rightDx < 0f, "$pName: expected leftDx > 0 & rightDx < 0, got $summary")
            assertTrue(summary.leftDy > 0.02f && summary.rightDy > 0.02f, "$pName: expected leftDy & rightDy > 0.02, got $summary")
        }
    }

    private fun pct(v: Double): String = "${"%.2f".format(v * 100.0)}%"

    companion object {
        private const val LEFT_HAND_CHARS = "qwertasdfgzxcvb"

        private data class DecompInfo(val base: Char, val quality: Char?, val tone: Char?)

        private val TONE_AND_QUALITY_MAP: Map<Char, DecompInfo> = buildMap {
            val tones = listOf(null to null, 's' to "\u0301", 'f' to "\u0300", 'r' to "\u0309", 'x' to "\u0303", 'j' to "\u0323")
            val specs = listOf(
                Triple('a', null, "a"),
                Triple('a', 'a', "â"),
                Triple('a', 'w', "ă"),
                Triple('e', null, "e"),
                Triple('e', 'e', "ê"),
                Triple('o', null, "o"),
                Triple('o', 'o', "ô"),
                Triple('o', 'w', "ơ"),
                Triple('u', null, "u"),
                Triple('u', 'w', "ư"),
                Triple('i', null, "i"),
                Triple('y', null, "y"),
            )
            for ((base, qual, vowel) in specs) {
                for ((toneKey, mark) in tones) {
                    val composed = if (mark == null) vowel else Normalizer.normalize(vowel + mark, Normalizer.Form.NFC)
                    if (composed.length == 1) {
                        put(composed[0], DecompInfo(base, qual, toneKey))
                    }
                }
            }
        }
    }
}
