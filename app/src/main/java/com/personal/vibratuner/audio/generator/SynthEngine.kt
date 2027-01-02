package com.personal.vibratuner.audio.generator

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Полифонический DSP-движок генератора без щелчков и обрывов:
 * - 8 полифонических голосов с траекториями питча (экспоненциальное/S-погружение, слайд, подъём),
 *   агрессивными сабвуферными и клубными басовыми тембрами, а также синтезом индустриального гула
 *   трансформатора/оборудования;
 * - тяжёлая бочка с нижней границей 15 Гц, длинными саб-хвостами до 2.5 с и тёмным punch-режимом;
 * - тёмная низко-среднечастотная и стандартная перкуссия (снэйр/клэп, хэт/шейкер, 2 перкуссионных голоса);
 * - профилированный под каждый [Signal] непрерывный синтезатор ([DroneEngine]);
 * - sidechain-компрессор от бочки, ленточное эхо (отключаемое для SUB/LOW);
 * - DC-блокер, профилированный ФНЧ-потолок безопасности (24 дБ/окт до лимитера + 1-полюсный после),
 *   драйв мастер-шины и C1 soft-limiter строго до регулятора громкости.
 *
 * Все буферы и голоса переиспользуются без аллокаций в аудиопотоке.
 */
internal class SynthEngine {
    // 8 полифонических голосов: 0..1 бас/пульс, 2..4 второй басовый слой/пэд, 5..7 верхний/акцентный слой
    private val voices = Array(VOICE_COUNT) { MelodicVoice() }
    private val kick = KickVoice()
    private val snare = SnareVoice()
    private val hat = HatVoice()
    private val percs = Array(2) { PercVoice() }
    private var nextPercIdx = 0
    private val drone = DroneEngine()
    private val echo = EchoLine()

    // Детерминированный генератор шума (xorshift64)
    private var noiseState = DEFAULT_NOISE_SEED

    // Состояние мастер-шины
    private var masterGain = 0.0
    private var dcPrevX = 0.0
    private var dcPrevY = 0.0
    private var sidechainTarget = 0.0
    private var sidechainEnv = 0.0
    private var droneMix = 0.0
    private var masterFilterLfoPhase = 0.0

    // Профилированный мастер-ФНЧ безопасности (24 дБ/окт до лимитера + 1-полюсный после лимитера)
    private val safetyLp1 = SvfFilter()
    private val safetyLp2 = SvfFilter()
    private var postLimitLp = 0.0
    private var safetyMix = 0.0
    private var safetyCutoffHz = 600.0
    private var safetyPostAlpha = 0.08
    private var safetyInitialized = false

    // Живая статистика последнего кадра (для диагностики/тестов)
    internal var activeInstrumentMask: Int = 0
        private set

    fun reset(seed: Int) {
        val initial = (seed.toLong() xor 0x33acL) * -7046029254386353131L
        noiseState = if (initial == 0L) DEFAULT_NOISE_SEED else initial
        for (v in voices) v.reset()
        kick.reset()
        snare.reset()
        hat.reset()
        for (p in percs) p.reset()
        drone.reset(seed)
        echo.reset()
        masterGain = 0.0
        dcPrevX = 0.0
        dcPrevY = 0.0
        sidechainTarget = 0.0
        sidechainEnv = 0.0
        droneMix = 0.0
        masterFilterLfoPhase = (seed and 0xFF) / 256.0
        safetyLp1.reset()
        safetyLp2.reset()
        postLimitLp = 0.0
        safetyMix = 0.0
        safetyCutoffHz = 600.0
        safetyPostAlpha = 0.08
        safetyInitialized = false
        activeInstrumentMask = 0
    }

    /** Быстрая перемотка состояния голосов и LFO на [frames] отсчётов для `seekTo`. */
    fun fastForward(frames: Long, isContinuous: Boolean, targetVolume: Double) {
        if (frames <= 0L) return
        val clampedInt = frames.coerceAtMost(1_000_000L).toInt()
        for (v in voices) v.fastForward(clampedInt)
        kick.fastForward(clampedInt)
        snare.fastForward(clampedInt)
        hat.fastForward(clampedInt)
        for (p in percs) p.fastForward(clampedInt)
        drone.fastForward(frames)
        masterFilterLfoPhase = (masterFilterLfoPhase + frames * MASTER_LFO_INC) % 1.0
        if (sidechainEnv > 1e-6 || sidechainTarget > 1e-6) {
            sidechainTarget = if (frames > 30_000L) 0.0 else sidechainTarget * exp(-frames / 7_500.0)
            sidechainEnv = if (frames > 30_000L) 0.0 else sidechainEnv * exp(-frames / 7_500.0)
        }
        val targetDrone = if (isContinuous) 1.0 else 0.0
        droneMix = if (frames > 8_000L) targetDrone else {
            targetDrone + (droneMix - targetDrone) * exp(-frames / 1_400.0)
        }
        masterGain = if (frames > 4_000L) targetVolume else {
            targetVolume + (masterGain - targetVolume) * (1.0 - GAIN_SMOOTH).powInt(frames.toInt())
        }
        var mixed = noiseState xor (frames * -7046029254386353131L)
        mixed = mixed xor (mixed shl 13)
        mixed = mixed xor (mixed ushr 7)
        mixed = mixed xor (mixed shl 17)
        noiseState = if (mixed == 0L) DEFAULT_NOISE_SEED else mixed
    }

    /** Запускает ноту/голос в выделенном диапазоне слотов `[slotStart, slotEnd)`. */
    fun triggerVoice(
        slotStart: Int,
        slotEnd: Int,
        timbre: Int,
        hz: Double,
        velocity: Double,
        attackMs: Double,
        decayMs: Double,
        sustain: Double,
        holdMs: Double,
        releaseMs: Double,
        filterCutoffHz: Double,
        filterEnvHz: Double,
        filterQ: Double,
        echoSend: Double,
        sidechainDepth: Double,
        startHz: Double = hz,
        pitchEnvMs: Double = 0.0,
        pitchCurve: Int = PITCH_CURVE_NONE,
        wobbleRateHz: Double = 0.0,
        wobbleDepth: Double = 0.0,
        drive: Double = 1.0
    ) {
        val voice = pickVoice(slotStart, slotEnd)
        voice.trigger(
            timbre = timbre,
            hz = hz,
            startHz = startHz,
            pitchEnvSamples = if (pitchEnvMs > 1.0 && pitchCurve != PITCH_CURVE_NONE) {
                msToSamples(pitchEnvMs).coerceAtLeast(96)
            } else 0,
            pitchCurve = pitchCurve,
            wobbleRateHz = wobbleRateHz.coerceIn(0.0, 16.0),
            wobbleDepth = wobbleDepth.coerceIn(0.0, 0.9),
            drive = drive.coerceIn(0.5, 4.0),
            velocity = velocity.coerceIn(0.0, 1.35),
            attackSamples = msToSamples(attackMs).coerceAtLeast(MIN_ATTACK_SAMPLES),
            decaySamples = msToSamples(decayMs).coerceAtLeast(96),
            sustainLevel = sustain.coerceIn(0.0, 1.0),
            holdSamples = msToSamples(holdMs).coerceAtLeast(48),
            releaseSamples = msToSamples(releaseMs).coerceAtLeast(MIN_RELEASE_SAMPLES),
            baseCutoffHz = filterCutoffHz,
            envCutoffHz = filterEnvHz,
            q = filterQ,
            echoSend = echoSend.coerceIn(0.0, 0.8),
            sidechainDepth = sidechainDepth.coerceIn(0.0, 0.85)
        )
    }

    /** Принудительно переводит голоса диапазона `[slotStart, slotEnd)` в быстрое плавное затухание (микропауза перед дропом). */
    fun chokeVoices(slotStart: Int, slotEnd: Int, releaseMs: Double = 28.0) {
        val relSamples = msToSamples(releaseMs).coerceAtLeast(MIN_RELEASE_SAMPLES)
        for (i in slotStart until slotEnd) {
            voices[i].forceRelease(relSamples)
        }
    }

    fun triggerKick(
        baseHz: Double,
        velocity: Double,
        decayMs: Double,
        punchRatio: Double,
        sidechainStrength: Double,
        darkMode: Boolean = false,
        drive: Double = 1.15
    ) {
        kick.trigger(
            baseHz = baseHz.coerceIn(15.0, 110.0),
            velocity = velocity.coerceIn(0.0, 1.35),
            decayMs = decayMs.coerceIn(90.0, 2_500.0),
            punchRatio = punchRatio.coerceIn(1.4, 5.2),
            darkMode = darkMode,
            drive = drive.coerceIn(0.8, 3.2)
        )
        if (sidechainStrength > sidechainTarget) {
            sidechainTarget = sidechainStrength.coerceAtMost(1.0)
        }
    }

    fun triggerSnare(
        velocity: Double,
        toneHz: Double,
        decayMs: Double,
        clapMode: Boolean,
        echoSend: Double,
        darkMode: Boolean = false
    ) {
        snare.trigger(
            velocity = velocity.coerceIn(0.0, 1.25),
            toneHz = toneHz.coerceIn(95.0, 380.0),
            decayMs = decayMs.coerceIn(60.0, 420.0),
            clapMode = clapMode,
            echoSend = echoSend.coerceIn(0.0, 0.6),
            darkMode = darkMode
        )
    }

    fun triggerHat(
        velocity: Double,
        open: Boolean,
        shaker: Boolean,
        brightnessHz: Double
    ) {
        hat.trigger(
            velocity = velocity.coerceIn(0.0, 1.2),
            open = open,
            shaker = shaker,
            brightnessHz = brightnessHz.coerceIn(4_500.0, 11_500.0)
        )
    }

    fun triggerPerc(
        hz: Double,
        velocity: Double,
        decayMs: Double,
        metallic: Boolean,
        pitchDrop: Double,
        echoSend: Double,
        darkMode: Boolean = false
    ) {
        val voice = percs[nextPercIdx]
        nextPercIdx = (nextPercIdx + 1) % percs.size
        voice.trigger(
            hz = hz.coerceIn(38.0, 2_800.0),
            velocity = velocity.coerceIn(0.0, 1.25),
            decayMs = decayMs.coerceIn(40.0, 650.0),
            metallic = metallic,
            pitchDrop = pitchDrop.coerceIn(0.0, 2.5),
            echoSend = echoSend.coerceIn(0.0, 0.7),
            darkMode = darkMode
        )
    }

    fun updateDroneTarget(
        settings: GeneratorSettings,
        rootHz: Double,
        chordSemi1: Int,
        chordSemi2: Int,
        chordSemi3: Int,
        brightness: Double,
        triggerSubDive: Boolean = false
    ) {
        drone.setHarmony(settings, rootHz, chordSemi1, chordSemi2, chordSemi3, brightness, triggerSubDive)
    }

    fun configureEcho(delayMs: Double, feedback: Double, wetLevel: Double) {
        echo.configure(delayMs, feedback, wetLevel)
    }

    /** Рендерит один отсчёт PCM16 в `[-28000, 28000]`. */
    fun renderSample(settings: GeneratorSettings, targetVolume: Double): Int {
        val isContinuous = settings.rhythm == Rhythm.CONTINUOUS
        val targetDroneMix = if (isContinuous) 1.0 else 0.0
        droneMix += (targetDroneMix - droneMix) * 0.0007

        // Медленная макро-модуляция яркости (период ~14 секунд)
        masterFilterLfoPhase += MASTER_LFO_INC
        if (masterFilterLfoPhase >= 1.0) masterFilterLfoPhase -= 1.0
        val macroMod = 0.85 + 0.30 * (0.5 + 0.5 * fastSinPhase(masterFilterLfoPhase))

        // Плавная атака (~1.5 мс) и энергичный клубный возврат sidechain — без скачка на начале бочки
        sidechainTarget *= 0.99976
        if (sidechainTarget < 1e-6) sidechainTarget = 0.0
        sidechainEnv += (sidechainTarget - sidechainEnv) * 0.018
        if (sidechainEnv < 1e-6 && sidechainTarget == 0.0) sidechainEnv = 0.0

        var dryMix = 0.0
        var echoIn = 0.0
        var mask = 0

        // 1. Басовые / мелодические / индустриальные голоса
        for (i in voices.indices) {
            val v = voices[i]
            if (v.isAlive()) {
                val noise = nextNoise()
                val raw = v.render(noise, macroMod)
                val duck = if (v.sidechainDepth > 0.0) {
                    1.0 - sidechainEnv * v.sidechainDepth
                } else 1.0
                val sample = raw * duck
                dryMix += sample
                if (v.echoSend > 0.0) {
                    echoIn += sample * v.echoSend
                }
                if (abs(sample) > 0.004) {
                    mask = mask or (1 shl (i / 2))
                }
            }
        }

        // 2. Ударные и перкуссия
        if (kick.isAlive()) {
            val k = kick.render(nextNoise())
            dryMix += k
            if (abs(k) > 0.004) mask = mask or INST_KICK
        }
        if (snare.isAlive()) {
            val s = snare.render(nextNoise())
            dryMix += s
            if (snare.echoSend > 0.0) echoIn += s * snare.echoSend
            if (abs(s) > 0.004) mask = mask or INST_SNARE
        }
        if (hat.isAlive()) {
            val h = hat.render(nextNoise())
            dryMix += h
            if (abs(h) > 0.004) mask = mask or INST_HAT
        }
        for (p in percs) {
            if (p.isAlive()) {
                val ps = p.render(nextNoise())
                dryMix += ps
                if (p.echoSend > 0.0) echoIn += ps * p.echoSend
                if (abs(ps) > 0.004) mask = mask or INST_PERC
            }
        }

        // 3. Непрерывный дрон (профилирован под SUB / LOW / HIGH / NOISE)
        if (droneMix > 1e-5) {
            val d = drone.render(settings, nextNoise())
            dryMix += d * droneMix
            if (settings.signal == Signal.NOISE) {
                echoIn += d * droneMix * 0.22
            } else if (settings.signal == Signal.HIGH) {
                echoIn += d * droneMix * 0.06
            }
            if (abs(d * droneMix) > 0.004) mask = mask or INST_DRONE
        }

        // 4. Эхо (отключено для SUB и почти/полностью сухое для LOW — ударный плотный бас без мыла)
        val echoOut = echo.process(echoIn)
        val rawMix = dryMix + echoOut

        // 5. Мягкий DC-блокер (-3 дБ на ~5.3 Гц: 15 Гц саб проходит чисто, постоянная составляющая удаляется)
        val dcFiltered = rawMix - dcPrevX + 0.9993 * dcPrevY
        dcPrevX = rawMix
        dcPrevY = dcFiltered

        // 6. Профилированный ФНЧ-потолок безопасности до лимитера (24 дБ/окт для SUB ~195 Гц, LOW ~580 Гц)
        val targetSafetyMix: Double
        val targetSafetyCut: Double
        val targetPostAlpha: Double
        val busDrive: Double
        when (settings.signal) {
            Signal.SUB -> {
                targetSafetyMix = 1.0
                targetSafetyCut = 195.0
                // 1-полюсный ФНЧ ~240 Гц после лимитера: 2*pi*240/48000 ≈ 0.0314
                targetPostAlpha = 0.032
                busDrive = 1.32
            }
            Signal.LOW -> {
                targetSafetyMix = 1.0
                targetSafetyCut = 580.0
                // 1-полюсный ФНЧ ~700 Гц после лимитера: 2*pi*700/48000 ≈ 0.0916
                targetPostAlpha = 0.092
                busDrive = 1.28
            }
            Signal.HIGH -> {
                targetSafetyMix = 0.0
                targetSafetyCut = 3_200.0
                targetPostAlpha = 0.55
                busDrive = 1.22
            }
            Signal.NOISE -> {
                targetSafetyMix = 0.0
                targetSafetyCut = 8_000.0
                targetPostAlpha = 1.0
                busDrive = 1.05
            }
        }
        if (!safetyInitialized) {
            safetyMix = targetSafetyMix
            safetyCutoffHz = targetSafetyCut
            safetyPostAlpha = targetPostAlpha
            safetyInitialized = true
        } else {
            safetyMix += (targetSafetyMix - safetyMix) * 0.005
            safetyCutoffHz += (targetSafetyCut - safetyCutoffHz) * 0.005
            safetyPostAlpha += (targetPostAlpha - safetyPostAlpha) * 0.005
        }

        val bandControlled = if (safetyMix > 1e-4) {
            val lp1 = safetyLp1.lowPass(dcFiltered, safetyCutoffHz, 0.7071)
            val lp2 = safetyLp2.lowPass(lp1, safetyCutoffHz, 0.7071)
            dcFiltered + (lp2 - dcFiltered) * safetyMix
        } else {
            dcFiltered
        }

        // 7. Гладкий C1 soft-limiter ДО умножения на gain (сохраняет линейное масштабирование громкости)
        val limited = softLimit(bandControlled * busDrive)

        // 8. Пост-лимитерный 1-полюсный ФНЧ (выпуклая комбинация -> строго |y| <= 1.0, ноль выбросов!)
        // Гарантирует, что даже гармоники от мягкого клиппинга лимитера не просочатся на ВЧ в SUB/LOW.
        postLimitLp += (limited - postLimitLp) * safetyPostAlpha
        val finalClean = limited + (postLimitLp - limited) * safetyMix

        masterGain += (targetVolume - masterGain) * GAIN_SMOOTH
        if (targetVolume == 0.0 && masterGain < 1e-6) {
            masterGain = 0.0
        }
        activeInstrumentMask = mask

        val scaled = (finalClean * masterGain * MAX_PCM_AMPLITUDE).toInt()
        return scaled.coerceIn(-MAX_PCM_AMPLITUDE_INT, MAX_PCM_AMPLITUDE_INT)
    }

    private fun pickVoice(start: Int, end: Int): MelodicVoice {
        var best = voices[start]
        var bestScore = Double.MAX_VALUE
        for (i in start until end) {
            val v = voices[i]
            if (!v.isAlive()) return v
            // Предпочитаем голос в стадии затухания (RELEASE) с наименьшей громкостью
            val score = (if (v.inRelease()) 0.0 else 10.0) + v.currentEnv()
            if (score < bestScore) {
                bestScore = score
                best = v
            }
        }
        return best
    }

    private fun nextNoise(): Double {
        var ns = noiseState
        ns = ns xor (ns shl 13)
        ns = ns xor (ns ushr 7)
        ns = ns xor (ns shl 17)
        noiseState = ns
        return (ns shr 40) * INV_2_23
    }

    /**
     * C1-гладкий мягкий лимитер:
     * - абсолютно линеен при |x| <= 0.72;
     * - плотное аналоговое насыщение tanh при |x| > 0.72;
     * - строго ограничен интервалом (-1.0, +1.0).
     */
    private fun softLimit(x: Double): Double {
        val ax = abs(x)
        if (ax <= 0.72) return x
        val excess = (ax - 0.72) / 0.28
        val shaped = 0.72 + 0.28 * tanh(excess)
        return if (x >= 0.0) shaped else -shaped
    }

    // --- State Variable Filter (2-полюсный с 2x передискретизацией — безусловно устойчивый до 14 кГц) ---
    private class SvfFilter {
        private var low = 0.0
        private var band = 0.0

        fun reset() {
            low = 0.0
            band = 0.0
        }

        fun lowPass(input: Double, cutoffHz: Double, q: Double): Double {
            step2x(input, cutoffHz, q)
            return low
        }

        fun bandPass(input: Double, cutoffHz: Double, q: Double): Double {
            step2x(input, cutoffHz, q)
            return band
        }

        fun highPass(input: Double, cutoffHz: Double, q: Double): Double {
            val high = step2x(input, cutoffHz, q)
            return high
        }

        private fun step2x(input: Double, cutoffHz: Double, q: Double): Double {
            val f = cutoffToF(cutoffHz)
            val damp = (1.0 / q).coerceIn(0.35, 2.0)
            var high = input - low - damp * band
            band += f * high
            low += f * band
            high = input - low - damp * band
            band += f * high
            low += f * band
            if (abs(low) < 1e-18) low = 0.0
            if (abs(band) < 1e-18) band = 0.0
            return high
        }

        private fun cutoffToF(hz: Double): Double {
            val clamped = hz.coerceIn(22.0, 14_000.0)
            return (2.0 * sin(PI * clamped / (SAMPLE_RATE * 2.0))).coerceIn(0.0014, 0.82)
        }
    }

    // --- Полифонический голос с траекториями питча, агрессивным басом и индустриальным гулом ---
    private class MelodicVoice {
        private var stage = STAGE_OFF
        private var timbre = TIMBRE_BASS
        private var hz = 110.0
        private var logPitchRatio = 0.0
        private var pitchEnvSamples = 0
        private var pitchCurve = PITCH_CURVE_NONE
        private var wobbleRateHz = 0.0
        private var wobbleDepth = 0.0
        private var wobblePhase = 0.0
        private var drive = 1.0
        private var velocity = 0.0
        private var phase1 = 0.0
        private var phase2 = 0.0
        private var age = 0
        private var attackSamples = 240
        private var decaySamples = 4800
        private var sustainLevel = 0.6
        private var holdSamples = 9600
        private var releaseMul = 0.999
        private var env = 0.0
        private var brightEnv = 1.0
        private var baseCutoffHz = 1200.0
        private var envCutoffHz = 800.0
        private var filterQ = 1.1
        private val filter = SvfFilter()
        private val buzzFilter = SvfFilter()
        private var lastOut = 0.0
        private var declick = 0.0
        var echoSend = 0.0
            private set
        var sidechainDepth = 0.0
            private set

        fun reset() {
            stage = STAGE_OFF
            env = 0.0
            brightEnv = 0.0
            phase1 = 0.0
            phase2 = 0.0
            wobblePhase = 0.0
            lastOut = 0.0
            declick = 0.0
            filter.reset()
            buzzFilter.reset()
        }

        fun isAlive(): Boolean = stage != STAGE_OFF || abs(declick) > 1e-5
        fun inRelease(): Boolean = stage == STAGE_RELEASE
        fun currentEnv(): Double = env

        fun forceRelease(releaseSamples: Int) {
            if (stage == STAGE_OFF) return
            stage = STAGE_RELEASE
            releaseMul = exp(-6.2 / releaseSamples.coerceAtLeast(MIN_RELEASE_SAMPLES))
        }

        fun fastForward(frames: Int) {
            if (stage == STAGE_OFF) return
            declick = 0.0
            lastOut = 0.0
            age += frames
            if (age > attackSamples + holdSamples + 144_000) {
                stage = STAGE_OFF
                env = 0.0
                return
            }
            if (stage == STAGE_ATTACK && age >= attackSamples) {
                stage = STAGE_DECAY
                env = 1.0
            }
            if (stage != STAGE_RELEASE && age >= attackSamples + holdSamples) {
                stage = STAGE_RELEASE
            }
            if (stage == STAGE_RELEASE) {
                env *= releaseMul.powInt(minOf(frames, 120_000))
                if (env < 1e-4) {
                    stage = STAGE_OFF
                    env = 0.0
                }
            }
        }

        fun trigger(
            timbre: Int,
            hz: Double,
            startHz: Double,
            pitchEnvSamples: Int,
            pitchCurve: Int,
            wobbleRateHz: Double,
            wobbleDepth: Double,
            drive: Double,
            velocity: Double,
            attackSamples: Int,
            decaySamples: Int,
            sustainLevel: Double,
            holdSamples: Int,
            releaseSamples: Int,
            baseCutoffHz: Double,
            envCutoffHz: Double,
            q: Double,
            echoSend: Double,
            sidechainDepth: Double
        ) {
            if (stage != STAGE_OFF && abs(lastOut) > 1e-5) {
                declick += lastOut
            }
            this.timbre = timbre
            val safeEnd = hz.coerceIn(15.0, 18_000.0)
            val safeStart = startHz.coerceIn(15.0, 18_000.0)
            this.hz = safeEnd
            this.logPitchRatio = ln(safeStart / safeEnd)
            this.pitchEnvSamples = pitchEnvSamples
            this.pitchCurve = if (pitchEnvSamples > 0 && abs(this.logPitchRatio) > 1e-4) pitchCurve else PITCH_CURVE_NONE
            this.wobbleRateHz = wobbleRateHz
            this.wobbleDepth = wobbleDepth
            this.wobblePhase = 0.0
            this.drive = drive
            this.velocity = velocity
            this.attackSamples = attackSamples
            this.decaySamples = decaySamples
            this.sustainLevel = sustainLevel
            this.holdSamples = holdSamples
            this.releaseMul = exp(-6.2 / releaseSamples.coerceAtLeast(MIN_RELEASE_SAMPLES))
            this.baseCutoffHz = baseCutoffHz
            this.envCutoffHz = envCutoffHz
            this.filterQ = q
            this.echoSend = echoSend
            this.sidechainDepth = sidechainDepth
            this.phase1 = 0.0
            this.phase2 = 0.17
            this.age = 0
            this.env = 0.0
            this.brightEnv = 1.0
            this.lastOut = 0.0
            this.filter.reset()
            this.buzzFilter.reset()
            this.stage = STAGE_ATTACK
        }

        private fun currentHz(): Double {
            if (pitchCurve == PITCH_CURVE_NONE || age >= pitchEnvSamples) return hz
            val u = (age.toDouble() / pitchEnvSamples).coerceIn(0.0, 1.0)
            val weight = when (pitchCurve) {
                PITCH_CURVE_EXP_DIVE -> {
                    // Быстрый нырок вначале с тяжёлым оседанием в глубокий низ
                    val inv = 1.0 - u
                    inv * inv * inv
                }
                PITCH_CURVE_S_PLUNGE -> {
                    // S-образное погружение: мягкий старт, мощный провал в середине, плавная посадка в саб
                    1.0 - (u * u * (3.0 - 2.0 * u))
                }
                PITCH_CURVE_GLIDE -> {
                    // Классический 808-слайд с плавным выходом на целевую ноту
                    val inv = 1.0 - u
                    inv * inv
                }
                PITCH_CURVE_RISE -> {
                    // Ускоряющийся подъём напряжения к точке дропа
                    1.0 - u * u
                }
                else -> 0.0
            }
            return (hz * exp(logPitchRatio * weight)).coerceIn(15.0, NYQUIST_SAFE)
        }

        fun render(noise: Double, macroMod: Double): Double {
            // Защита от перехвата голоса на лету — плавный 2.6 мс спад без щелчка
            declick *= 0.992
            if (abs(declick) < 1e-6) declick = 0.0
            if (stage == STAGE_OFF) return declick

            when (stage) {
                STAGE_ATTACK -> {
                    val t = age.toDouble() / attackSamples
                    env = t * t * (3.0 - 2.0 * t)
                    if (age >= attackSamples) {
                        env = 1.0
                        stage = STAGE_DECAY
                    }
                }
                STAGE_DECAY -> {
                    val decayAge = age - attackSamples
                    val k = (decayAge.toDouble() / decaySamples).coerceIn(0.0, 1.0)
                    val smoothDecay = (1.0 - k) * (1.0 - k)
                    env = sustainLevel + (1.0 - sustainLevel) * smoothDecay
                    if (age >= attackSamples + holdSamples) {
                        stage = STAGE_RELEASE
                    }
                }
                STAGE_RELEASE -> {
                    env *= releaseMul
                    if (env < 0.0004) {
                        env = 0.0
                        stage = STAGE_OFF
                    }
                }
            }
            age++
            brightEnv *= 0.99935

            val curHz = currentHz()
            val inc1 = curHz * INV_SAMPLE_RATE
            phase1 += inc1
            if (phase1 >= 1.0) phase1 -= 1.0

            val wobbleWave = if (wobbleRateHz > 0.0) {
                wobblePhase += wobbleRateHz * INV_SAMPLE_RATE
                if (wobblePhase >= 1.0) wobblePhase -= 1.0
                0.5 + 0.5 * fastSinPhase(wobblePhase)
            } else 1.0

            val raw = when (timbre) {
                TIMBRE_SUB_BOOM -> {
                    // Ультраглубокий сабвуферный удар/раскат (15–80 Гц) + контролируемое асимметричное насыщение
                    phase2 += (curHz * 1.0032) * INV_SAMPLE_RATE
                    if (phase2 >= 1.0) phase2 -= 1.0
                    val fund = fastSinPhase(phase1) * 0.78 + fastSinPhase(phase2) * 0.24
                    val h2 = if (curHz * 2.0 < 200.0) fastSinPhase(phase1 * 2.0) * (0.24 + 0.14 * brightEnv) else 0.0
                    val h3 = if (curHz * 3.0 < 210.0) fastSinPhase(phase1 * 3.0) * (0.10 * brightEnv + 0.03) else 0.0
                    val pre = fund + h2 + h3
                    // Асимметричное насыщение с компенсацией DC -> сочные 2-я и 3-я гармоники
                    val sat = tanh((pre + 0.07) * drive) - tanh(0.07 * drive)
                    val wobbleAm = 1.0 - wobbleDepth * 0.42 * (1.0 - wobbleWave)
                    val cutoff = (baseCutoffHz + envCutoffHz * (0.35 * brightEnv + 0.65 * wobbleWave))
                        .coerceIn(minOf(maxOf(curHz * 1.6, 70.0), 210.0), 220.0)
                    filter.lowPass(sat * wobbleAm, cutoff, filterQ.coerceIn(0.75, 1.45)) * 1.12
                }
                TIMBRE_SUB_DIVE -> {
                    // Погружение в бас по кривой (экспоненциальное/S-curve) и 808-слайды без ВЧ-призвуков
                    val fund = fastSinPhase(phase1) * 0.90
                    val h2 = if (curHz * 2.0 < 220.0) fastSinPhase(phase1 * 2.0) * (0.26 + 0.16 * brightEnv) else 0.0
                    val h3 = if (curHz * 3.0 < 225.0) fastSinPhase(phase1 * 3.0) * (0.12 * brightEnv) else 0.0
                    val pre = fund + h2 + h3
                    val sat = tanh((pre + 0.06) * drive) - tanh(0.06 * drive)
                    val cutoff = (baseCutoffHz + envCutoffHz * brightEnv)
                        .coerceIn(minOf(maxOf(curHz * 1.5, 85.0), 220.0), 235.0)
                    filter.lowPass(sat, cutoff, filterQ.coerceIn(0.75, 1.5)) * 1.15
                }
                TIMBRE_CLUB_BASS -> {
                    // Агрессивный клубный бас: расстроенный Reese + band-limited saw-sub + резонансный ФНЧ + перегруз
                    phase2 += (curHz * 1.0078) * INV_SAMPLE_RATE
                    if (phase2 >= 1.0) phase2 -= 1.0
                    val p1 = phase1
                    val p2 = phase2
                    val subCore = fastSinPhase(p1) * 0.64 + fastSinPhase(p2) * 0.34
                    val h2 = if (curHz * 2.0 < 660.0) {
                        (fastSinPhase(p1 * 2.0) + fastSinPhase(p2 * 2.0)) * 0.28
                    } else 0.0
                    val h3 = if (curHz * 3.0 < 660.0) {
                        (fastSinPhase(p1 * 3.0) + fastSinPhase(p2 * 3.0)) * (0.18 + 0.09 * brightEnv)
                    } else 0.0
                    val h4 = if (curHz * 4.0 < 660.0) {
                        (fastSinPhase(p1 * 4.0) - fastSinPhase(p2 * 4.0)) * (0.14 * brightEnv + 0.04)
                    } else 0.0
                    val h5 = if (curHz * 5.0 < 660.0) {
                        fastSinPhase(p1 * 5.0) * (0.10 * brightEnv)
                    } else 0.0
                    val h6 = if (curHz * 6.0 < 660.0) {
                        fastSinPhase(p2 * 6.0) * (0.07 * brightEnv)
                    } else 0.0
                    val rawSawSub = subCore + h2 + h3 + h4 + h5 + h6
                    val preDriven = tanh((rawSawSub + 0.05) * (0.85 + 0.45 * drive)) - tanh(0.05 * (0.85 + 0.45 * drive))
                    val envShape = brightEnv * brightEnv
                    val wobbleLift = if (wobbleDepth > 0.0) (1.0 - wobbleDepth * 0.55 + wobbleDepth * 0.55 * wobbleWave) else 1.0
                    val cutoff = ((baseCutoffHz + envCutoffHz * envShape) * macroMod * wobbleLift)
                        .coerceIn(minOf(maxOf(curHz * 1.35, 95.0), 580.0), 610.0)
                    val filtered = filter.lowPass(preDriven, cutoff, filterQ.coerceIn(0.9, 2.55))
                    tanh(filtered * (1.0 + 0.35 * drive)) * 1.08
                }
                TIMBRE_TRANSFORMER_HUM -> {
                    // Индустриальный гул трансформатора / тяжёлого оборудования (НЕ музыкальные ноты)
                    val beatHz = if (wobbleRateHz > 0.1) wobbleRateHz.coerceIn(0.3, 3.5) else 1.15
                    phase2 += (curHz + beatHz) * INV_SAMPLE_RATE
                    if (phase2 >= 1.0) phase2 -= 1.0

                    // Магнитострикция и насыщение железного сердечника: 1x, 2x, 3x, 4x, 5x, 7x
                    val brightScale = ((baseCutoffHz - 150.0) / 850.0).coerceIn(0.15, 1.0)
                    val h1 = (fastSinPhase(phase1) + fastSinPhase(phase2)) * 0.38
                    val h2 = (fastSinPhase(phase1 * 2.0) + fastSinPhase(phase2 * 2.0)) * 0.32
                    val h3 = if (curHz * 3.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 3.0) * (0.20 + 0.06 * brightScale) else 0.0
                    val h4 = if (curHz * 4.0 < NYQUIST_SAFE) fastSinPhase(phase2 * 4.0) * (0.12 + 0.05 * brightScale) else 0.0
                    val h5 = if (curHz * 5.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 5.0) * (0.08 + 0.07 * brightScale) else 0.0
                    val h7 = if (curHz * 7.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 7.0) * (0.04 + 0.06 * brightScale) else 0.0

                    val ironCore = tanh((h1 + h2 + h3 + h4 + h5 + h7) * (1.20 * drive))
                    // Резонансный кожух трансформатора (полосовая окраска) + лёгкий электрический зуд
                    val enclosureHz = (baseCutoffHz + envCutoffHz * brightEnv).coerceIn(130.0, 1_350.0)
                    val resonantBody = filter.bandPass(ironCore, enclosureHz, filterQ.coerceIn(1.0, 2.6))
                    val electricalBuzz = buzzFilter.lowPass(
                        noise * (0.04 + 0.05 * brightScale),
                        (enclosureHz * 1.35).coerceIn(220.0, 1_450.0),
                        1.4
                    )

                    // Просадка напряжения / амплитудная модуляция от нагрузки
                    val sagMod = 1.0 - wobbleDepth * (1.0 - wobbleWave) * 0.55
                    val combined = (ironCore * 0.54 + resonantBody * 0.56 + electricalBuzz) * sagMod
                    // Мягкое затухание ультравысокого шипения корпуса
                    combined
                }
                TIMBRE_BASS -> {
                    val s1 = fastSinPhase(phase1)
                    val h2 = if (curHz * 2.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 2.0) * 0.34 else 0.0
                    val h3 = if (curHz * 3.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 3.0) * (0.14 * brightEnv + 0.04) else 0.0
                    val sig = s1 * 0.78 + h2 + h3
                    val cutoff = maxOf(curHz * 1.6, (baseCutoffHz + envCutoffHz * brightEnv) * macroMod)
                    filter.lowPass(sig, cutoff, filterQ)
                }
                TIMBRE_PAD -> {
                    phase2 += inc1 * 1.0042
                    if (phase2 >= 1.0) phase2 -= 1.0
                    val a1 = fastSinPhase(phase1) + fastSinPhase(phase2)
                    val a2 = if (curHz * 2.0 < NYQUIST_SAFE) {
                        (fastSinPhase(phase1 * 2.0) + fastSinPhase(phase2 * 2.0)) * 0.30
                    } else 0.0
                    val a3 = if (curHz * 3.0 < NYQUIST_SAFE) {
                        fastSinPhase(phase1 * 3.0) * 0.14
                    } else 0.0
                    val sig = (a1 * 0.50 + a2 * 0.50 + a3) * 0.85
                    val cutoff = maxOf(curHz * 1.35, (baseCutoffHz + envCutoffHz * (0.4 + 0.6 * brightEnv)) * macroMod)
                    filter.lowPass(sig, cutoff, filterQ)
                }
                TIMBRE_PLUCK -> {
                    phase2 += inc1 * 1.0022
                    if (phase2 >= 1.0) phase2 -= 1.0
                    val b = brightEnv * brightEnv
                    val s1 = fastSinPhase(phase1) * 0.68 + fastSinPhase(phase2) * 0.22
                    val s2 = if (curHz * 2.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 2.0) * (0.34 * b + 0.08) else 0.0
                    val s3 = if (curHz * 3.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 3.0) * (0.20 * b) else 0.0
                    val s4 = if (curHz * 4.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 4.0) * (0.10 * b) else 0.0
                    val sig = s1 + s2 + s3 + s4
                    val cutoff = (baseCutoffHz + envCutoffHz * b) * macroMod
                    filter.lowPass(sig, cutoff, filterQ)
                }
                TIMBRE_BELL -> {
                    val b = brightEnv
                    val s1 = fastSinPhase(phase1) * 0.72
                    val s2 = if (curHz * 2.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 2.0) * (0.28 * b) else 0.0
                    val s3 = if (curHz * 3.01 < NYQUIST_SAFE) {
                        phase2 += inc1 * 3.01
                        if (phase2 >= 1.0) phase2 -= 1.0
                        fastSinPhase(phase2) * (0.18 * b * b)
                    } else 0.0
                    filter.lowPass(s1 + s2 + s3, (baseCutoffHz + envCutoffHz * b).coerceAtMost(9_500.0), 0.9)
                }
                TIMBRE_PULSE -> {
                    phase2 += inc1 * 0.9965
                    if (phase2 >= 1.0) phase2 -= 1.0
                    val s1 = (fastSinPhase(phase1) + fastSinPhase(phase2)) * 0.45
                    val s2 = if (curHz * 2.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 2.0) * (0.24 * env + 0.06) else 0.0
                    val s3 = if (curHz * 3.0 < NYQUIST_SAFE) fastSinPhase(phase1 * 3.0) * (0.10 * brightEnv) else 0.0
                    val cutoff = maxOf(curHz * 1.5, (baseCutoffHz + envCutoffHz * env) * macroMod)
                    filter.lowPass(s1 + s2 + s3, cutoff, filterQ)
                }
                else -> {
                    // TIMBRE_NOISE_TEXTURE: музыкальный фильтрованный шум (для Signal.NOISE)
                    val cutoff = (baseCutoffHz + envCutoffHz * brightEnv) * macroMod
                    filter.bandPass(noise * 1.45, cutoff, filterQ.coerceIn(0.8, 3.2))
                }
            }

            val out = raw * env * velocity
            lastOut = out
            return out + declick
        }
    }

    // --- Тяжёлая бочка / сабвуферный бум (15–110 Гц, хвост до 2.5 с, тёмный punch-режим для SUB/LOW) ---
    private class KickVoice {
        private var active = false
        private var age = 0
        private var attackSamples = 84
        private var baseHz = 52.0
        private var punchRatio = 3.2
        private var velocity = 0.0
        private var darkMode = false
        private var drive = 1.2
        private var phase = 0.0
        private var pitchEnv = 1.0
        private var pitchDecay = 0.9966
        private var ampEnv = 1.0
        private var ampDecay = 0.9994
        private var thumpEnv = 1.0
        private var thumpLp = 0.0
        private var lastOut = 0.0
        private var declick = 0.0

        fun reset() {
            active = false
            age = 0
            phase = 0.0
            ampEnv = 0.0
            lastOut = 0.0
            declick = 0.0
            thumpLp = 0.0
        }

        fun isAlive(): Boolean = active || abs(declick) > 1e-5

        fun fastForward(frames: Int) {
            if (!active) return
            declick = 0.0
            lastOut = 0.0
            age += frames
            if (frames > 180_000) {
                active = false
                ampEnv = 0.0
                return
            }
            ampEnv *= ampDecay.powInt(frames)
            if (ampEnv < 0.0005) active = false
        }

        fun trigger(
            baseHz: Double,
            velocity: Double,
            decayMs: Double,
            punchRatio: Double,
            darkMode: Boolean,
            drive: Double
        ) {
            if (active && abs(lastOut) > 1e-5) {
                declick += lastOut
            }
            this.baseHz = baseHz
            this.velocity = velocity
            this.punchRatio = punchRatio
            this.darkMode = darkMode
            this.drive = drive
            this.attackSamples = if (darkMode && decayMs > 700.0) 110 else 84
            this.ampDecay = exp(-5.6 / msToSamples(decayMs).coerceAtLeast(2400))
            // Длинные саб-взрывы имеют более массивный и плавный провал тона, клубная бочка — хлесткий
            this.pitchDecay = if (decayMs > 750.0) 0.9980 else 0.9962
            this.age = 0
            this.phase = 0.0
            this.pitchEnv = 1.0
            this.ampEnv = 1.0
            this.thumpEnv = 1.0
            this.thumpLp = 0.0
            this.lastOut = 0.0
            this.active = true
        }

        fun render(noise: Double): Double {
            declick *= 0.992
            if (abs(declick) < 1e-6) declick = 0.0
            if (!active) return declick

            val attackGain = if (age < attackSamples) {
                val t = age.toDouble() / attackSamples
                t * t * (3.0 - 2.0 * t)
            } else 1.0

            val instantHz = baseHz * (1.0 + (punchRatio - 1.0) * pitchEnv)
            phase += instantHz * INV_SAMPLE_RATE
            if (phase >= 1.0) phase -= 1.0

            // Массивное тело бочки + насыщенная 2-я гармоника для физического веса
            val h2Amt = if (darkMode) 0.22 * pitchEnv + 0.08 else 0.14 * pitchEnv
            val body = fastSinPhase(phase) + h2Amt * fastSinPhase(phase * 2.0)

            // В тёмном режиме — только глухой низко-средний удар без яркого щелчка
            val thumpAlpha = if (darkMode) {
                if (baseHz < 42.0) 0.022 else 0.042 // ~165 Гц для SUB, ~320 Гц для LOW
            } else 0.095
            thumpLp += (noise - thumpLp) * thumpAlpha
            val thump = thumpLp * thumpEnv * (if (darkMode) 0.34 else 0.22)

            val tailFade = if (ampEnv < 0.004) (ampEnv / 0.004) else 1.0
            val saturated = tanh((body * 1.25 + thump) * drive)
            val outGain = if (darkMode) 0.88 else 0.74
            val out = saturated * ampEnv * attackGain * tailFade * velocity * outGain

            pitchEnv *= pitchDecay
            thumpEnv *= 0.9905
            ampEnv *= ampDecay
            age++
            if (ampEnv < 0.0003) {
                active = false
                ampEnv = 0.0
            }
            lastOut = out
            return out + declick
        }
    }

    // --- Снэйр и клэп (с тёмным низко-средним режимом без ВЧ-шипения для Signal.LOW) ---
    private class SnareVoice {
        private var active = false
        private var age = 0
        private var velocity = 0.0
        private var toneHz = 190.0
        private var bodyPhase = 0.0
        private var bodyPitchEnv = 1.0
        private var bodyAmp = 1.0
        private var wireAmp = 1.0
        private var wireDecay = 0.999
        private var clapMode = false
        private var darkMode = false
        private val wireFilter = SvfFilter()
        private var lastOut = 0.0
        private var declick = 0.0
        var echoSend = 0.0
            private set

        fun reset() {
            active = false
            lastOut = 0.0
            declick = 0.0
            wireFilter.reset()
        }

        fun isAlive(): Boolean = active || abs(declick) > 1e-5

        fun fastForward(frames: Int) {
            if (!active) return
            declick = 0.0
            lastOut = 0.0
            age += frames
            if (frames > 24_000) {
                active = false
                return
            }
            wireAmp *= wireDecay.powInt(frames)
            if (wireAmp < 0.0005) active = false
        }

        fun trigger(
            velocity: Double,
            toneHz: Double,
            decayMs: Double,
            clapMode: Boolean,
            echoSend: Double,
            darkMode: Boolean
        ) {
            if (active && abs(lastOut) > 1e-5) {
                declick += lastOut
            }
            this.velocity = velocity
            this.toneHz = toneHz
            this.clapMode = clapMode
            this.darkMode = darkMode
            this.echoSend = echoSend
            this.wireDecay = exp(-6.0 / msToSamples(decayMs).coerceAtLeast(1800))
            this.age = 0
            this.bodyPhase = 0.0
            this.bodyPitchEnv = 1.0
            this.bodyAmp = 1.0
            this.wireAmp = 1.0
            this.lastOut = 0.0
            this.wireFilter.reset()
            this.active = true
        }

        fun render(noise: Double): Double {
            declick *= 0.992
            if (abs(declick) < 1e-6) declick = 0.0
            if (!active) return declick

            val out = if (darkMode) {
                // Глухой плотный клубный удар в низко-среднем регистре (120–420 Гц), без ВЧ-шипения
                val attack = smoothAttack(age, 60)
                val instHz = toneHz * (1.0 + 0.65 * bodyPitchEnv)
                bodyPhase += instHz * INV_SAMPLE_RATE
                if (bodyPhase >= 1.0) bodyPhase -= 1.0
                val body = fastSinPhase(bodyPhase) * bodyAmp * 0.66
                val lowSnap = wireFilter.bandPass(noise, 340.0, 1.35) * wireAmp * 0.42
                bodyPitchEnv *= 0.995
                bodyAmp *= 0.9980
                wireAmp *= wireDecay
                tanh((body + lowSnap) * 1.35) * attack * velocity * 0.68
            } else if (clapMode) {
                val b1 = smoothAttack(age, 42) * exp(-age / 190.0) * 0.58
                val b2 = if (age >= 420) {
                    smoothAttack(age - 420, 42) * exp(-(age - 420) / 210.0) * 0.58
                } else 0.0
                val b3 = if (age >= 840) {
                    smoothAttack(age - 840, 54) * wireAmp
                } else 0.0
                val burstEnv = b1 + b2 + b3
                val bp = wireFilter.bandPass(noise, 1_550.0, 1.35)
                if (age >= 840) wireAmp *= wireDecay
                bp * burstEnv * velocity * 0.52
            } else {
                val attack = smoothAttack(age, 56)
                val instHz = toneHz * (1.0 + 0.45 * bodyPitchEnv)
                bodyPhase += instHz * INV_SAMPLE_RATE
                if (bodyPhase >= 1.0) bodyPhase -= 1.0
                val body = fastSinPhase(bodyPhase) * bodyAmp * 0.44
                val wire = wireFilter.bandPass(noise, 2_250.0, 1.05) * wireAmp * 0.48
                bodyPitchEnv *= 0.996
                bodyAmp *= 0.9982
                wireAmp *= wireDecay
                (body + wire) * attack * velocity * 0.62
            }

            age++
            if (wireAmp < 0.0004 && bodyAmp < 0.0004) {
                active = false
            }
            lastOut = out
            return out + declick
        }
    }

    // --- Хэт и шейкер (используется только для Signal.NOISE) ---
    private class HatVoice {
        private var active = false
        private var age = 0
        private var attackSamples = 42
        private var velocity = 0.0
        private var env = 0.0
        private var decayMul = 0.997
        private var brightnessHz = 7_800.0
        private var p1 = 0.0
        private var p2 = 0.0
        private var p3 = 0.0
        private val hpFilter = SvfFilter()
        private var airLp = 0.0
        private var lastOut = 0.0
        private var declick = 0.0

        fun reset() {
            active = false
            env = 0.0
            airLp = 0.0
            lastOut = 0.0
            declick = 0.0
            hpFilter.reset()
        }

        fun isAlive(): Boolean = active || abs(declick) > 1e-5

        fun fastForward(frames: Int) {
            if (!active) return
            declick = 0.0
            lastOut = 0.0
            age += frames
            if (frames > 20_000) {
                active = false
                return
            }
            env *= decayMul.powInt(frames)
            if (env < 0.0005) active = false
        }

        fun trigger(velocity: Double, open: Boolean, shaker: Boolean, brightnessHz: Double) {
            if (active && abs(lastOut) > 1e-5) {
                declick += lastOut
            }
            this.velocity = velocity
            this.brightnessHz = brightnessHz
            this.attackSamples = when {
                shaker -> 420
                open -> 64
                else -> 40
            }
            val decayMs = when {
                shaker -> 78.0
                open -> 240.0
                else -> 46.0
            }
            this.decayMul = exp(-6.0 / msToSamples(decayMs).coerceAtLeast(1000))
            this.age = 0
            this.env = 1.0
            this.lastOut = 0.0
            this.hpFilter.reset()
            this.active = true
        }

        fun render(noise: Double): Double {
            declick *= 0.992
            if (abs(declick) < 1e-6) declick = 0.0
            if (!active) return declick

            val attack = smoothAttack(age, attackSamples)
            p1 += 3_120.0 * INV_SAMPLE_RATE
            p2 += 4_670.0 * INV_SAMPLE_RATE
            p3 += 6_410.0 * INV_SAMPLE_RATE
            if (p1 >= 1.0) p1 -= 1.0
            if (p2 >= 1.0) p2 -= 1.0
            if (p3 >= 1.0) p3 -= 1.0
            val metal = (fastSinPhase(p1) + fastSinPhase(p2) + fastSinPhase(p3)) * 0.14
            val filtered = hpFilter.highPass(noise * 0.85 + metal, brightnessHz, 0.95)
            airLp += (filtered - airLp) * 0.62

            val out = airLp * env * attack * velocity * 0.28
            env *= decayMul
            age++
            if (env < 0.0004) {
                active = false
            }
            lastOut = out
            return out + declick
        }
    }

    // --- Тональная и тёмная низкочастотная перкуссия ---
    private class PercVoice {
        private var active = false
        private var age = 0
        private var hz = 160.0
        private var velocity = 0.0
        private var pitchDrop = 0.45
        private var metallic = false
        private var darkMode = false
        private var phase1 = 0.0
        private var phase2 = 0.0
        private var pitchEnv = 1.0
        private var env = 1.0
        private var decayMul = 0.999
        private val filter = SvfFilter()
        private var lastOut = 0.0
        private var declick = 0.0
        var echoSend = 0.0
            private set

        fun reset() {
            active = false
            lastOut = 0.0
            declick = 0.0
            filter.reset()
        }

        fun isAlive(): Boolean = active || abs(declick) > 1e-5

        fun fastForward(frames: Int) {
            if (!active) return
            declick = 0.0
            lastOut = 0.0
            age += frames
            if (frames > 30_000) {
                active = false
                return
            }
            env *= decayMul.powInt(frames)
            if (env < 0.0005) active = false
        }

        fun trigger(
            hz: Double,
            velocity: Double,
            decayMs: Double,
            metallic: Boolean,
            pitchDrop: Double,
            echoSend: Double,
            darkMode: Boolean
        ) {
            if (active && abs(lastOut) > 1e-5) {
                declick += lastOut
            }
            this.hz = hz
            this.velocity = velocity
            this.metallic = metallic
            this.darkMode = darkMode
            this.pitchDrop = pitchDrop
            this.echoSend = echoSend
            this.decayMul = exp(-6.0 / msToSamples(decayMs).coerceAtLeast(1200))
            this.age = 0
            this.phase1 = 0.0
            this.phase2 = 0.0
            this.pitchEnv = 1.0
            this.env = 1.0
            this.lastOut = 0.0
            this.filter.reset()
            this.active = true
        }

        fun render(noise: Double): Double {
            declick *= 0.992
            if (abs(declick) < 1e-6) declick = 0.0
            if (!active) return declick

            val attack = smoothAttack(age, 64)
            val instHz = hz * (1.0 + pitchDrop * pitchEnv)
            phase1 += instHz * INV_SAMPLE_RATE
            if (phase1 >= 1.0) phase1 -= 1.0

            val out = if (darkMode) {
                val ratio2 = 1.50
                val hz2 = (instHz * ratio2).coerceAtMost(480.0)
                phase2 += hz2 * INV_SAMPLE_RATE
                if (phase2 >= 1.0) phase2 -= 1.0
                val tone = fastSinPhase(phase1) * 0.80 + fastSinPhase(phase2) * 0.22 * env
                val lowTransient = filter.bandPass(noise, (hz * 1.9).coerceIn(140.0, 380.0), 1.5) * pitchEnv * 0.22
                tanh((tone + lowTransient) * 1.35) * env * attack * velocity * 0.58
            } else {
                val ratio2 = if (metallic) 2.41 else 1.50
                val hz2 = (instHz * ratio2).coerceAtMost(NYQUIST_SAFE)
                phase2 += hz2 * INV_SAMPLE_RATE
                if (phase2 >= 1.0) phase2 -= 1.0
                val tone = fastSinPhase(phase1) * 0.72 + fastSinPhase(phase2) * (if (metallic) 0.34 else 0.20) * env
                val woodTransient = filter.bandPass(noise, (hz * 2.5).coerceIn(300.0, 3_500.0), 1.6) * pitchEnv * 0.18
                (tone + woodTransient) * env * attack * velocity * 0.48
            }

            pitchEnv *= 0.9965
            env *= decayMul
            age++
            if (env < 0.0004) active = false
            lastOut = out
            return out + declick
        }
    }

    // --- Профилированный непрерывный синтезатор для Rhythm.CONTINUOUS ---
    // SUB: физический пульсирующий сабвуферный гул с волнами давления и кривыми погружениями.
    // LOW: плотный клубный Reese/саб-бас с ритмичным пампингом и резонансным фильтром.
    // HIGH: аутентичный непрерывный гул трансформатора/оборудования с биениями и просадками нагрузки.
    // NOISE: многополосный дышащий эмбиент-шум.
    private class DroneEngine {
        private var pRootA = 0.0
        private var pRootB = 0.0
        private var pHarm1 = 0.0
        private var pHarm2 = 0.0
        private var pSub = 0.0

        private var curRootHz = 55.0
        private var targetRootHz = 55.0
        private var curEnclosureHz = 240.0
        private var targetEnclosureHz = 240.0
        private var targetBrightness = 0.5
        private var curBrightness = 0.5

        // Внутренняя огибающая плавного погружения в саб-бас для CONTINUOUS SUB
        private var subDiveEnv = 0.0
        private var subDiveDepth = 0.0

        // Взаимно простые LFO (медленные волны давления/нагрузки + ритмический памп для LOW)
        private var lfo1 = 0.0
        private var lfo2 = 0.31
        private var lfo3 = 0.67
        private var lfo4 = 0.14
        private var pumpPhase = 0.0

        private val mainFilter = SvfFilter()
        private val airLowFilter = SvfFilter()
        private val airMidFilter = SvfFilter()
        private val airHighFilter = SvfFilter()
        private var initialized = false

        fun reset(seed: Int) {
            pRootA = 0.0
            pRootB = 0.25
            pHarm1 = 0.13
            pHarm2 = 0.41
            pSub = 0.07
            lfo1 = (seed and 0xFF) / 256.0
            lfo2 = ((seed ushr 8) and 0xFF) / 256.0
            lfo3 = ((seed ushr 16) and 0xFF) / 256.0
            lfo4 = ((seed ushr 4) and 0xFF) / 256.0
            pumpPhase = 0.0
            subDiveEnv = 0.0
            subDiveDepth = 0.0
            mainFilter.reset()
            airLowFilter.reset()
            airMidFilter.reset()
            airHighFilter.reset()
            initialized = false
        }

        fun fastForward(frames: Long) {
            lfo1 = (lfo1 + frames * (0.097 * INV_SAMPLE_RATE)) % 1.0
            lfo2 = (lfo2 + frames * (0.163 * INV_SAMPLE_RATE)) % 1.0
            lfo3 = (lfo3 + frames * (0.271 * INV_SAMPLE_RATE)) % 1.0
            lfo4 = (lfo4 + frames * (0.061 * INV_SAMPLE_RATE)) % 1.0
            pumpPhase = (pumpPhase + frames * (2.0 * INV_SAMPLE_RATE)) % 1.0
            if (frames > 8_000L) {
                curRootHz = targetRootHz
                curEnclosureHz = targetEnclosureHz
                curBrightness = targetBrightness
                subDiveEnv = 0.0
            }
        }

        fun setHarmony(
            settings: GeneratorSettings,
            rootHz: Double,
            chordSemi1: Int,
            chordSemi2: Int,
            chordSemi3: Int,
            brightness: Double,
            triggerSubDive: Boolean
        ) {
            val nextRoot = when (settings.signal) {
                Signal.SUB -> {
                    if (settings.motion > 0) MusicTheory.bassHzFor(settings, chordSemi1, rootHz)
                    else settings.hz.toDouble()
                }
                Signal.LOW -> {
                    if (settings.motion > 0) MusicTheory.bassHzFor(settings, chordSemi1, rootHz)
                    else settings.hz.toDouble()
                }
                Signal.HIGH -> MusicTheory.transformerFundamentalHz(settings.hz)
                Signal.NOISE -> rootHz
            }
            val nextEnclosure = when (settings.signal) {
                Signal.HIGH -> MusicTheory.transformerEnclosureHz(settings.hz)
                else -> (chordSemi2 + chordSemi3).toDouble() // не используется в не-HIGH, держим стабильным
            }

            targetRootHz = nextRoot
            targetEnclosureHz = nextEnclosure
            targetBrightness = brightness.coerceIn(0.15, 1.0)
            if (triggerSubDive && settings.signal == Signal.SUB && settings.motion > 0) {
                subDiveEnv = 1.0
                subDiveDepth = (0.35 + (settings.motion / 12.0) * 0.75).coerceAtMost(1.1)
            }
            if (!initialized) {
                curRootHz = targetRootHz
                curEnclosureHz = targetEnclosureHz
                curBrightness = targetBrightness
                initialized = true
            }
        }

        fun render(settings: GeneratorSettings, noise: Double): Double {
            // Плавное скольжение при смене частоты или фразы без щелчков
            val glideRate = if (settings.signal == Signal.HIGH) 0.00018 else 0.000075
            curRootHz += (targetRootHz - curRootHz) * glideRate
            curEnclosureHz += (targetEnclosureHz - curEnclosureHz) * 0.00018
            curBrightness += (targetBrightness - curBrightness) * 0.00008

            lfo1 += 0.097 * INV_SAMPLE_RATE
            lfo2 += 0.163 * INV_SAMPLE_RATE
            lfo3 += 0.271 * INV_SAMPLE_RATE
            lfo4 += 0.061 * INV_SAMPLE_RATE
            if (lfo1 >= 1.0) lfo1 -= 1.0
            if (lfo2 >= 1.0) lfo2 -= 1.0
            if (lfo3 >= 1.0) lfo3 -= 1.0
            if (lfo4 >= 1.0) lfo4 -= 1.0

            val b1 = 0.5 + 0.5 * fastSinPhase(lfo1)
            val b2 = 0.5 + 0.5 * fastSinPhase(lfo2)
            val b3 = 0.5 + 0.5 * fastSinPhase(lfo3)
            val b4 = 0.5 + 0.5 * fastSinPhase(lfo4)

            return when (settings.signal) {
                Signal.NOISE -> {
                    val lowOcean = airLowFilter.lowPass(noise, 140.0 + 180.0 * b1, 0.85) * (0.58 + 0.25 * b4)
                    val midWind = airMidFilter.bandPass(noise, 340.0 + 680.0 * b2, 1.8) * (0.36 + 0.28 * b3)
                    val highAir = airHighFilter.bandPass(noise, 1_900.0 + 2_200.0 * b3, 1.3) * (0.14 + 0.16 * b1)
                    pHarm1 += (curRootHz * 2.0).coerceIn(90.0, 260.0) * INV_SAMPLE_RATE
                    if (pHarm1 >= 1.0) pHarm1 -= 1.0
                    val subtleResonance = fastSinPhase(pHarm1) * 0.09 * (0.4 + 0.6 * b2)
                    (lowOcean + midWind + highAir + subtleResonance) * 0.88
                }
                Signal.SUB -> {
                    // Физический сабвуферный раскат с медленными волнами давления и кривыми погружениями
                    if (subDiveEnv > 1e-5) {
                        subDiveEnv *= 0.99992 // ~0.85 с плавный провал в глубокий саб
                    } else {
                        subDiveEnv = 0.0
                    }
                    val diveFactor = 1.0 + subDiveDepth * subDiveEnv * subDiveEnv
                    val subHz = (curRootHz * diveFactor).coerceIn(15.0, 115.0)
                    // Медленные физические биения корпуса (0.35–0.85 Гц)
                    val beatHz = 0.35 + 0.50 * b4
                    pRootA += subHz * INV_SAMPLE_RATE
                    pRootB += (subHz + beatHz) * INV_SAMPLE_RATE
                    if (pRootA >= 1.0) pRootA -= 1.0
                    if (pRootB >= 1.0) pRootB -= 1.0

                    val fundamental = fastSinPhase(pRootA) * 0.66 + fastSinPhase(pRootB) * 0.40
                    val h2 = if (subHz * 2.0 < 185.0) fastSinPhase(pRootA * 2.0) * (0.20 + 0.16 * b2) else 0.0
                    val h3 = if (subHz * 3.0 < 190.0) fastSinPhase(pRootA * 3.0) * (0.07 + 0.06 * b3) else 0.0
                    val driven = tanh((fundamental + h2 + h3 + 0.05) * 1.48) - tanh(0.05 * 1.48)
                    val pressureWave = 0.68 + 0.32 * (0.65 * b1 + 0.35 * b3)
                    val cutoff = (95.0 + 95.0 * curBrightness * (0.4 + 0.6 * b2)).coerceIn(85.0, 195.0)
                    mainFilter.lowPass(driven * pressureWave, cutoff, 1.05) * 0.92
                }
                Signal.LOW -> {
                    // Тёмная непрерывная клубная басовая стена (Reese + саб-октава + ритмический памп + резонансный ФНЧ)
                    val pumpHz = (settings.bpm / 60.0).coerceIn(1.2, 3.2)
                    pumpPhase += pumpHz * INV_SAMPLE_RATE
                    if (pumpPhase >= 1.0) pumpPhase -= 1.0
                    // Энергичный памп-вобл (откат и ударный накат)
                    val pumpRaw = 0.5 - 0.5 * fastSinPhase(pumpPhase)
                    val pumpShape = 0.54 + 0.46 * (pumpRaw * pumpRaw)

                    val f0 = curRootHz.coerceIn(20.0, 250.0)
                    pRootA += f0 * INV_SAMPLE_RATE
                    pRootB += (f0 * 1.0076) * INV_SAMPLE_RATE
                    pHarm1 += (f0 * 0.9932) * INV_SAMPLE_RATE
                    val subOctHz = if (f0 >= 56.0) f0 * 0.5 else f0
                    pSub += subOctHz * INV_SAMPLE_RATE
                    if (pRootA >= 1.0) pRootA -= 1.0
                    if (pRootB >= 1.0) pRootB -= 1.0
                    if (pHarm1 >= 1.0) pHarm1 -= 1.0
                    if (pSub >= 1.0) pSub -= 1.0

                    val reese1 = (fastSinPhase(pRootA) + fastSinPhase(pRootB) + fastSinPhase(pHarm1)) * 0.34
                    val subAnchor = fastSinPhase(pSub) * 0.36
                    val h2 = if (f0 * 2.0 < 600.0) (fastSinPhase(pRootA * 2.0) + fastSinPhase(pRootB * 2.0)) * 0.22 else 0.0
                    val h3 = if (f0 * 3.0 < 600.0) (fastSinPhase(pRootA * 3.0) - fastSinPhase(pHarm1 * 3.0)) * 0.14 else 0.0
                    val h4 = if (f0 * 4.0 < 600.0) fastSinPhase(pRootA * 4.0) * 0.09 else 0.0

                    val pre = tanh((reese1 + subAnchor + h2 + h3 + h4 + 0.04) * 1.45) - tanh(0.04 * 1.45)
                    val sweepCut = (125.0 + 360.0 * curBrightness * (0.35 + 0.65 * b2) * (0.65 + 0.35 * pumpRaw))
                        .coerceIn(minOf(maxOf(f0 * 1.35, 110.0), 520.0), 540.0)
                    val filtered = mainFilter.lowPass(pre, sweepCut, 1.55 + 0.65 * b3)
                    tanh(filtered * 1.25) * pumpShape * 0.88
                }
                Signal.HIGH -> {
                    // Аутентичный непрерывный гул силового трансформатора / тяжёлой электроустановки
                    val f0 = curRootHz.coerceIn(50.0, 240.0)
                    val enclosureHz = curEnclosureHz.coerceIn(155.0, 980.0)
                    val bright = MusicTheory.transformerBrightness(settings.hz)
                    // Медленные амплитудные биения катушек (0.5–2.6 Гц)
                    val beatHz = 0.55 + 1.85 * b3
                    pRootA += f0 * INV_SAMPLE_RATE
                    pRootB += (f0 + beatHz) * INV_SAMPLE_RATE
                    if (pRootA >= 1.0) pRootA -= 1.0
                    if (pRootB >= 1.0) pRootB -= 1.0

                    // Суб-вибрация корпуса для более высоких трансформаторов
                    val chassisSub = if (f0 > 95.0) {
                        pSub += (f0 * 0.5) * INV_SAMPLE_RATE
                        if (pSub >= 1.0) pSub -= 1.0
                        fastSinPhase(pSub) * 0.16
                    } else 0.0

                    val h1 = (fastSinPhase(pRootA) + fastSinPhase(pRootB)) * 0.38
                    val h2 = (fastSinPhase(pRootA * 2.0) + fastSinPhase(pRootB * 2.0)) * 0.32
                    val h3 = fastSinPhase(pRootA * 3.0) * (0.19 + 0.06 * bright)
                    val h4 = fastSinPhase(pRootB * 4.0) * (0.11 + 0.05 * bright)
                    val h5 = fastSinPhase(pRootA * 5.0) * (0.07 + 0.07 * bright)
                    val h7 = if (f0 * 7.0 < NYQUIST_SAFE) fastSinPhase(pRootA * 7.0) * (0.03 + 0.06 * bright) else 0.0

                    val coreSat = tanh((chassisSub + h1 + h2 + h3 + h4 + h5 + h7) * 1.35)
                    val housingRes = mainFilter.bandPass(coreSat, enclosureHz * (0.92 + 0.16 * b2), 1.50)
                    val electricGrit = airMidFilter.lowPass(noise, (enclosureHz * 1.25).coerceIn(220.0, 1_300.0), 1.4) *
                        (0.035 + 0.045 * bright) * (0.7 + 0.3 * b1)

                    // Медленные циклы электрической нагрузки + сглаживание кожухом (убирает резкий ВЧ-песок)
                    val loadCycle = 0.72 + 0.28 * (0.6 * b1 + 0.4 * b4)
                    val rawHum = (coreSat * 0.56 + housingRes * 0.54 + electricGrit) * loadCycle * 0.94
                    airHighFilter.lowPass(rawHum, (enclosureHz * 1.85).coerceIn(360.0, 1_650.0), 0.80)
                }
            }
        }
    }

    // --- Тёплое двухточечное эхо с ФНЧ в обратной связи ---
    private class EchoLine {
        private val buffer = DoubleArray(BUFFER_SIZE)
        private var writeIdx = 0
        private var delaySamples1 = 16_000
        private var delaySamples2 = 10_600
        private var feedback = 0.32
        private var wetLevel = 0.22
        private var dampState = 0.0

        fun reset() {
            buffer.fill(0.0)
            writeIdx = 0
            dampState = 0.0
        }

        fun configure(delayMs: Double, feedback: Double, wetLevel: Double) {
            val d1 = msToSamples(delayMs.coerceIn(75.0, 620.0)).coerceIn(1_600, BUFFER_SIZE - 2)
            delaySamples1 = d1
            delaySamples2 = (d1 * 2 / 3).coerceIn(1_000, BUFFER_SIZE - 2)
            this.feedback = feedback.coerceIn(0.0, 0.62)
            this.wetLevel = wetLevel.coerceIn(0.0, 0.48)
        }

        fun process(input: Double): Double {
            if (wetLevel <= 1e-6 && feedback <= 1e-6 && abs(dampState) < 1e-9) {
                buffer[writeIdx] = 0.0
                writeIdx = (writeIdx + 1) and BUFFER_MASK
                return 0.0
            }
            val idx1 = (writeIdx - delaySamples1) and BUFFER_MASK
            val idx2 = (writeIdx - delaySamples2) and BUFFER_MASK
            val tap1 = buffer[idx1]
            val tap2 = buffer[idx2]
            dampState += (tap1 - dampState) * 0.26
            val nextVal = input + dampState * feedback
            buffer[writeIdx] = if (abs(nextVal) < 1e-15) 0.0 else nextVal
            writeIdx = (writeIdx + 1) and BUFFER_MASK
            return (tap1 * 0.65 + tap2 * 0.35) * wetLevel
        }

        private companion object {
            private const val BUFFER_SIZE = 32_768
            private const val BUFFER_MASK = BUFFER_SIZE - 1
        }
    }

    companion object {
        const val VOICE_COUNT = 8
        const val BASS_START = 0
        const val BASS_END = 2
        const val PAD_START = 2
        const val PAD_END = 5
        const val LEAD_START = 5
        const val LEAD_END = 8

        const val TIMBRE_BASS = 0
        const val TIMBRE_PAD = 1
        const val TIMBRE_PLUCK = 2
        const val TIMBRE_BELL = 3
        const val TIMBRE_PULSE = 4
        const val TIMBRE_NOISE_TEXTURE = 5
        const val TIMBRE_SUB_BOOM = 6
        const val TIMBRE_SUB_DIVE = 7
        const val TIMBRE_CLUB_BASS = 8
        const val TIMBRE_TRANSFORMER_HUM = 9

        const val PITCH_CURVE_NONE = 0
        const val PITCH_CURVE_EXP_DIVE = 1
        const val PITCH_CURVE_S_PLUNGE = 2
        const val PITCH_CURVE_GLIDE = 3
        const val PITCH_CURVE_RISE = 4

        const val INST_BASS = 1 shl 0
        const val INST_PAD = 1 shl 1
        const val INST_LEAD = 1 shl 2
        const val INST_EXTRA = 1 shl 3
        const val INST_KICK = 1 shl 4
        const val INST_SNARE = 1 shl 5
        const val INST_HAT = 1 shl 6
        const val INST_PERC = 1 shl 7
        const val INST_DRONE = 1 shl 8

        private const val DEFAULT_NOISE_SEED = -7046029254386353131L
        private const val INV_SAMPLE_RATE = 1.0 / SAMPLE_RATE
        private const val NYQUIST_SAFE = 18_500.0
        private const val GAIN_SMOOTH = 0.006
        private const val MAX_PCM_AMPLITUDE = 28_000.0
        private const val MAX_PCM_AMPLITUDE_INT = 28_000
        private const val MASTER_LFO_INC = 0.071 / SAMPLE_RATE
        private const val MIN_ATTACK_SAMPLES = 72   // >= 1.5 мс гарантирует отсутствие щелчка
        private const val MIN_RELEASE_SAMPLES = 720 // >= 15 мс плавный хвост без обрыва

        private const val STAGE_OFF = 0
        private const val STAGE_ATTACK = 1
        private const val STAGE_DECAY = 2
        private const val STAGE_RELEASE = 3

        private const val SIN_BITS = 13
        private const val SIN_SIZE = 1 shl SIN_BITS
        private const val SIN_MASK = SIN_SIZE - 1
        private const val SIN_SIZE_D = SIN_SIZE.toDouble()
        private const val INV_2_23 = 1.0 / 8_388_608.0
        private val SIN_TABLE = DoubleArray(SIN_SIZE + 1) { i ->
            sin(i * (2.0 * PI / SIN_SIZE))
        }

        private fun fastSinPhase(phase01: Double): Double {
            val scaled = phase01 * SIN_SIZE_D
            val idx = scaled.toInt()
            val ti = idx and SIN_MASK
            val a = SIN_TABLE[ti]
            return a + (SIN_TABLE[ti + 1] - a) * (scaled - idx)
        }

        private fun smoothAttack(age: Int, attackSamples: Int): Double {
            if (age >= attackSamples) return 1.0
            val t = age.toDouble() / attackSamples
            return t * t * (3.0 - 2.0 * t)
        }

        private fun msToSamples(ms: Double): Int = (ms * (SAMPLE_RATE / 1000.0)).toInt()

        private fun Double.powInt(exp: Int): Double {
            if (exp <= 0) return 1.0
            var result = 1.0
            var base = this
            var e = exp
            while (e > 0) {
                if ((e and 1) != 0) result *= base
                base *= base
                e = e ushr 1
            }
            return result
        }
    }
}
