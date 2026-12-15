package com.childsafety.engine.ai

import com.childsafety.engine.core.crypto.FamilyBackup
import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.dns.DnsPacket
import com.childsafety.engine.keyboard.glide.GlideDecoder
import com.childsafety.engine.keyboard.suggest.Proximity
import com.childsafety.engine.keyboard.suggest.Suggester
import com.childsafety.engine.keyboard.suggest.WordList
import com.childsafety.engine.nativebridge.SafeFrameNative
import com.childsafety.engine.policy.MaskMerge
import com.childsafety.engine.text.LexiconTextRiskClassifier
import com.childsafety.engine.text.TextNormalizer
import org.junit.After
import org.junit.Assume
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * Verifies exact Kotlin <-> Rust JNI parity across every ported SafeFrame subsystem and prints
 * apples-to-apples warmed-up A/B latency measurements (original Kotlin vs Rust native engine).
 */
class RustParityAndSpeedBenchmarkTest {

    @After
    fun restoreNative() {
        SafeFrameNative.bypassForBenchmark = false
    }

    @Test
    fun rustNativeEngineLoadsAndMatchesKotlinExactlyAndBenchmarks() {
        // 3.6.0: without the host library (no cargo on the machine) the test is skipped, not failed;
        // CI builds the library first and runs it with -Psafeframe.requireNative=true semantics via
        // the system property below, so a silently missing library cannot pass there.
        if (System.getProperty("safeframe.requireNative") == "true") {
            assertTrue("SafeFrameNative must be loaded (safeframe.requireNative=true)", SafeFrameNative.isAvailable)
        }
        Assume.assumeTrue("host safeframe_native library not built (cargo missing)", SafeFrameNative.isAvailable)

        val rng = Random(2026)

        // 1. TilePack (320x320 ARGB -> direct CHW FloatBuffer)
        val size = 320
        val pixels = IntArray(size * size) {
            (0xFF shl 24) or (rng.nextInt(256) shl 16) or (rng.nextInt(256) shl 8) or rng.nextInt(256)
        }
        val lut = FloatArray(256) { it * (1.0f / 255.0f) }
        val rRow = FloatArray(size); val gRow = FloatArray(size); val bRow = FloatArray(size)
        val bufKt = ByteBuffer.allocateDirect(3 * size * size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val bufRs = ByteBuffer.allocateDirect(3 * size * size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        SafeFrameNative.bypassForBenchmark = true
        TilePack.pack(pixels, size, size, 0, 0, size, bufKt, lut, rRow, gRow, bRow)
        SafeFrameNative.bypassForBenchmark = false
        TilePack.pack(pixels, size, size, 0, 0, size, bufRs, lut, rRow, gRow, bRow)
        for (i in 0 until 3 * size * size) {
            assertEquals("TilePack bit diff at $i", bufKt.get(i).toRawBits(), bufRs.get(i).toRawBits())
        }

        // 2. SkinTone + EdgeDensity + Halo parity
        val skinPx = IntArray(320 * 320) {
            val r = (210 + rng.nextInt(-10, 11)).coerceIn(0, 255)
            val g = (155 + rng.nextInt(-10, 11)).coerceIn(0, 255)
            val b = (120 + rng.nextInt(-10, 11)).coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        for (rule in listOf(SkinTone.RULE_STRICT, SkinTone.RULE_FAIR, SkinTone.RULE_SKIN)) {
            SafeFrameNative.bypassForBenchmark = true
            val ktR = SkinTone.ratioFor(rule, skinPx, 320, 40, 40, 200, 200)
            val ktS = SkinTone.spread(skinPx, 320, 40, 40, 200, 200)
            val ktE = EdgeDensity.ratio(skinPx, 320, 40, 40, 200, 200)
            val ktH = FloatArray(3); SkinTone.haloFor(rule, skinPx, 320, 320, 80, 80, 200, 200, ktH)

            SafeFrameNative.bypassForBenchmark = false
            val rsR = SkinTone.ratioFor(rule, skinPx, 320, 40, 40, 200, 200)
            val rsS = SkinTone.spread(skinPx, 320, 40, 40, 200, 200)
            val rsE = EdgeDensity.ratio(skinPx, 320, 40, 40, 200, 200)
            val rsH = FloatArray(3); SkinTone.haloFor(rule, skinPx, 320, 320, 80, 80, 200, 200, rsH)

            assertEquals("skin ratio rule=$rule", ktR, rsR, 1e-6f)
            assertEquals("skin spread", ktS, rsS, 1e-6f)
            assertEquals("edge density", ktE, rsE, 1e-6f)
            assertArrayEquals("halo rule=$rule", ktH, rsH, 1e-6f)
        }

        // 3. collectLane (2100 anchors x 22 channels direct output buffer)
        val outBuf = ByteBuffer.allocateDirect(22 * 2100 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (a in 0 until 2100) {
            outBuf.put(a, 160f)
            outBuf.put(2100 + a, 160f)
            outBuf.put(2 * 2100 + a, 90f)
            outBuf.put(3 * 2100 + a, 90f)
            for (c in 0 until 18) outBuf.put((4 + c) * 2100 + a, rng.nextFloat() * 0.25f)
        }
        // Inject 12 real candidates + 3 faces
        for (k in 0 until 12) {
            val col = 50 + k * 150
            outBuf.put(col, 40f + k * 20f)
            outBuf.put(2100 + col, 60f + k * 15f)
            outBuf.put(2 * 2100 + col, 60f)
            outBuf.put(3 * 2100 + col, 60f)
            val cls = MaskRules.DETECTED_CLASSES[k % MaskRules.DETECTED_CLASSES.size]
            outBuf.put((4 + cls) * 2100 + col, 0.72f + (k % 3) * 0.05f)
        }
        outBuf.put((4 + 1) * 2100 + 25, 0.80f)
        outBuf.put((4 + 12) * 2100 + 800, 0.75f)

        val setRs = CandidateSet(256, 32)
        val counts = IntArray(2)
        assertTrue(
            SafeFrameNative.nativeCollectLane(
                0, outBuf, skinPx, 320, 320, 0, 0,
                0f, 0f, 1f, 1f, 1f, 1f, false, SkinTone.RULE_SKIN,
                setRs.score, setRs.l, setRs.t, setRs.r, setRs.b, setRs.cls, setRs.part,
                setRs.skin, setRs.haloTop, setRs.haloBottom, setRs.haloSide, setRs.spread, setRs.edge,
                setRs.faceL, setRs.faceT, setRs.faceR, setRs.faceB, counts
            )
        )
        assertEquals(12, counts[0])
        assertTrue(counts[1] >= 1)

        // 4. Greedy NMS parity
        val nCand = 120
        val sc = FloatArray(nCand) { rng.nextFloat() }
        val bl = FloatArray(nCand) { rng.nextFloat() * 0.7f }
        val bt = FloatArray(nCand) { rng.nextFloat() * 0.7f }
        val br = FloatArray(nCand) { i -> bl[i] + 0.05f + rng.nextFloat() * 0.25f }
        val bb = FloatArray(nCand) { i -> bt[i] + 0.05f + rng.nextFloat() * 0.25f }
        val grp = IntArray(nCand) { it % 7 }
        val ordKt = IntArray(nCand); val keepKt = IntArray(60)
        val ordRs = IntArray(nCand); val keepRs = IntArray(60)
        SafeFrameNative.bypassForBenchmark = true
        val kKt = DetectionMath.greedyNms(sc, bl, bt, br, bb, nCand, 0.45f, ordKt, keepKt, 60, grp)
        SafeFrameNative.bypassForBenchmark = false
        val kRs = DetectionMath.greedyNms(sc, bl, bt, br, bb, nCand, 0.45f, ordRs, keepRs, 60, grp)
        assertEquals(kKt, kRs)
        assertArrayEquals(keepKt.copyOf(kKt), keepRs.copyOf(kRs))

        // 5. MaskMerge parity
        val quads = FloatArray(40 * 4) { i ->
            val b = i / 4
            when (i % 4) {
                0 -> (b % 8) * 120f
                1 -> (b / 8) * 200f
                2 -> (b % 8) * 120f + 115f
                else -> (b / 8) * 200f + 185f
            }
        }
        SafeFrameNative.bypassForBenchmark = true
        val mgKt = MaskMerge.groupIndices(quads, 40, 28, 12, 1080 * 2400)
        SafeFrameNative.bypassForBenchmark = false
        val mgRs = MaskMerge.groupIndices(quads, 40, 28, 12, 1080 * 2400)
        assertEquals(mgKt.size, mgRs.size)
        for (i in mgKt.indices) assertArrayEquals(mgKt[i], mgRs[i])

        // 6. ChangeDetector parity
        val cdPixelsA = IntArray(64 * 36) { (0xFF shl 24) or (rng.nextInt(256) shl 16) or (rng.nextInt(256) shl 8) or rng.nextInt(256) }
        val cdPixelsB = cdPixelsA.copyOf().also { arr ->
            for (i in 0 until 200) arr[i] = arr[i] xor 0x001F1F1F
        }
        SafeFrameNative.bypassForBenchmark = true
        val cdKt = ChangeDetector()
        cdKt.evaluatePixels(cdPixelsA)
        val chKt = cdKt.evaluatePixels(cdPixelsB)
        val scoreKt = cdKt.lastScore
        val maskKt = cdKt.lastStrongBlockMask

        SafeFrameNative.bypassForBenchmark = false
        val cdRs = ChangeDetector()
        cdRs.evaluatePixels(cdPixelsA)
        val chRs = cdRs.evaluatePixels(cdPixelsB)
        assertEquals(chKt, chRs)
        assertEquals(scoreKt, cdRs.lastScore, 1e-5f)
        assertEquals(maskKt, cdRs.lastStrongBlockMask)
        cdRs.close()

        // 7. WireCrypto + FamilyBackup parity
        val seed = ByteArray(32) { it.toByte() }
        val key = ByteArray(32) { (it + 7).toByte() }
        val nonce = ByteArray(12) { (it + 3).toByte() }
        val header = WireCrypto.Header("fam", "dev", "id", 1761900000000L)
        val salt = ByteArray(16) { it.toByte() }
        val msg = "SafeFrame benchmark message payload with Hungarian accents: árvíztűrő tükörfúrógép".toByteArray()
        SafeFrameNative.bypassForBenchmark = true
        val skKt = WireCrypto.SigningKey(seed)
        val sigKt = skKt.sign(msg)
        val envKt = WireCrypto.seal(key, header, msg, nonce)
        val pbkdfKt = FamilyBackup.sealingKey("K7QM2XRA9DPV", 10_000, salt).key

        SafeFrameNative.bypassForBenchmark = false
        val skRs = WireCrypto.SigningKey(seed)
        val sigRs = skRs.sign(msg)
        val envRs = WireCrypto.seal(key, header, msg, nonce)
        val pbkdfRs = FamilyBackup.sealingKey("K7QM2XRA9DPV", 10_000, salt).key
        assertArrayEquals(skKt.publicKey, skRs.publicKey)
        assertArrayEquals(sigKt, sigRs)
        assertEquals(envKt.ct, envRs.ct)
        assertArrayEquals(pbkdfKt, pbkdfRs)

        // 8. TextRiskClassifier parity
        val classifier = LexiconTextRiskClassifier()
        val sampleTexts = listOf(
            "Szia, mikor jössz haza? Küldj képet a házi feladatról légyszi!",
            "Ne mondd el senkinek, ez a mi kis titkunk, küldj képet magadról",
            "te hüüülye vagy, a címem 1111 Budapest Kossuth utca 12, +36 30 123 4567",
            "k i l l   y o u r s e l f"
        )
        for (t in sampleTexts) {
            SafeFrameNative.bypassForBenchmark = true
            val ktA = classifier.classify(t)
            SafeFrameNative.bypassForBenchmark = false
            val rsA = classifier.classify(t)
            assertEquals("text risk mismatch for $t", ktA, rsA)
        }

        // 9. DNS packet parity
        val dnsPayload = ByteArray(48) { (it * 3).toByte() }
        val pktKt = ByteArray(128); val pktRs = ByteArray(128)
        SafeFrameNative.bypassForBenchmark = true
        val lKt = DnsPacket.build(pktKt, 0x0A000001, 53, 0x0A000002, 51234, dnsPayload, dnsPayload.size, 42)
        SafeFrameNative.bypassForBenchmark = false
        val lRs = DnsPacket.build(pktRs, 0x0A000001, 53, 0x0A000002, 51234, dnsPayload, dnsPayload.size, 42)
        assertEquals(lKt, lRs)
        assertArrayEquals(pktKt, pktRs)

        // -----------------------------------------------------------------------
        // Warmed-up A/B Benchmarks (Original Kotlin vs Rust Native Engine via JNI)
        // -----------------------------------------------------------------------
        fun benchUs(iters: Int, warmup: Int, block: () -> Unit): Double {
            repeat(warmup) { block() }
            val t0 = System.nanoTime()
            repeat(iters) { block() }
            return (System.nanoTime() - t0) / 1000.0 / iters
        }

        val rows = mutableListOf<String>()
        fun record(name: String, iters: Int, warmup: Int = 50, ktBlock: () -> Unit, rsBlock: () -> Unit) {
            SafeFrameNative.bypassForBenchmark = true
            val kt = benchUs(iters, warmup, ktBlock)
            SafeFrameNative.bypassForBenchmark = false
            val rs = benchUs(iters, warmup, rsBlock)
            val ratio = kt / rs.coerceAtLeast(0.001)
            rows += String.format("%-38s | Kotlin: %9.2f us | Rust: %9.2f us | Speedup: %6.2fx", name, kt, rs, ratio)
        }

        record("TilePack (320x320 ARGB -> CHW)", 500, 50,
            { TilePack.pack(pixels, size, size, 0, 0, size, bufKt, lut, rRow, gRow, bRow) },
            { TilePack.pack(pixels, size, size, 0, 0, size, bufRs, lut, rRow, gRow, bRow) }
        )

        val setBench = CandidateSet(256, 32)
        val nAnchors = 2100
        val classTh = FloatArray(18) { PreciseSpatialDetector.getPerClassThreshold(it) }
        val haloScratch = FloatArray(3)
        record("YOLOv8 collectLane (2100x11+skin/edge)", 400, 40,
            {
                // Reference Kotlin collectLane inner work on the exact same direct FloatBuffer
                setBench.clear()
                for (col in 0 until nAnchors) {
                    val fs = maxOf(outBuf.get(5 * nAnchors + col), outBuf.get(16 * nAnchors + col))
                    if (fs >= 0.25f && setBench.faceCount < 32) {
                        val cx = outBuf.get(col); val cy = outBuf.get(nAnchors + col)
                        val w = outBuf.get(2 * nAnchors + col); val h = outBuf.get(3 * nAnchors + col)
                        val l = ((cx - w / 2f) / 320f).coerceIn(0f, 1f); val t = ((cy - h / 2f) / 320f).coerceIn(0f, 1f)
                        val r = ((cx + w / 2f) / 320f).coerceIn(0f, 1f); val b = ((cy + h / 2f) / 320f).coerceIn(0f, 1f)
                        if (!setBench.hasFace(l, t, r, b, 0.5f)) {
                            val fi = setBench.faceCount++
                            setBench.faceL[fi] = l; setBench.faceT[fi] = t; setBench.faceR[fi] = r; setBench.faceB[fi] = b
                        }
                    }
                }
                for (col in 0 until nAnchors) {
                    var best = 0f; var cls = -1
                    for (c in MaskRules.DETECTED_CLASSES) {
                        val s = outBuf.get((4 + c) * nAnchors + col)
                        if (s > best) { best = s; cls = c }
                    }
                    if (cls == -1 || best < classTh[cls]) continue
                    val cx = outBuf.get(col); val cy = outBuf.get(nAnchors + col)
                    val w = outBuf.get(2 * nAnchors + col); val h = outBuf.get(3 * nAnchors + col)
                    val slot = setBench.candCount++
                    val x0 = (cx - w / 2f).toInt().coerceIn(0, 320); val y0 = (cy - h / 2f).toInt().coerceIn(0, 320)
                    val x1 = (cx + w / 2f).toInt().coerceIn(0, 320); val y1 = (cy + h / 2f).toInt().coerceIn(0, 320)
                    setBench.skin[slot] = SkinTone.ratioFor(SkinTone.RULE_SKIN, skinPx, 320, x0, y0, x1, y1)
                    setBench.spread[slot] = SkinTone.spread(skinPx, 320, x0, y0, x1, y1)
                    setBench.edge[slot] = EdgeDensity.ratio(skinPx, 320, x0, y0, x1, y1)
                    if (MaskRules.isCovered(cls)) SkinTone.haloFor(SkinTone.RULE_SKIN, skinPx, 320, 320, x0, y0, x1, y1, haloScratch)
                }
            },
            {
                SafeFrameNative.nativeCollectLane(
                    0, outBuf, skinPx, 320, 320, 0, 0,
                    0f, 0f, 1f, 1f, 1f, 1f, false, SkinTone.RULE_SKIN,
                    setBench.score, setBench.l, setBench.t, setBench.r, setBench.b, setBench.cls, setBench.part,
                    setBench.skin, setBench.haloTop, setBench.haloBottom, setBench.haloSide, setBench.spread, setBench.edge,
                    setBench.faceL, setBench.faceT, setBench.faceR, setBench.faceB, counts
                )
            }
        )

        // Proper steady-state ChangeDetector benchmark (same instance reused)
        SafeFrameNative.bypassForBenchmark = false
        val cdSteadyRs = ChangeDetector().also { it.evaluatePixels(cdPixelsA) }
        SafeFrameNative.bypassForBenchmark = true
        val cdSteadyKt = ChangeDetector().also { it.evaluatePixels(cdPixelsA) }
        record("ChangeDetector steady-state (per frame)", 3000, 200,
            { cdSteadyKt.evaluatePixels(cdPixelsB) },
            { cdSteadyRs.evaluatePixels(cdPixelsB) }
        )
        cdSteadyRs.close()

        record("GreedyNMS (120 candidates, grouped)", 2000, 100,
            { DetectionMath.greedyNms(sc, bl, bt, br, bb, nCand, 0.45f, ordKt, keepKt, 60, grp) },
            { DetectionMath.greedyNms(sc, bl, bt, br, bb, nCand, 0.45f, ordRs, keepRs, 60, grp) }
        )

        record("MaskMerge.groupIndices (40 boxes)", 1000, 100,
            { MaskMerge.groupIndices(quads, 40, 28, 12, 1080 * 2400) },
            { MaskMerge.groupIndices(quads, 40, 28, 12, 1080 * 2400) }
        )

        record("WireCrypto Ed25519 sign", 1000, 50,
            { skKt.sign(msg) },
            { skRs.sign(msg) }
        )
        record("WireCrypto Ed25519 verify", 1000, 50,
            { WireCrypto.verify(skKt.publicKey, msg, sigKt) },
            { WireCrypto.verify(skRs.publicKey, msg, sigRs) }
        )
        record("WireCrypto X25519 sharedSecret", 1000, 50,
            { WireCrypto.AgreementKey(seed).sharedSecret(WireCrypto.AgreementKey(key).publicKey) },
            { WireCrypto.AgreementKey(seed).sharedSecret(WireCrypto.AgreementKey(key).publicKey) }
        )
        record("WireCrypto ChaCha20-Poly1305 seal", 2000, 100,
            { WireCrypto.seal(key, header, msg, nonce) },
            { WireCrypto.seal(key, header, msg, nonce) }
        )
        record("FamilyBackup PBKDF2 (600,000 rounds)", 3, 1,
            { FamilyBackup.sealingKey("K7QM2XRA9DPV", 600_000, salt) },
            { FamilyBackup.sealingKey("K7QM2XRA9DPV", 600_000, salt) }
        )

        record("TextRiskClassifier (4 messages)", 1000, 100,
            { for (t in sampleTexts) classifier.classify(t) },
            { for (t in sampleTexts) classifier.classify(t) }
        )

        val suggester = Suggester(WordList("hu", emptyList(), emptyList()), null, Proximity.HU)
        record("Keyboard Suggester.distance (OSA)", 5000, 200,
            { suggester.distance("koszonom", "kosznom", 2.0) },
            { suggester.distance("koszonom", "kosznom", 2.0) }
        )

        val gxs = FloatArray(40) { it * 10f }; val gys = FloatArray(40) { (it % 7) * 15f }
        val ux = FloatArray(32); val uy = FloatArray(32)
        record("Keyboard GlideDecoder.resample", 3000, 100,
            { GlideDecoder.resample(gxs, gys, 40, ux, uy) },
            { GlideDecoder.resample(gxs, gys, 40, ux, uy) }
        )

        record("DnsPacket build + parse roundtrip", 5000, 200,
            {
                val len = DnsPacket.build(pktKt, 0x0A000001, 53, 0x0A000002, 51234, dnsPayload, dnsPayload.size, 42)
                DnsPacket.parse(pktKt, len)
            },
            {
                val len = DnsPacket.build(pktRs, 0x0A000001, 53, 0x0A000002, 51234, dnsPayload, dnsPayload.size, 42)
                DnsPacket.parse(pktRs, len)
            }
        )

        println("=== SAFEFRAME RUST vs KOTLIN BENCHMARK RESULTS ===")
        rows.forEach { println(it) }
        println("==================================================")
        System.getProperty("safeframe.benchOut")?.let { path ->
            val f = java.io.File(path)
            f.parentFile?.mkdirs()
            f.writeText(rows.joinToString("\n", postfix = "\n"))
        }
    }

    /**
     * 3.6.0: randomised differential parity (fixed seeds, so a failure always reproduces). Each
     * trial compares the Kotlin reference with the Rust path on fresh random inputs; the earlier
     * single-input checks could not catch a divergence that only shows on some layouts.
     */
    @Test
    fun randomisedDifferentialParity() {
        if (System.getProperty("safeframe.requireNative") == "true") {
            assertTrue("SafeFrameNative must be loaded (safeframe.requireNative=true)", SafeFrameNative.isAvailable)
        }
        Assume.assumeTrue("host safeframe_native library not built (cargo missing)", SafeFrameNative.isAvailable)
        val rng = Random(360)

        // Greedy NMS: random counts, overlaps and groups.
        repeat(200) { trial ->
            val n = 1 + rng.nextInt(150)
            val sc = FloatArray(n) { rng.nextFloat() }
            val bl = FloatArray(n) { rng.nextFloat() * 0.8f }
            val bt = FloatArray(n) { rng.nextFloat() * 0.8f }
            val br = FloatArray(n) { i -> bl[i] + 0.01f + rng.nextFloat() * 0.3f }
            val bb = FloatArray(n) { i -> bt[i] + 0.01f + rng.nextFloat() * 0.3f }
            val grp = if (rng.nextBoolean()) IntArray(n) { rng.nextInt(5) } else null
            val iou = 0.2f + rng.nextFloat() * 0.6f
            val maxKeep = 1 + rng.nextInt(80)
            val oK = IntArray(n); val kK = IntArray(maxKeep)
            val oR = IntArray(n); val kR = IntArray(maxKeep)
            SafeFrameNative.bypassForBenchmark = true
            val a = DetectionMath.greedyNms(sc, bl, bt, br, bb, n, iou, oK, kK, maxKeep, grp)
            SafeFrameNative.bypassForBenchmark = false
            val b = DetectionMath.greedyNms(sc, bl, bt, br, bb, n, iou, oR, kR, maxKeep, grp)
            assertEquals("nms count trial=$trial", a, b)
            assertArrayEquals("nms keep trial=$trial", kK.copyOf(a), kR.copyOf(b))
        }

        // MaskMerge.groupIndices: random plate layouts, caps and gaps.
        repeat(200) { trial ->
            val n = 1 + rng.nextInt(48)
            val quads = FloatArray(n * 4)
            for (i in 0 until n) {
                val l = rng.nextInt(1000).toFloat(); val t = rng.nextInt(2300).toFloat()
                quads[i * 4] = l; quads[i * 4 + 1] = t
                quads[i * 4 + 2] = l + 10 + rng.nextInt(400); quads[i * 4 + 3] = t + 10 + rng.nextInt(500)
            }
            val maxRegions = 1 + rng.nextInt(28)
            val gap = rng.nextInt(80)
            SafeFrameNative.bypassForBenchmark = true
            val gk = MaskMerge.groupIndices(quads, n, maxRegions, gap, 1080 * 2400)
            SafeFrameNative.bypassForBenchmark = false
            val gr = MaskMerge.groupIndices(quads, n, maxRegions, gap, 1080 * 2400)
            assertEquals("mask merge groups trial=$trial", gk.size, gr.size)
            for (i in gk.indices) assertArrayEquals("mask merge group $i trial=$trial", gk[i], gr[i])
        }

        // ChangeDetector over frame sequences with plates coming and going (exempt + lift cooldown):
        // the exact inputs the anti-flicker path depends on.
        val w = 64; val h = 36
        val kt = run { SafeFrameNative.bypassForBenchmark = true; ChangeDetector() }
        val rs = run { SafeFrameNative.bypassForBenchmark = false; ChangeDetector() }
        var frame = IntArray(w * h) { (0xFF shl 24) or (rng.nextInt(256) shl 16) or (rng.nextInt(256) shl 8) or rng.nextInt(256) }
        repeat(120) { step ->
            val next = frame.copyOf()
            val changes = rng.nextInt(400)
            for (k in 0 until changes) {
                val i = rng.nextInt(w * h)
                next[i] = (0xFF shl 24) or (rng.nextInt(256) shl 16) or (rng.nextInt(256) shl 8) or rng.nextInt(256)
            }
            val plates: FloatArray? = when (step % 7) {
                0 -> null
                1, 2 -> floatArrayOf(0.2f, 0.2f, 0.5f, 0.6f)
                3 -> floatArrayOf(0.2f, 0.2f, 0.5f, 0.6f, 0.6f, 0.1f, 0.9f, 0.3f)
                else -> if (rng.nextBoolean()) floatArrayOf(rng.nextFloat() * 0.5f, rng.nextFloat() * 0.5f, 0.6f, 0.9f) else null
            }
            // Same array instance for both: each detector rebuilds when the reference changes.
            kt.setExemptRegions(plates); rs.setExemptRegions(plates)
            SafeFrameNative.bypassForBenchmark = true
            val ck = kt.evaluatePixels(next)
            SafeFrameNative.bypassForBenchmark = false
            val cr = rs.evaluatePixels(next)
            assertEquals("changed step=$step", ck, cr)
            assertEquals("score step=$step", kt.lastScore, rs.lastScore, 1e-4f)
            assertEquals("changedShare step=$step", kt.lastChangedShare, rs.lastChangedShare, 1e-6f)
            assertEquals("strongShare step=$step", kt.lastStrongChangedShare, rs.lastStrongChangedShare, 1e-6f)
            assertEquals("strongMask step=$step", kt.lastStrongBlockMask, rs.lastStrongBlockMask)
            assertEquals("blank step=$step", kt.lastFrameBlank, rs.lastFrameBlank)
            frame = next
        }
        rs.close()
    }
}
