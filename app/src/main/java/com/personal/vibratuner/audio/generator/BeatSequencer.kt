package com.personal.vibratuner.audio.generator

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Профилированный секвенсор и режиссёр аранжировки для всех 5 стилей [Rhythm] и 4 типов [Signal].
 *
 * Вместо универсального эмбиент-шаблона диспетчеризирует аранжировку по [Signal]:
 * - [Signal.SUB]: экстремальный сабвуферный бас — долгие взрывы-бумы, кривые погружения по питчу,
 *   быстрые 16-е серии ударов и микропаузы перед дропом (полный запрет пэдов, колоколов, снэйров, хэтов).
 * - [Signal.LOW]: энергичный тяжёлый клубный бас (Hard Techno, Dark Bass House, Phonk/808, Warehouse)
 *   строго в низком и низко-среднем регистре с сайдчейн-пампингом, 4/8-тактовыми разгонами/дропами
 *   и тёмной перкуссией (полный запрет ВЧ-мелодий, колоколов и ярких хэтов).
 * - [Signal.HIGH]: индустриальный гул силовых трансформаторов и тяжёлой техники
 *   (биения, пульсация турбин/компрессоров, щелчки реле/соленоидов, скачки напряжения; ноль музыкальных аккордов).
 * - [Signal.NOISE]: атмосферная многослойная шумовая перкуссия и фильтрованные текстуры.
 *
 * Важно: все обращения к [random] выполняются независимо от того, передан ли [SynthEngine],
 * чтобы быстрая перемотка `seekTo` сохраняла точную детерминированную синхронизацию с рендером.
 */
internal class BeatSequencer(private val random: Random) {
    private lateinit var settings: GeneratorSettings

    // Основной счётчик до следующего события в отсчётах PCM
    internal var remaining = 0
        private set
    private var remainder = 0

    // Независимый второй счётчик для контр-потока в Rhythm.RANDOM
    private var secondaryRemaining = 0

    // Тактовая позиция и развитие
    private var step = 0
    private var bar = 0
    private var phraseEventCount = 0

    // «Личность» трека (инициализируется один раз из random)
    private var personalityReady = false
    private lateinit var scale: IntArray
    private lateinit var clubScale: IntArray
    private lateinit var progression: IntArray
    private lateinit var clubProgression: IntArray
    private var noiseRootHz: Double = 65.41
    private var kitVariant: Int = 0
    private var subPhraseVariant: Int = 0
    private var machineVariant: Int = 0
    private var hitVariant: Int = 0
    private var pulseVariant: Int = 0
    private var arpMode: Int = 0
    private var preferClap: Boolean = false
    private val motif = IntArray(8)
    private var swingCarrySamples: Int = 0

    // Активное состояние текущего такта
    private var currentChordRootDegree: Int = 0
    private var currentChordSemis: IntArray = intArrayOf(0, 3, 7)
    private var activeGrooveBassMask: Int = 0x1111
    private var activeGrooveKickMask: Int = 0x1111
    private var lastClubBassHz: Double = 55.0

    // Наблюдаемые поля для обратной совместимости и юнит-тестов
    var pitch: Double = 1.0
        private set
    var attack: Boolean = false
        private set

    private fun ensurePersonality(s: GeneratorSettings) {
        if (personalityReady) return
        personalityReady = true
        val scaleWeights = intArrayOf(0, 0, 1, 1, 2, 2, 3, 4, 5, 6)
        scale = MusicTheory.SCALES[scaleWeights[random.nextInt(scaleWeights.size)]]
        clubScale = MusicTheory.CLUB_SCALES[random.nextInt(MusicTheory.CLUB_SCALES.size)]
        progression = if (scale.size == 7) {
            MusicTheory.PROGRESSIONS_7[random.nextInt(MusicTheory.PROGRESSIONS_7.size)]
        } else {
            MusicTheory.PROGRESSIONS_5[random.nextInt(MusicTheory.PROGRESSIONS_5.size)]
        }
        clubProgression = MusicTheory.CLUB_PROGRESSIONS[random.nextInt(MusicTheory.CLUB_PROGRESSIONS.size)]
        noiseRootHz = MusicTheory.baseRootHz(s, random)
        kitVariant = random.nextInt(12)
        subPhraseVariant = random.nextInt(MusicTheory.SUB_PHRASES.size)
        machineVariant = random.nextInt(MusicTheory.MACHINE_PATTERNS.size)
        hitVariant = random.nextInt(MusicTheory.HIT_PATTERNS.size)
        pulseVariant = random.nextInt(MusicTheory.PULSE_PATTERNS.size)
        arpMode = random.nextInt(4)
        preferClap = random.nextBoolean()

        val motifTemplates = arrayOf(
            intArrayOf(0, 1, 3, 0, 4, 3, 1, 0),
            intArrayOf(0, 4, 1, 5, 3, 1, 0, -1),
            intArrayOf(0, 0, 3, 4, 1, 0, 5, 3),
            intArrayOf(0, 2, 4, 2, 3, 1, 0, -1),
            intArrayOf(0, 3, 1, 4, 0, 5, 3, 1),
            intArrayOf(0, 1, 0, 4, 3, 1, 0, 2)
        )
        val baseMotif = motifTemplates[random.nextInt(motifTemplates.size)]
        for (i in motif.indices) {
            motif[i] = baseMotif[i]
        }
        lastClubBassHz = s.hz.toDouble().coerceIn(20.0, 250.0)
    }

    fun configure(next: GeneratorSettings, synth: SynthEngine? = null) {
        ensurePersonality(next)
        val firstInit = !::settings.isInitialized
        val rhythmChanged = firstInit || settings.rhythm != next.rhythm
        val signalOrToneChanged = !firstInit && (
            settings.signal != next.signal ||
                settings.hz != next.hz ||
                settings.motion != next.motion
            )
        if (rhythmChanged) {
            remaining = 0
            remainder = 0
            secondaryRemaining = 0
            step = 0
            bar = 0
            phraseEventCount = 0
            swingCarrySamples = 0
        } else if (next.bpm != settings.bpm) {
            remainder = 0
            swingCarrySamples = 0
        } else if (next.rhythm == Rhythm.RANDOM && next.maxGapMs < settings.maxGapMs) {
            remaining = minOf(remaining, next.maxGapMs * (SAMPLE_RATE / 1000))
        }
        settings = next
        if (synth != null) {
            configureEchoForStyle(next, synth)
            if (next.rhythm == Rhythm.CONTINUOUS && (rhythmChanged || signalOrToneChanged)) {
                pushDroneHarmony(next, synth, triggerSubDive = false)
            }
        }
    }

    /** Число отсчётов до ближайшего события (основного или контр-потока). */
    fun samplesUntilNextEvent(): Int {
        if (settings.rhythm == Rhythm.RANDOM && secondaryRemaining > 0) {
            return minOf(remaining, secondaryRemaining)
        }
        return remaining
    }

    /**
     * Продвигает секвенсор на 1 отсчёт. Если [synth] != null — запускает голоса в движке.
     * Если [synth] == null — используется в быстрой перемотке `seekTo` и тестах тактовой сетки.
     */
    fun advance(synth: SynthEngine? = null) {
        attack = false
        if (remaining == 0) {
            schedulePrimary(synth)
        }
        remaining--

        if (settings.rhythm == Rhythm.RANDOM) {
            if (secondaryRemaining == 0) {
                scheduleRandomSecondary(synth)
            }
            secondaryRemaining--
        }
    }

    /** Пропускает [count] отсчётов строго внутри интервала до ближайшего события. */
    fun skipInsideStep(count: Int) {
        remaining -= count
        if (settings.rhythm == Rhythm.RANDOM) {
            secondaryRemaining -= count
        }
        attack = false
    }

    private fun configureEchoForStyle(s: GeneratorSettings, synth: SynthEngine) {
        // Для SUB и LOW эхо полностью отключено: максимально плотный, сухой, ударный бас без эмбиент-каши
        when (s.signal) {
            Signal.SUB -> {
                synth.configureEcho(180.0, 0.0, 0.0)
                return
            }
            Signal.LOW -> {
                synth.configureEcho(160.0, 0.0, 0.0)
                return
            }
            Signal.HIGH -> {
                // Короткий металлический резонанс промышленного помещения/кожуха
                val delayMs = if (s.rhythm == Rhythm.HITS) 115.0 else 95.0
                val wet = if (s.rhythm == Rhythm.CONTINUOUS) 0.05 else 0.09
                synth.configureEcho(delayMs, 0.16, wet)
                return
            }
            Signal.NOISE -> Unit
        }
        val quarterMs = 60_000.0 / s.bpm
        val dottedEighthMs = (quarterMs * 0.75).coerceIn(140.0, 560.0)
        when (s.rhythm) {
            Rhythm.GROOVE -> synth.configureEcho(dottedEighthMs, 0.30, 0.22)
            Rhythm.BEATS -> synth.configureEcho(dottedEighthMs, 0.38, 0.28)
            Rhythm.HITS -> synth.configureEcho((quarterMs * 0.5).coerceIn(150.0, 480.0), 0.32, 0.24)
            Rhythm.RANDOM -> {
                val avgGap = ((s.minGapMs + s.maxGapMs) * 0.5).coerceIn(220.0, 540.0)
                synth.configureEcho(avgGap, 0.42, 0.30)
            }
            Rhythm.CONTINUOUS -> synth.configureEcho(430.0, 0.42, 0.26)
        }
    }

    private fun schedulePrimary(synth: SynthEngine?) = with(settings) {
        when (rhythm) {
            Rhythm.GROOVE -> {
                val baseStep = nextSixteenthSamples(bpm)
                val swingAmt = computeGrooveSwing()
                val stepSamples = applySwing(baseStep, step, swingAmt)
                remaining = stepSamples
                when (signal) {
                    Signal.SUB -> scheduleGrooveSub(stepSamples, synth)
                    Signal.LOW -> scheduleGrooveLow(stepSamples, synth)
                    Signal.HIGH -> scheduleGrooveHigh(stepSamples, synth)
                    Signal.NOISE -> scheduleGrooveNoise(stepSamples, synth)
                }
                nextStep()
            }
            Rhythm.BEATS -> {
                val stepSamples = nextSixteenthSamples(bpm)
                remaining = stepSamples
                when (signal) {
                    Signal.SUB -> scheduleBeatsSub(stepSamples, synth)
                    Signal.LOW -> scheduleBeatsLow(stepSamples, synth)
                    Signal.HIGH -> scheduleBeatsHigh(stepSamples, synth)
                    Signal.NOISE -> scheduleBeatsNoise(stepSamples, synth)
                }
                nextStep()
            }
            Rhythm.HITS -> {
                val stepSamples = nextSixteenthSamples(bpm)
                remaining = stepSamples
                when (signal) {
                    Signal.SUB -> scheduleHitsSub(stepSamples, synth)
                    Signal.LOW -> scheduleHitsLow(stepSamples, synth)
                    Signal.HIGH -> scheduleHitsHigh(stepSamples, synth)
                    Signal.NOISE -> scheduleHitsNoise(stepSamples, synth)
                }
                nextStep()
            }
            Rhythm.RANDOM -> {
                val gapMs = random.nextInt(minGapMs, maxGapMs + 1)
                remaining = gapMs * (SAMPLE_RATE / 1000)
                if (secondaryRemaining == 0 && phraseEventCount == 0) {
                    secondaryRemaining = ((gapMs * 0.62).toInt().coerceIn(85, 2_400)) * (SAMPLE_RATE / 1000)
                }
                when (signal) {
                    Signal.SUB -> scheduleRandomPrimarySub(gapMs, synth)
                    Signal.LOW -> scheduleRandomPrimaryLow(gapMs, synth)
                    Signal.HIGH -> scheduleRandomPrimaryHigh(gapMs, synth)
                    Signal.NOISE -> scheduleRandomPrimaryNoise(gapMs, synth)
                }
                phraseEventCount++
            }
            Rhythm.CONTINUOUS -> {
                val phraseSeconds = random.nextDouble(3.6, 5.4)
                remaining = (phraseSeconds * SAMPLE_RATE).toInt()
                scheduleContinuousEvolution(synth)
                bar++
            }
        }
    }

    private fun nextSixteenthSamples(bpm: Int): Int {
        val numerator = SAMPLE_RATE * 15 + remainder
        remainder = numerator % bpm
        return numerator / bpm
    }

    private fun computeGrooveSwing(): Double {
        if (settings.variety < 15) return 0.0
        val baseSwing = when (settings.signal) {
            Signal.LOW -> MusicTheory.CLUB_KITS[kitVariant % MusicTheory.CLUB_KITS.size].swing
            Signal.SUB -> 0.04
            Signal.HIGH -> 0.0
            Signal.NOISE -> selectNoiseKit(settings.bpm).swing
        }
        return baseSwing * (settings.variety / 100.0)
    }

    private fun applySwing(baseSamples: Int, stepIdx: Int, swing: Double): Int {
        if (swing <= 0.001) {
            swingCarrySamples = 0
            return baseSamples
        }
        return if (stepIdx % 2 == 0) {
            val delta = (baseSamples * swing).toInt().coerceAtMost(baseSamples / 4)
            swingCarrySamples = delta
            baseSamples + delta
        } else {
            val delta = swingCarrySamples
            swingCarrySamples = 0
            (baseSamples - delta).coerceAtLeast(baseSamples / 2)
        }
    }

    private fun nextStep() {
        step = (step + 1) % 16
        if (step == 0) bar++
    }

    private fun selectNoiseKit(bpm: Int): MusicTheory.GrooveKit {
        val pool = when {
            bpm <= 88 -> MusicTheory.DOWNTEMPO_KITS
            bpm <= 132 -> MusicTheory.MID_KITS
            else -> MusicTheory.FAST_KITS
        }
        return pool[kitVariant % pool.size]
    }

    private fun updateBarHarmony(barIndex: Int, allowProgression: Boolean, darkClub: Boolean) {
        val activeScale = if (darkClub) clubScale else scale
        val activeProg = if (darkClub) clubProgression else progression
        val deg = if (allowProgression) {
            activeProg[barIndex % activeProg.size]
        } else {
            0
        }
        currentChordRootDegree = deg
        val useSeventh = allowProgression && (barIndex % 4 == 3 || barIndex % 8 == 5)
        currentChordSemis = MusicTheory.chordSemitones(activeScale, deg, useSeventh)
    }

    private fun currentSection(varietyFrac: Double): MusicTheory.Section {
        if (varietyFrac < 0.18) return MusicTheory.Section.GROOVE_A
        return MusicTheory.SONG_FORM[(bar / 4) % MusicTheory.SONG_FORM.size]
    }

    // =========================================================================
    // ПРОФИЛЬ A: Signal.SUB — «Сабвуферный экстремальный низкий бас»
    // Запрещены: пэды, щипки, колокола, яркие снэйры, хэты.
    // =========================================================================
    private fun scheduleGrooveSub(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val change = variety / 100.0
        val drums = percussion / 100.0
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val section = currentSection(change)
        val phraseIdx = (subPhraseVariant + (bar / 4)) % MusicTheory.SUB_PHRASES.size
        val phrase = MusicTheory.SUB_PHRASES[phraseIdx]
        val isDropBar = (bar % 4 == 0)
        val isFillBar = (bar % 4 == 3) && change > 0.25

        if (step == 0) {
            updateBarHarmony(bar, allowProgression = change > 0.12, darkClub = true)
        }

        // Регулярный режим при variety == 0 (строго четверти 0x1111)
        if (change < 0.05) {
            if (step % 4 == 0) {
                attack = true
                val subHz = hz.toDouble().coerceIn(15.0, 80.0)
                pitch = 1.0
                if (synth != null) {
                    val holdMs = (stepMs * (1.2 + 2.6 * lenFrac)).coerceIn(90.0, 1_600.0)
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_SUB_BOOM,
                        hz = subHz,
                        velocity = if (step == 0) 1.05 else 0.88,
                        attackMs = 4.5,
                        decayMs = holdMs * 0.65,
                        sustain = 0.72,
                        holdMs = holdMs,
                        releaseMs = 95.0 + 180.0 * lenFrac,
                        filterCutoffHz = 125.0 + 55.0 * lenFrac,
                        filterEnvHz = 45.0,
                        filterQ = 1.0,
                        echoSend = 0.0,
                        sidechainDepth = 0.0,
                        drive = 1.65
                    )
                    if (drums > 0.05) {
                        synth.triggerKick(
                            baseHz = subHz,
                            velocity = (0.70 + 0.35 * drums),
                            decayMs = 240.0 + 700.0 * lenFrac,
                            punchRatio = 2.6,
                            sidechainStrength = 0.25 * drums,
                            darkMode = true,
                            drive = 1.55
                        )
                    }
                }
            }
            return@with
        }

        val bit = 1 shl step
        val rootSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree)
        val roll = random.nextDouble()
        val diveVariantRoll = random.nextInt(3)
        val jitter = random.nextDouble(-0.05, 0.07)

        // Микропауза / вдох прямо перед мощным дропом
        if (step == phrase.breathStep && isFillBar && change > 0.35) {
            synth?.chokeVoices(SynthEngine.BASS_START, SynthEngine.PAD_END, releaseMs = 26.0)
            return@with
        }

        val isBoom = (phrase.booms and bit) != 0 || (step == 0)
        val isDive = (phrase.dives and bit) != 0 || (isFillBar && step == 8 && roll < 0.65)
        val isBurst = (phrase.bursts and bit) != 0 || (isFillBar && step in 11..14 && roll < 0.55 + 0.4 * change)
        val isSubKick = (phrase.kicks and bit) != 0

        if (isBoom) {
            attack = true
            val boomSemi = if (step == 0) rootSemi else MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree + 3) - 12
            val targetHz = MusicTheory.bassHzFor(settings, boomSemi, noiseRootHz)
            pitch = (targetHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                // Басовый взрыв: нелинейная шкала length создаёт резкий контраст между короткими ударами и 2.3-с раскатами
                val lenCurve = lenFrac * lenFrac
                val boomHoldMs = (80.0 + 2_150.0 * lenCurve * (if (isDropBar && step == 0) 1.08 else 0.80))
                    .coerceIn(75.0, 2_350.0)
                val impactStartHz = if (motion > 0) {
                    MusicTheory.shiftHz(targetHz, (5 + motion / 2).coerceIn(5, 12)).coerceAtMost(135.0)
                } else {
                    (targetHz * 1.45).coerceAtMost(115.0)
                }
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_SUB_BOOM,
                    hz = targetHz,
                    velocity = (if (isDropBar && step == 0) 1.12 else 0.96) + jitter * 0.5,
                    attackMs = 4.0,
                    decayMs = (boomHoldMs * 0.60).coerceIn(60.0, 1_100.0),
                    sustain = 0.25 + 0.58 * lenFrac,
                    holdMs = boomHoldMs,
                    releaseMs = 45.0 + 360.0 * lenCurve,
                    filterCutoffHz = 110.0 + 75.0 * section.filterLift,
                    filterEnvHz = 65.0,
                    filterQ = 1.15,
                    echoSend = 0.0,
                    sidechainDepth = 0.0,
                    startHz = impactStartHz,
                    pitchEnvMs = 55.0 + 140.0 * lenFrac,
                    pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                    wobbleRateHz = if (lenFrac > 0.50) (bpm / 60.0) * 0.5 else 0.0,
                    wobbleDepth = if (lenFrac > 0.50) 0.42 else 0.0,
                    drive = 1.85
                )

                // Мощный сабвуферный удар-взрыв бочкой
                val kickWeight = 0.45 + 0.55 * drums
                synth.triggerKick(
                    baseHz = targetHz.coerceIn(15.0, 62.0),
                    velocity = (if (step == 0) 1.10 else 0.92) * kickWeight,
                    decayMs = (130.0 + 2_250.0 * lenCurve).coerceIn(120.0, 2_450.0),
                    punchRatio = 2.8 + 1.2 * drums,
                    sidechainStrength = 0.35 * drums,
                    darkMode = true,
                    drive = 1.75
                )
            }
        } else if (isDive) {
            attack = true
            // Кривое погружение в бас ("погружение в бас по кривой")
            val diveRangeSt = if (motion > 0) (8 + motion).coerceIn(10, 18) else 6
            val destSemi = if (motion > 0) -minOf(motion, 5) else 0
            val destHz = MusicTheory.bassHzFor(settings, destSemi, noiseRootHz).coerceIn(16.0, 52.0)
            val startHz = MusicTheory.shiftHz(destHz, diveRangeSt).coerceIn(destHz * 1.4, 155.0)
            pitch = (destHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                val lenCurve = lenFrac * lenFrac
                val curve = if (diveVariantRoll == 0) SynthEngine.PITCH_CURVE_S_PLUNGE else SynthEngine.PITCH_CURVE_EXP_DIVE
                val diveMs = (stepMs * (1.2 + 4.8 * lenCurve)).coerceIn(130.0, 1_150.0)
                val holdMs = (diveMs * (0.95 + 0.35 * lenFrac)).coerceIn(125.0, 1_650.0)
                synth.triggerVoice(
                    slotStart = SynthEngine.PAD_START,
                    slotEnd = SynthEngine.PAD_START + 2,
                    timbre = SynthEngine.TIMBRE_SUB_DIVE,
                    hz = destHz,
                    velocity = 1.05 + jitter * 0.5,
                    attackMs = 6.0,
                    decayMs = diveMs * 0.85,
                    sustain = 0.28 + 0.50 * lenFrac,
                    holdMs = holdMs,
                    releaseMs = 55.0 + 320.0 * lenCurve,
                    filterCutoffHz = 120.0 + 70.0 * section.filterLift,
                    filterEnvHz = 75.0,
                    filterQ = 1.25,
                    echoSend = 0.0,
                    sidechainDepth = 0.0,
                    startHz = startHz,
                    pitchEnvMs = diveMs,
                    pitchCurve = curve,
                    drive = 1.95
                )
            }
        } else if (isBurst) {
            attack = true
            // Быстрые 16-е серии коротких мощных саб-ударов
            val burstStepSemi = if (motion > 0) {
                val deg = currentChordRootDegree + motif[(step + bar) % motif.size]
                MusicTheory.degreeToSemitones(clubScale, deg)
            } else 0
            val burstHz = MusicTheory.bassHzFor(settings, burstStepSemi, noiseRootHz)
            pitch = (burstHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                val burstHoldMs = (stepMs * (0.35 + 0.35 * lenFrac)).coerceIn(28.0, 115.0)
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_SUB_BOOM,
                    hz = burstHz,
                    velocity = (0.86 + (if (step >= 12) 0.14 else 0.0) + jitter),
                    attackMs = 2.5,
                    decayMs = burstHoldMs * 0.75,
                    sustain = 0.30,
                    holdMs = burstHoldMs,
                    releaseMs = 45.0 + 45.0 * lenFrac,
                    filterCutoffHz = 140.0 + 55.0 * section.filterLift,
                    filterEnvHz = 55.0,
                    filterQ = 1.15,
                    echoSend = 0.0,
                    sidechainDepth = 0.0,
                    startHz = (burstHz * 1.55).coerceAtMost(130.0),
                    pitchEnvMs = 38.0,
                    pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                    drive = 1.9
                )
                if (drums > 0.15) {
                    synth.triggerKick(
                        baseHz = burstHz.coerceIn(18.0, 68.0),
                        velocity = 0.78 * drums,
                        decayMs = 110.0 + 90.0 * lenFrac,
                        punchRatio = 3.2,
                        sidechainStrength = 0.25 * drums,
                        darkMode = true,
                        drive = 1.65
                    )
                }
            }
        } else if (isSubKick && drums > 0.10 && synth != null) {
            // Дополнительный глухой саб-пинок между основными событиями
            synth.triggerPerc(
                hz = hz.toDouble().coerceIn(38.0, 82.0),
                velocity = (0.62 + jitter) * drums,
                decayMs = 85.0 + 110.0 * lenFrac,
                metallic = false,
                pitchDrop = 1.15,
                echoSend = 0.0,
                darkMode = true
            )
        }
    }

    private fun scheduleBeatsSub(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val bit = 1 shl step
        val pattern = MusicTheory.PULSE_PATTERNS[(pulseVariant + (bar / 4)) % MusicTheory.PULSE_PATTERNS.size]
        val isDiveBar = (bar % 2 == 1)

        if (step == 0) {
            updateBarHarmony(bar / 2, allowProgression = motion > 0, darkClub = true)
        }

        if ((pattern.mainPulse and bit) != 0) {
            attack = true
            val rootSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree)
            val subHz = MusicTheory.bassHzFor(settings, rootSemi, noiseRootHz)
            pitch = (subHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                val beatMs = stepMs * 4.0
                val doDive = isDiveBar && step == 8
                val startHz = if (doDive) {
                    MusicTheory.shiftHz(subHz, (8 + motion).coerceIn(8, 16)).coerceAtMost(145.0)
                } else {
                    (subHz * 1.28).coerceAtMost(115.0)
                }
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = if (doDive) SynthEngine.TIMBRE_SUB_DIVE else SynthEngine.TIMBRE_SUB_BOOM,
                    hz = subHz,
                    velocity = if (step == 0) 1.06 else 0.90,
                    attackMs = if (doDive) 8.0 else 14.0,
                    decayMs = (beatMs * 0.55).coerceIn(90.0, 750.0),
                    sustain = 0.78,
                    holdMs = (beatMs * (0.45 + 0.52 * lenFrac)).coerceIn(80.0, 1_800.0),
                    releaseMs = 110.0 + 210.0 * lenFrac,
                    filterCutoffHz = 125.0 + 65.0 * lenFrac,
                    filterEnvHz = 60.0,
                    filterQ = 1.15,
                    echoSend = 0.0,
                    sidechainDepth = 0.0,
                    startHz = startHz,
                    pitchEnvMs = if (doDive) (beatMs * 0.85).coerceIn(180.0, 850.0) else 65.0,
                    pitchCurve = if (doDive) SynthEngine.PITCH_CURVE_S_PLUNGE else SynthEngine.PITCH_CURVE_EXP_DIVE,
                    wobbleRateHz = (bpm / 60.0),
                    wobbleDepth = 0.35,
                    drive = 1.80
                )
                if (step == 0 || step == 8) {
                    synth.triggerKick(
                        baseHz = subHz.coerceIn(15.0, 62.0),
                        velocity = if (step == 0) 0.95 else 0.76,
                        decayMs = 340.0 + 950.0 * lenFrac,
                        punchRatio = 2.6,
                        sidechainStrength = 0.30,
                        darkMode = true,
                        drive = 1.65
                    )
                }
            }
        } else if ((pattern.counterPulse and bit) != 0 && synth != null) {
            // Полифонический второй слой — глубокий саб-подпор в том же низком диапазоне
            val subLayerHz = MusicTheory.bassHzFor(settings, if (motion >= 5) 7 else 0, noiseRootHz)
            synth.triggerVoice(
                slotStart = SynthEngine.PAD_START,
                slotEnd = SynthEngine.PAD_START + 2,
                timbre = SynthEngine.TIMBRE_SUB_BOOM,
                hz = subLayerHz,
                velocity = 0.56,
                attackMs = 18.0,
                decayMs = 180.0,
                sustain = 0.50,
                holdMs = (stepMs * (1.2 + 1.5 * lenFrac)).coerceIn(70.0, 540.0),
                releaseMs = 130.0,
                filterCutoffHz = 135.0,
                filterEnvHz = 45.0,
                filterQ = 1.0,
                echoSend = 0.0,
                sidechainDepth = 0.25,
                drive = 1.55
            )
        }
    }

    private fun scheduleHitsSub(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val patternIdx = (hitVariant + (bar / 4)) % MusicTheory.HIT_PATTERNS.size
        val pattern = MusicTheory.HIT_PATTERNS[patternIdx]
        val bit = 1 shl step
        val isFillBar = (bar % 4 == 3)

        if (step == 0) {
            updateBarHarmony(bar, allowProgression = motion > 0, darkClub = true)
        }

        val mainHit = (pattern.mainHits and bit) != 0 || (isFillBar && step == 14)
        val jitter = random.nextDouble(-0.05, 0.07)

        if (mainHit) {
            attack = true
            val rootSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree)
            val semi = if (step == 0) rootSemi else currentChordSemis[(step / 4) % currentChordSemis.size]
            val hitHz = MusicTheory.bassHzFor(settings, semi, noiseRootHz)
            pitch = (hitHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                val isExplosion = step == 0 || (isFillBar && step == 14)
                val decayMs = if (isExplosion) {
                    (480.0 + 1_900.0 * lenFrac).coerceIn(380.0, 2_450.0)
                } else {
                    (200.0 + 680.0 * lenFrac).coerceIn(160.0, 950.0)
                }
                synth.triggerKick(
                    baseHz = hitHz.coerceIn(15.0, 68.0),
                    velocity = (if (step == 0) 1.15 else 0.92 + jitter),
                    decayMs = decayMs,
                    punchRatio = if (isExplosion) 3.6 else 3.0,
                    sidechainStrength = 0.32,
                    darkMode = true,
                    drive = 1.85
                )
                val diveStart = MusicTheory.shiftHz(hitHz, (7 + motion).coerceIn(7, 17)).coerceAtMost(150.0)
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = if (step == 8) SynthEngine.TIMBRE_SUB_DIVE else SynthEngine.TIMBRE_SUB_BOOM,
                    hz = hitHz,
                    velocity = if (step == 0) 1.02 else 0.84,
                    attackMs = 3.0,
                    decayMs = (decayMs * 0.65).coerceIn(110.0, 1_100.0),
                    sustain = if (isExplosion) 0.52 else 0.18,
                    holdMs = (stepMs * (0.65 + 2.2 * lenFrac)).coerceIn(55.0, 1_450.0),
                    releaseMs = 110.0 + 260.0 * lenFrac,
                    filterCutoffHz = 135.0,
                    filterEnvHz = 70.0,
                    filterQ = 1.2,
                    echoSend = 0.0,
                    sidechainDepth = 0.0,
                    startHz = diveStart,
                    pitchEnvMs = if (step == 8) 380.0 else 95.0,
                    pitchCurve = if (step == 8) SynthEngine.PITCH_CURVE_S_PLUNGE else SynthEngine.PITCH_CURVE_EXP_DIVE,
                    drive = 1.90
                )
            }
        } else if (((pattern.secondaryToms and bit) != 0 || (isFillBar && step >= 11)) && synth != null) {
            // Быстрые тёмные саб-толчки / серии перед дропом
            val thumpHz = (hz.toDouble() * (if (step >= 12) 1.35 else 1.15)).coerceIn(38.0, 96.0)
            synth.triggerPerc(
                hz = thumpHz,
                velocity = (if (isFillBar && step >= 11) 0.78 + (step - 11) * 0.05 else 0.64) + jitter,
                decayMs = 75.0 + 135.0 * lenFrac,
                metallic = false,
                pitchDrop = 1.35,
                echoSend = 0.0,
                darkMode = true
            )
        }
    }

    private fun scheduleRandomPrimarySub(gapMs: Int, synth: SynthEngine?) = with(settings) {
        attack = true
        val lenFrac = length / 100.0
        if (phraseEventCount % 4 == 0) {
            updateBarHarmony(phraseEventCount / 4, allowProgression = motion > 0, darkClub = true)
        }
        val degreeOffset = motif[phraseEventCount % motif.size] + random.nextInt(-1, 3)
        val chosenSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree + degreeOffset)
        val noteHz = MusicTheory.bassHzFor(settings, chosenSemi, noiseRootHz)
        pitch = (noteHz / hz.toDouble()).coerceIn(0.5, 2.0)

        val modeRoll = random.nextDouble()
        val vel = random.nextDouble(0.76, 1.12)
        val curveChoice = random.nextBoolean()

        if (synth != null) {
            when {
                modeRoll < 0.36 -> {
                    // Взрывной долгий сабвуферный бум
                    val boomMs = (minOf(gapMs.toDouble() * 0.92, 1_900.0) * (0.55 + 0.65 * lenFrac))
                        .coerceIn(220.0, 2_250.0)
                    synth.triggerKick(
                        baseHz = noteHz.coerceIn(15.0, 62.0),
                        velocity = vel,
                        decayMs = (boomMs * 1.15).coerceIn(320.0, 2_450.0),
                        punchRatio = 3.5,
                        sidechainStrength = 0.35,
                        darkMode = true,
                        drive = 1.90
                    )
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_SUB_BOOM,
                        hz = noteHz,
                        velocity = vel * 0.96,
                        attackMs = 4.0,
                        decayMs = boomMs * 0.65,
                        sustain = 0.72,
                        holdMs = boomMs,
                        releaseMs = 130.0 + 220.0 * lenFrac,
                        filterCutoffHz = 130.0,
                        filterEnvHz = 65.0,
                        filterQ = 1.15,
                        echoSend = 0.0,
                        sidechainDepth = 0.0,
                        wobbleRateHz = 1.8,
                        wobbleDepth = 0.35,
                        drive = 1.85
                    )
                }
                modeRoll < 0.72 -> {
                    // Глубокое кривое погружение в бас
                    val diveSt = if (motion > 0) (8 + motion).coerceIn(9, 18) else 7
                    val startHz = MusicTheory.shiftHz(noteHz, diveSt).coerceAtMost(155.0)
                    val diveMs = (minOf(gapMs.toDouble() * 0.80, 950.0) * (0.45 + 0.55 * lenFrac))
                        .coerceIn(140.0, 980.0)
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_SUB_DIVE,
                        hz = noteHz.coerceIn(15.0, 58.0),
                        velocity = vel,
                        attackMs = 5.0,
                        decayMs = diveMs * 0.85,
                        sustain = 0.58,
                        holdMs = (diveMs * 1.1).coerceIn(160.0, 1_250.0),
                        releaseMs = 120.0 + 180.0 * lenFrac,
                        filterCutoffHz = 135.0,
                        filterEnvHz = 70.0,
                        filterQ = 1.25,
                        echoSend = 0.0,
                        sidechainDepth = 0.0,
                        startHz = startHz,
                        pitchEnvMs = diveMs,
                        pitchCurve = if (curveChoice) SynthEngine.PITCH_CURVE_S_PLUNGE else SynthEngine.PITCH_CURVE_EXP_DIVE,
                        drive = 1.95
                    )
                }
                else -> {
                    // Короткий резкий стаккато саб-удар (контраст против долгих бумов)
                    val punchMs = (minOf(gapMs.toDouble() * 0.45, 160.0) * (0.40 + 0.60 * lenFrac))
                        .coerceIn(32.0, 140.0)
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_SUB_BOOM,
                        hz = noteHz,
                        velocity = vel,
                        attackMs = 2.5,
                        decayMs = punchMs * 0.8,
                        sustain = 0.16,
                        holdMs = punchMs,
                        releaseMs = 48.0 + 55.0 * lenFrac,
                        filterCutoffHz = 155.0,
                        filterEnvHz = 50.0,
                        filterQ = 1.2,
                        echoSend = 0.0,
                        sidechainDepth = 0.0,
                        startHz = (noteHz * 1.65).coerceAtMost(135.0),
                        pitchEnvMs = 42.0,
                        pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                        drive = 2.0
                    )
                }
            }
        }
    }

    // =========================================================================
    // ПРОФИЛЬ B: Signal.LOW — «Тяжёлый энергичный клубный бас»
    // Запрещены: ВЧ-мелодии, колокола, воздушные пэды, яркие 6–8 кГц хэты.
    // =========================================================================
    private fun scheduleGrooveLow(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val change = variety / 100.0
        val drums = percussion / 100.0
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val section = currentSection(change)
        val kitIdx = (kitVariant + (if (change > 0.55) (bar / 8) else 0)) % MusicTheory.CLUB_KITS.size
        val kit = MusicTheory.CLUB_KITS[kitIdx]
        val isFillBar = (bar % 4 == 3) && change > 0.25
        val isBigBuild = (bar % 8 == 7) && change > 0.35

        if (step == 0) {
            updateBarHarmony(bar, allowProgression = change > 0.12, darkClub = true)
            val fillRoll1 = random.nextDouble()
            val fillRoll2 = random.nextDouble()

            activeGrooveKickMask = when {
                change < 0.05 -> 0x1111
                section == MusicTheory.Section.BREAK -> 0x1101
                else -> {
                    var k = kit.kick
                    if (isFillBar && fillRoll1 < 0.45 + 0.50 * change) {
                        k = k or MusicTheory.CLUB_FILL_KICKS[(bar / 4 + kitVariant) % MusicTheory.CLUB_FILL_KICKS.size]
                    }
                    k
                }
            }
            activeGrooveBassMask = when {
                change < 0.05 -> 0x1111
                section == MusicTheory.Section.INTRO -> (kit.bass and 0x5555) or 0x1111
                section == MusicTheory.Section.BREAK -> 0x4505 or 0x0001
                else -> {
                    var b = kit.bass or 0x0001
                    if (isFillBar && fillRoll2 < 0.50 + 0.50 * change) {
                        b = b or MusicTheory.CLUB_FILL_BASS[(bar / 4 + kitVariant) % MusicTheory.CLUB_FILL_BASS.size]
                    }
                    b
                }
            }
        }

        val bit = 1 shl step
        val isFillZone = isFillBar && step >= 8
        val fillPercMask = if (isFillZone) {
            MusicTheory.CLUB_FILL_PERCS[(bar / 4 + kitVariant) % MusicTheory.CLUB_FILL_PERCS.size]
        } else 0

        // 1. ТЯЖЁЛАЯ КЛУБНАЯ БОЧКА (тёмный ударный punch + сильный sidechain)
        val drumLevel = drums * section.drumEnergy
        val kickHit = (activeGrooveKickMask and bit) != 0
        val kickJitter = if (kickHit && drumLevel > 0.01) random.nextDouble(-0.05, 0.06) else 0.0
        if (kickHit && drumLevel > 0.01 && synth != null) {
            val kickVel = when {
                step == 0 -> 1.12
                step % 4 == 0 -> 1.00
                else -> 0.80 + kickJitter
            } * (0.48 + 0.52 * drumLevel)
            val kickHz = hz.toDouble().coerceIn(40.0, 66.0)
            val kickDecay = if (isFillZone && step >= 12) 135.0 else (180.0 + 185.0 * lenFrac).coerceIn(145.0, 380.0)
            synth.triggerKick(
                baseHz = kickHz,
                velocity = kickVel,
                decayMs = kickDecay,
                punchRatio = 3.55,
                sidechainStrength = 0.62 * drumLevel,
                darkMode = true,
                drive = 1.65
            )
        }

        // 2. ТЁМНАЯ НИЗКО-СРЕДНЕЧАСТОТНАЯ ПЕРКУССИЯ (глухой клубный снэйр/тад и томы, НОЛЬ хэтов и шипения)
        val snareRoll = if (drumLevel > 0.01 && isFillZone && step >= 12) random.nextDouble() else 1.0
        val percRoll = if (drumLevel > 0.01) random.nextDouble() else 1.0
        if (drumLevel > 0.01 && synth != null) {
            val mainDarkSnare = (kit.darkSnare and bit) != 0
            val fillDarkSnare = isFillZone && step >= 12 && (snareRoll < 0.55 + 0.40 * change)
            if (mainDarkSnare || fillDarkSnare) {
                val vel = (if (mainDarkSnare) 0.88 else 0.60 + (step - 12) * 0.08) * (0.45 + 0.55 * drumLevel)
                synth.triggerSnare(
                    velocity = vel,
                    toneHz = if (hz < 70) 138.0 else 165.0,
                    decayMs = if (mainDarkSnare) 125.0 else 85.0,
                    clapMode = false,
                    echoSend = 0.0,
                    darkMode = true
                )
            }

            val darkPercHit = ((kit.darkPerc and bit) != 0 && percRoll < 0.58 + 0.38 * section.percEnergy) ||
                ((fillPercMask and bit) != 0)
            if (darkPercHit) {
                val isFill = (fillPercMask and bit) != 0
                val tomSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree + (if (isFill) (15 - step) % 5 else (step % 3) * 2))
                val tomHz = MusicTheory.shiftHz(hz.toDouble().coerceIn(55.0, 125.0), tomSemi.coerceIn(0, 12)).coerceIn(72.0, 250.0)
                synth.triggerPerc(
                    hz = tomHz,
                    velocity = (if (isFill) 0.78 else 0.58) * drumLevel * section.percEnergy,
                    decayMs = if (isFill) 115.0 else 85.0,
                    metallic = false,
                    pitchDrop = if (isFill) 0.95 else 0.55,
                    echoSend = 0.0,
                    darkMode = true
                )
            }
        }

        // 3. АГРЕССИВНЫЙ КЛУБНЫЙ БАС-РИФФ (Phrygian/Locrian/Minor, октавные прыжки, слайды, резонансный фильтр)
        if ((activeGrooveBassMask and bit) != 0) {
            attack = true
            val chordRootSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree)
            val noteRoll = random.nextDouble()
            val poolIdx = random.nextInt(6)
            val bassJitter = random.nextDouble(-0.05, 0.08)

            val chosenSemi = when {
                change < 0.05 -> 0
                step == 0 -> chordRootSemi
                (kit.octaveJump and bit) != 0 && motion >= 6 -> chordRootSemi + minOf(12, motion)
                step % 4 == 0 -> if (noteRoll < 0.65) chordRootSemi else chordRootSemi + 7
                else -> {
                    val darkPool = intArrayOf(
                        chordRootSemi,
                        chordRootSemi + clubScale[1], // мрачная малая секунда b2!
                        chordRootSemi + clubScale[2], // малая терция
                        chordRootSemi + clubScale[4], // квинта или тритон (Locrian!)
                        chordRootSemi + clubScale[5], // b6
                        chordRootSemi + 12            // клубный октавный скачок
                    )
                    darkPool[poolIdx]
                }
            }

            val bassHz = MusicTheory.bassHzFor(settings, chosenSemi, noiseRootHz)
            pitch = (bassHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                val untilNext = Integer.numberOfTrailingZeros((activeGrooveBassMask or 0x10000) ushr (step + 1)) + 1
                val noteHoldMs = (stepMs * minOf(untilNext, 4) * (0.34 + 0.60 * lenFrac)).coerceIn(38.0, 780.0)
                val accent = when {
                    step == 0 -> 1.04
                    step % 4 == 2 -> 0.96 // энергичный клубный off-beat акцент
                    step % 4 == 0 -> 0.90
                    else -> 0.78 + bassJitter
                }

                // На разгоне перед дропом поднимаем фильтр и запускаем восходящий питч на 14–15 шагах
                val buildBoost = if (isFillZone) ((step - 7) / 8.0) * (if (isBigBuild) 1.0 else 0.7) else 0.0
                val isGlide = (kit.glideSteps and bit) != 0 && change > 0.20
                val isTensionRise = isFillBar && step >= 14 && motion >= 4
                val startHz = when {
                    isTensionRise -> bassHz
                    isGlide -> lastClubBassHz
                    else -> bassHz
                }
                val targetHz = if (isTensionRise) {
                    MusicTheory.bassHzFor(settings, chosenSemi + minOf(7, motion), noiseRootHz)
                } else bassHz
                val curve = when {
                    isTensionRise -> SynthEngine.PITCH_CURVE_RISE
                    isGlide -> SynthEngine.PITCH_CURVE_GLIDE
                    else -> SynthEngine.PITCH_CURVE_NONE
                }

                val cutoffBase = (165.0 + 225.0 * section.filterLift + 150.0 * buildBoost).coerceIn(140.0, 520.0)
                val cutoffEnv = (180.0 + 210.0 * section.filterLift).coerceIn(120.0, 380.0)

                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_CLUB_BASS,
                    hz = targetHz,
                    velocity = accent * 0.92,
                    attackMs = 2.5,
                    decayMs = (noteHoldMs * 0.65).coerceIn(55.0, 320.0),
                    sustain = if (lenFrac > 0.50) 0.62 else 0.28,
                    holdMs = noteHoldMs,
                    releaseMs = 55.0 + 115.0 * lenFrac,
                    filterCutoffHz = cutoffBase,
                    filterEnvHz = cutoffEnv,
                    filterQ = 1.45 + 0.65 * section.filterLift + 0.35 * buildBoost,
                    echoSend = 0.0,
                    sidechainDepth = if (kickHit && step == 0) 0.0 else 0.48 * drumLevel,
                    startHz = startHz,
                    pitchEnvMs = if (isTensionRise) stepMs * 1.4 else if (isGlide) stepMs * 0.85 else 0.0,
                    pitchCurve = curve,
                    drive = 1.75 + 0.45 * section.filterLift
                )
            }
            lastClubBassHz = bassHz
        }

        // 4. ВТОРОЙ НИЗКИЙ КЛУБНЫЙ СЛОЙ (тёмный Reese-контрбас строго <= 280 Гц для полифонической мощи)
        val counterHit = (kit.counterBass and bit) != 0 && change > 0.15
        val counterRoll = if (counterHit) random.nextDouble() else 1.0
        if (counterHit && counterRoll < (0.50 + 0.45 * section.arpEnergy) && synth != null) {
            val counterSemi = currentChordSemis[(step + bar) % currentChordSemis.size]
            val baseCounter = MusicTheory.bassHzFor(settings, counterSemi, noiseRootHz)
            // Держим строго в низком басовом диапазоне (не выше ~260 Гц)
            val counterHz = if (baseCounter < 110.0) baseCounter * 2.0 else baseCounter
            synth.triggerVoice(
                slotStart = SynthEngine.PAD_START,
                slotEnd = SynthEngine.PAD_START + 2,
                timbre = SynthEngine.TIMBRE_CLUB_BASS,
                hz = counterHz.coerceIn(38.0, 260.0),
                velocity = (0.44 + 0.22 * section.arpEnergy),
                attackMs = 4.0,
                decayMs = 95.0 + 110.0 * lenFrac,
                sustain = 0.24,
                holdMs = (stepMs * (0.65 + 0.90 * lenFrac)).coerceIn(45.0, 280.0),
                releaseMs = 75.0 + 110.0 * lenFrac,
                filterCutoffHz = (210.0 + 230.0 * section.filterLift).coerceAtMost(480.0),
                filterEnvHz = 180.0,
                filterQ = 1.75,
                echoSend = 0.0,
                sidechainDepth = 0.55 * drumLevel,
                drive = 1.65
            )
        }
    }

    private fun scheduleBeatsLow(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val pattern = MusicTheory.PULSE_PATTERNS[(pulseVariant + (bar / 4)) % MusicTheory.PULSE_PATTERNS.size]
        val bit = 1 shl step
        val sweep = 0.35 + 0.65 * (0.5 + 0.5 * sin((bar % 8) * (PI / 4.0)))

        if (step == 0) {
            updateBarHarmony(bar / 2, allowProgression = motion > 0, darkClub = true)
        }

        if ((pattern.mainPulse and bit) != 0) {
            attack = true
            val beatIdx = step / 4
            val rootSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree)
            val noteSemi = if (beatIdx == 2 && bar % 2 == 1) currentChordSemis[2 % currentChordSemis.size] else rootSemi
            val pulseHz = MusicTheory.bassHzFor(settings, noteSemi, noiseRootHz)
            pitch = (pulseHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                val beatMs = stepMs * 4.0
                val holdMs = (beatMs * (0.48 + 0.44 * lenFrac)).coerceIn(90.0, 1_300.0)
                // Плотный пульсирующий клубный бас, уверенно держащий энергию в середине доли
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_CLUB_BASS,
                    hz = pulseHz,
                    velocity = if (beatIdx == 0) 1.02 else if (beatIdx == 2) 0.94 else 0.84,
                    attackMs = 12.0 + 18.0 * lenFrac,
                    decayMs = (holdMs * 0.60).coerceIn(80.0, 420.0),
                    sustain = 0.78,
                    holdMs = holdMs,
                    releaseMs = 85.0 + 150.0 * lenFrac,
                    filterCutoffHz = (180.0 + 260.0 * sweep).coerceAtMost(490.0),
                    filterEnvHz = 220.0,
                    filterQ = 1.65,
                    echoSend = 0.0,
                    sidechainDepth = 0.0,
                    wobbleRateHz = (bpm / 60.0) * 2.0,
                    wobbleDepth = 0.32,
                    drive = 1.75
                )
                // Прямая клубная 4-on-the-floor бочка
                synth.triggerKick(
                    baseHz = pulseHz.coerceIn(40.0, 66.0),
                    velocity = if (beatIdx == 0) 0.92 else 0.78,
                    decayMs = 170.0 + 120.0 * lenFrac,
                    punchRatio = 3.2,
                    sidechainStrength = 0.48,
                    darkMode = true,
                    drive = 1.55
                )
            }
        }

        if ((pattern.counterPulse and bit) != 0 && synth != null) {
            // Тёмный низкорегистровый off-beat контрпульс (строго < 300 Гц, без колоколов/хэтов)
            val counterSemi = currentChordSemis[(step + bar) % currentChordSemis.size]
            val counterHz = MusicTheory.bassHzFor(settings, counterSemi, noiseRootHz)
            val layeredHz = if (counterHz < 95.0) counterHz * 2.0 else counterHz
            synth.triggerVoice(
                slotStart = SynthEngine.PAD_START,
                slotEnd = SynthEngine.PAD_START + 2,
                timbre = SynthEngine.TIMBRE_CLUB_BASS,
                hz = layeredHz.coerceIn(42.0, 260.0),
                velocity = 0.56 + 0.16 * sweep,
                attackMs = 8.0,
                decayMs = 110.0 + 110.0 * lenFrac,
                sustain = 0.32,
                holdMs = (stepMs * (0.85 + 1.1 * lenFrac)).coerceIn(50.0, 320.0),
                releaseMs = 95.0 + 120.0 * lenFrac,
                filterCutoffHz = (210.0 + 230.0 * sweep).coerceAtMost(470.0),
                filterEnvHz = 180.0,
                filterQ = 1.80,
                echoSend = 0.0,
                sidechainDepth = 0.42,
                drive = 1.60
            )
        }
    }

    private fun scheduleHitsLow(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val patternIdx = (hitVariant + (bar / 4)) % MusicTheory.HIT_PATTERNS.size
        val pattern = MusicTheory.HIT_PATTERNS[patternIdx]
        val bit = 1 shl step
        val isFillBar = (bar % 4 == 3)

        if (step == 0) {
            updateBarHarmony(bar, allowProgression = true, darkClub = true)
        }

        val mainHit = (pattern.mainHits and bit) != 0 || (isFillBar && step == 14)
        val jitter = random.nextDouble(-0.05, 0.08)

        if (mainHit) {
            attack = true
            val rootSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree)
            val semi = if (step == 0) rootSemi else currentChordSemis[(step / 4) % currentChordSemis.size]
            val hitHz = MusicTheory.bassHzFor(settings, semi, noiseRootHz)
            pitch = (hitHz / hz.toDouble()).coerceIn(0.5, 2.0)

            if (synth != null) {
                val vel = when {
                    step == 0 -> 1.15
                    step == 8 -> 0.98
                    isFillBar && step == 14 -> 1.05
                    else -> 0.86 + jitter
                }
                // Острый ударный импульс в начале доли с контролируемым спадом (чёткий перкуссионный профиль HITS)
                val kickDecayMs = (105.0 + 145.0 * lenFrac).coerceIn(100.0, 260.0)
                synth.triggerKick(
                    baseHz = hitHz.coerceIn(40.0, 76.0),
                    velocity = vel,
                    decayMs = kickDecayMs,
                    punchRatio = 3.8,
                    sidechainStrength = 0.40,
                    darkMode = true,
                    drive = 1.85
                )
                val stabHoldMs = (stepMs * (0.28 + 0.48 * lenFrac)).coerceIn(32.0, 145.0)
                val doDive = (step == 8 || step == 12) && motion > 0
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_CLUB_BASS,
                    hz = hitHz,
                    velocity = vel * 0.86,
                    attackMs = 2.0,
                    decayMs = (75.0 + 115.0 * lenFrac).coerceIn(70.0, 200.0),
                    sustain = 0.08,
                    holdMs = stabHoldMs,
                    releaseMs = 55.0 + 95.0 * lenFrac,
                    filterCutoffHz = 220.0,
                    filterEnvHz = 320.0,
                    filterQ = 1.85,
                    echoSend = 0.0,
                    sidechainDepth = 0.0,
                    startHz = if (doDive) MusicTheory.shiftHz(hitHz, minOf(12, motion + 4)).coerceAtMost(240.0) else hitHz,
                    pitchEnvMs = if (doDive) 130.0 else 0.0,
                    pitchCurve = if (doDive) SynthEngine.PITCH_CURVE_EXP_DIVE else SynthEngine.PITCH_CURVE_NONE,
                    drive = 1.95
                )
            }
        }

        val tomHit = (pattern.secondaryToms and bit) != 0 || (isFillBar && step >= 11 && step % 2 == 1)
        val tomJitter = if (tomHit) random.nextDouble(-0.06, 0.08) else 0.0
        if (tomHit && synth != null) {
            val tomDeg = currentChordRootDegree + if (isFillBar && step >= 11) (15 - step) % 5 else (step % 3) * 2
            val tomSemi = MusicTheory.degreeToSemitones(clubScale, tomDeg)
            val tomHz = MusicTheory.shiftHz(hz.toDouble().coerceIn(58.0, 130.0), tomSemi.coerceIn(0, 10)).coerceIn(75.0, 240.0)
            synth.triggerPerc(
                hz = tomHz,
                velocity = (if (isFillBar && step >= 11) 0.84 + (step - 11) * 0.05 else 0.62 + tomJitter),
                decayMs = 70.0 + 110.0 * lenFrac,
                metallic = false,
                pitchDrop = 0.85,
                echoSend = 0.0,
                darkMode = true
            )
        }

        // Тёмный глухой клубный бэкбит-тад (без яркого снэйра и колоколов)
        if ((step == 4 || step == 12) && synth != null) {
            synth.triggerSnare(
                velocity = 0.72,
                toneHz = 148.0,
                decayMs = 105.0,
                clapMode = false,
                echoSend = 0.0,
                darkMode = true
            )
        }
    }

    private fun scheduleRandomPrimaryLow(gapMs: Int, synth: SynthEngine?) = with(settings) {
        attack = true
        val lenFrac = length / 100.0
        if (phraseEventCount % 5 == 0) {
            updateBarHarmony(phraseEventCount / 5, allowProgression = true, darkClub = true)
        }
        val degreeOffset = motif[phraseEventCount % motif.size] + random.nextInt(-1, 3)
        val chosenSemi = MusicTheory.degreeToSemitones(clubScale, currentChordRootDegree + degreeOffset)
        val noteHz = MusicTheory.bassHzFor(settings, chosenSemi, noiseRootHz)
        pitch = (noteHz / hz.toDouble()).coerceIn(0.5, 2.0)

        val hold = random.nextInt(4) == 0
        val vel = random.nextDouble(0.68, 1.08)
        val roll = random.nextDouble()

        if (synth != null) {
            // Контролируемая длительность оставляет выразительные паузы между сериями при больших maxGapMs
            val spanMs = if (hold) {
                minOf(gapMs * 0.72, 920.0) * (0.45 + 0.55 * lenFrac)
            } else {
                minOf(gapMs * 0.45, 320.0) * (0.35 + 0.65 * lenFrac)
            }.coerceIn(40.0, 950.0)

            when {
                roll < 0.50 -> {
                    // Ударный клубный Reese-бас + бочка
                    synth.triggerKick(
                        baseHz = noteHz.coerceIn(40.0, 74.0),
                        velocity = vel * 0.92,
                        decayMs = 120.0 + 140.0 * lenFrac,
                        punchRatio = 3.5,
                        sidechainStrength = 0.40,
                        darkMode = true,
                        drive = 1.75
                    )
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_CLUB_BASS,
                        hz = noteHz,
                        velocity = vel * 0.90,
                        attackMs = 3.0,
                        decayMs = (spanMs * 0.70).coerceIn(55.0, 320.0),
                        sustain = if (hold) 0.55 else 0.14,
                        holdMs = spanMs,
                        releaseMs = 65.0 + 110.0 * lenFrac,
                        filterCutoffHz = 210.0,
                        filterEnvHz = 300.0,
                        filterQ = 1.75,
                        echoSend = 0.0,
                        sidechainDepth = 0.0,
                        drive = 1.85
                    )
                }
                roll < 0.82 -> {
                    // Скользящий 808 / клубный бас-глайд
                    val startHz = MusicTheory.shiftHz(noteHz, if (motion > 0) minOf(12, motion + 3) else 5).coerceAtMost(240.0)
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_CLUB_BASS,
                        hz = noteHz,
                        velocity = vel * 0.95,
                        attackMs = 3.5,
                        decayMs = (spanMs * 0.75).coerceIn(65.0, 360.0),
                        sustain = if (hold) 0.58 else 0.16,
                        holdMs = spanMs,
                        releaseMs = 70.0 + 120.0 * lenFrac,
                        filterCutoffHz = 230.0,
                        filterEnvHz = 280.0,
                        filterQ = 1.95,
                        echoSend = 0.0,
                        sidechainDepth = 0.0,
                        startHz = startHz,
                        pitchEnvMs = (spanMs * 0.75).coerceIn(75.0, 360.0),
                        pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                        drive = 1.90
                    )
                }
                else -> {
                    // Резонансный клубный стаб + глухой снэйр
                    synth.triggerSnare(
                        velocity = vel * 0.72,
                        toneHz = 145.0,
                        decayMs = 95.0,
                        clapMode = false,
                        echoSend = 0.0,
                        darkMode = true
                    )
                    synth.triggerVoice(
                        slotStart = SynthEngine.PAD_START,
                        slotEnd = SynthEngine.PAD_START + 2,
                        timbre = SynthEngine.TIMBRE_CLUB_BASS,
                        hz = noteHz,
                        velocity = vel * 0.82,
                        attackMs = 6.0,
                        decayMs = (spanMs * 0.65).coerceIn(60.0, 280.0),
                        sustain = 0.25,
                        holdMs = spanMs,
                        releaseMs = 80.0 + 110.0 * lenFrac,
                        filterCutoffHz = 260.0,
                        filterEnvHz = 240.0,
                        filterQ = 2.05,
                        echoSend = 0.0,
                        sidechainDepth = 0.0,
                        drive = 1.75
                    )
                }
            }
        }
    }

    // =========================================================================
    // ПРОФИЛЬ C: Signal.HIGH — «Индустриальный гул трансформатора / оборудования»
    // Запрещены: аккордовые прогрессии, арпеджио, колокола, музыкальные ударные.
    // =========================================================================
    private fun scheduleGrooveHigh(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val change = variety / 100.0
        val mech = percussion / 100.0
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val f0 = MusicTheory.transformerFundamentalHz(hz)
        val enclosureHz = MusicTheory.transformerEnclosureHz(hz)
        val pattern = MusicTheory.MACHINE_PATTERNS[(machineVariant + (bar / 4)) % MusicTheory.MACHINE_PATTERNS.size]
        val bit = 1 shl step

        // Слой 1: базовый циклический гул трансформатора (обновляется каждый такт)
        if (step == 0 && synth != null) {
            synth.triggerVoice(
                slotStart = SynthEngine.PAD_START,
                slotEnd = SynthEngine.PAD_START + 1,
                timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                hz = f0,
                velocity = 0.70,
                attackMs = 45.0,
                decayMs = 260.0,
                sustain = 0.88,
                holdMs = (stepMs * 15.5).coerceIn(300.0, 4_500.0),
                releaseMs = 180.0,
                filterCutoffHz = enclosureHz,
                filterEnvHz = enclosureHz * 0.15,
                filterQ = 1.45,
                echoSend = 0.06,
                sidechainDepth = 0.0,
                wobbleRateHz = 0.65 + 0.9 * (bar % 3),
                wobbleDepth = 0.35,
                drive = 1.35
            )
        }

        val pulseMask = if (change < 0.05) 0x1111 else pattern.motorPulse
        val pulseHit = (pulseMask and bit) != 0
        val jitter = random.nextDouble(-0.04, 0.06)

        // Слой 2: ритмическая пульсация промышленного двигателя / компрессора
        if (pulseHit) {
            attack = true
            pitch = 1.0
            if (synth != null) {
                val loadSag = if (step == 0 || (pattern.surgeSteps and bit) != 0) 1.07 else 1.02
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                    hz = f0 * (if (step % 8 == 4 && change > 0.35) 1.005 else 1.0),
                    velocity = (if (step == 0) 0.92 else 0.76 + jitter),
                    attackMs = 12.0 + 18.0 * lenFrac,
                    decayMs = (stepMs * 1.4).coerceIn(60.0, 320.0),
                    sustain = 0.65,
                    holdMs = (stepMs * (0.65 + 1.15 * lenFrac)).coerceIn(55.0, 650.0),
                    releaseMs = 90.0 + 140.0 * lenFrac,
                    filterCutoffHz = enclosureHz * (0.88 + 0.25 * (step % 4) / 3.0),
                    filterEnvHz = enclosureHz * 0.28,
                    filterQ = 1.70,
                    echoSend = 0.08,
                    sidechainDepth = 0.0,
                    startHz = f0 * loadSag,
                    pitchEnvMs = 75.0,
                    pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                    wobbleRateHz = (bpm / 60.0).coerceIn(0.8, 3.5),
                    wobbleDepth = 0.45,
                    drive = 1.50
                )
            }
        }

        // Слой 3: механические циклические акценты кожуха/реле (НЕ музыкальные ударные)
        val relayHit = (pattern.relayAccents and bit) != 0 || (bar % 4 == 3 && step == 14 && change > 0.3)
        if (relayHit && mech > 0.05 && synth != null) {
            synth.triggerVoice(
                slotStart = SynthEngine.LEAD_START,
                slotEnd = SynthEngine.LEAD_START + 1,
                timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                hz = (f0 * 1.5).coerceAtMost(330.0),
                velocity = (0.45 + 0.35 * mech) + jitter * 0.5,
                attackMs = 4.0,
                decayMs = 65.0 + 60.0 * lenFrac,
                sustain = 0.12,
                holdMs = 45.0 + 65.0 * lenFrac,
                releaseMs = 70.0,
                filterCutoffHz = (enclosureHz * 1.35).coerceAtMost(1_850.0),
                filterEnvHz = 180.0,
                filterQ = 2.20,
                echoSend = 0.10,
                sidechainDepth = 0.0,
                startHz = (f0 * 1.72).coerceAtMost(360.0),
                pitchEnvMs = 48.0,
                pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                wobbleRateHz = 2.8,
                wobbleDepth = 0.30,
                drive = 1.70
            )
        }
    }

    private fun scheduleBeatsHigh(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val f0 = MusicTheory.transformerFundamentalHz(hz)
        val enclosureHz = MusicTheory.transformerEnclosureHz(hz)
        val beatCycle = 0.5 + 0.5 * sin((bar % 8) * (PI / 4.0))

        // Постоянный фоновый гул статора/кожуха
        if (step == 0 && synth != null) {
            synth.triggerVoice(
                slotStart = SynthEngine.PAD_START,
                slotEnd = SynthEngine.PAD_START + 1,
                timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                hz = f0 * 1.004,
                velocity = 0.52,
                attackMs = 90.0,
                decayMs = 300.0,
                sustain = 0.85,
                holdMs = (stepMs * 15.0).coerceIn(300.0, 4_200.0),
                releaseMs = 240.0,
                filterCutoffHz = enclosureHz * 0.85,
                filterEnvHz = 90.0,
                filterQ = 1.35,
                echoSend = 0.06,
                sidechainDepth = 0.0,
                wobbleRateHz = 0.8 + 1.2 * beatCycle,
                wobbleDepth = 0.35,
                drive = 1.30
            )
        }

        // Ритмическая пульсация турбины / компрессора с глубокой амплитудной модуляцией
        if (step % 4 == 0) {
            attack = true
            pitch = 1.0
            if (synth != null) {
                val beatMs = stepMs * 4.0
                val isHeavyStroke = (step == 0 || step == 8)
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                    hz = f0,
                    velocity = if (isHeavyStroke) 0.98 else 0.78,
                    attackMs = (22.0 + 32.0 * lenFrac).coerceIn(18.0, 60.0),
                    decayMs = (beatMs * 0.55).coerceIn(80.0, 450.0),
                    sustain = 0.76,
                    holdMs = (beatMs * (0.42 + 0.48 * lenFrac)).coerceIn(75.0, 1_350.0),
                    releaseMs = 95.0 + 180.0 * lenFrac,
                    filterCutoffHz = enclosureHz * (0.90 + 0.30 * beatCycle),
                    filterEnvHz = enclosureHz * 0.22,
                    filterQ = 1.65,
                    echoSend = 0.07,
                    sidechainDepth = 0.0,
                    wobbleRateHz = (bpm / 60.0).coerceIn(0.8, 3.5),
                    wobbleDepth = 0.65,
                    drive = 1.50
                )
            }
        }
    }

    private fun scheduleHitsHigh(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val f0 = MusicTheory.transformerFundamentalHz(hz)
        val enclosureHz = MusicTheory.transformerEnclosureHz(hz)
        val pattern = MusicTheory.HIT_PATTERNS[(hitVariant + (bar / 4)) % MusicTheory.HIT_PATTERNS.size]
        val bit = 1 shl step
        val jitter = random.nextDouble(-0.05, 0.07)

        // Тяжёлые срабатывания соленоидов / силовых реле и пусковые броски напряжения
        if ((pattern.mainHits and bit) != 0) {
            attack = true
            pitch = 1.0
            if (synth != null) {
                val holdMs = (stepMs * (0.35 + 0.75 * lenFrac)).coerceIn(45.0, 340.0)
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                    hz = f0,
                    velocity = (if (step == 0) 1.08 else 0.90 + jitter),
                    attackMs = 4.0,
                    decayMs = 85.0 + 160.0 * lenFrac,
                    sustain = 0.22,
                    holdMs = holdMs,
                    releaseMs = 85.0 + 165.0 * lenFrac,
                    filterCutoffHz = enclosureHz * 1.15,
                    filterEnvHz = enclosureHz * 0.45,
                    filterQ = 1.95,
                    echoSend = 0.12,
                    sidechainDepth = 0.0,
                    startHz = f0 * 1.18, // бросок тока при включении катушки
                    pitchEnvMs = 85.0,
                    pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                    wobbleRateHz = 2.6,
                    wobbleDepth = 0.40,
                    drive = 1.80
                )
            }
        } else if ((pattern.secondaryToms and bit) != 0 && synth != null) {
            // Вторичный резонансный щелчок-гул отвода трансформатора
            synth.triggerVoice(
                slotStart = SynthEngine.LEAD_START,
                slotEnd = SynthEngine.LEAD_START + 1,
                timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                hz = (f0 * 1.5).coerceAtMost(330.0),
                velocity = 0.62 + jitter,
                attackMs = 4.5,
                decayMs = 60.0 + 85.0 * lenFrac,
                sustain = 0.15,
                holdMs = 50.0 + 95.0 * lenFrac,
                releaseMs = 75.0 + 90.0 * lenFrac,
                filterCutoffHz = (enclosureHz * 1.35).coerceAtMost(1_900.0),
                filterEnvHz = 220.0,
                filterQ = 2.25,
                echoSend = 0.10,
                sidechainDepth = 0.0,
                wobbleRateHz = 3.2,
                wobbleDepth = 0.35,
                drive = 1.65
            )
        }
    }

    private fun scheduleRandomPrimaryHigh(gapMs: Int, synth: SynthEngine?) = with(settings) {
        attack = true
        pitch = 1.0
        val lenFrac = length / 100.0
        val f0 = MusicTheory.transformerFundamentalHz(hz)
        val enclosureHz = MusicTheory.transformerEnclosureHz(hz)

        val modeRoll = random.nextDouble()
        val vel = random.nextDouble(0.68, 1.04)
        val beatRate = random.nextDouble(0.45, 3.40)

        if (synth != null) {
            val spanMs = (minOf(gapMs.toDouble() * 0.72, 1_100.0) * (0.45 + 0.55 * lenFrac))
                .coerceIn(70.0, 1_150.0)
            when {
                modeRoll < 0.36 -> {
                    // Раскрутка / запуск оборудования (подъём частоты от 0.80x до f0)
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                        hz = f0,
                        velocity = vel,
                        attackMs = 28.0,
                        decayMs = spanMs * 0.65,
                        sustain = 0.68,
                        holdMs = spanMs,
                        releaseMs = 140.0 + 180.0 * lenFrac,
                        filterCutoffHz = enclosureHz,
                        filterEnvHz = enclosureHz * 0.35,
                        filterQ = 1.65,
                        echoSend = 0.08,
                        sidechainDepth = 0.0,
                        startHz = (f0 * 0.80).coerceAtLeast(42.0),
                        pitchEnvMs = (spanMs * 0.75).coerceIn(140.0, 520.0),
                        pitchCurve = SynthEngine.PITCH_CURVE_RISE,
                        wobbleRateHz = beatRate,
                        wobbleDepth = 0.52,
                        drive = 1.55
                    )
                }
                modeRoll < 0.70 -> {
                    // Просадка напряжения (спад частоты от 1.12x до 0.94x)
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                        hz = (f0 * 0.94).coerceAtLeast(45.0),
                        velocity = vel * 0.96,
                        attackMs = 8.0,
                        decayMs = spanMs * 0.70,
                        sustain = 0.55,
                        holdMs = spanMs,
                        releaseMs = 130.0 + 180.0 * lenFrac,
                        filterCutoffHz = enclosureHz * 0.92,
                        filterEnvHz = enclosureHz * 0.25,
                        filterQ = 1.55,
                        echoSend = 0.08,
                        sidechainDepth = 0.0,
                        startHz = f0 * 1.12,
                        pitchEnvMs = (spanMs * 0.65).coerceIn(100.0, 420.0),
                        pitchCurve = SynthEngine.PITCH_CURVE_EXP_DIVE,
                        wobbleRateHz = beatRate,
                        wobbleDepth = 0.45,
                        drive = 1.60
                    )
                }
                else -> {
                    // Короткий силовой бросок / срабатывание реле
                    val burstMs = minOf(spanMs * 0.55, 280.0).coerceAtLeast(55.0)
                    synth.triggerVoice(
                        slotStart = SynthEngine.BASS_START,
                        slotEnd = SynthEngine.BASS_END,
                        timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                        hz = f0,
                        velocity = vel,
                        attackMs = 4.0,
                        decayMs = burstMs * 0.80,
                        sustain = 0.24,
                        holdMs = burstMs,
                        releaseMs = 95.0 + 110.0 * lenFrac,
                        filterCutoffHz = enclosureHz * 1.25,
                        filterEnvHz = enclosureHz * 0.40,
                        filterQ = 2.0,
                        echoSend = 0.12,
                        sidechainDepth = 0.0,
                        wobbleRateHz = beatRate,
                        wobbleDepth = 0.55,
                        drive = 1.78
                    )
                }
            }
        }
    }

    // =========================================================================
    // ПРОФИЛЬ D: Signal.NOISE — чистая работа шумовых текстур и ритмов
    // =========================================================================
    private fun scheduleGrooveNoise(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val change = variety / 100.0
        val drums = percussion / 100.0
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val section = currentSection(change)
        val kit = selectNoiseKit(bpm)

        if (step == 0) {
            updateBarHarmony(bar, allowProgression = change > 0.12, darkClub = false)
            val isFillBar = (bar % 4 == 3) && change > 0.25
            val kRoll = random.nextDouble()
            val bRoll = random.nextDouble()
            activeGrooveKickMask = when {
                change < 0.05 -> 0x1111
                section == MusicTheory.Section.BREAK -> 0x0101
                else -> if (isFillBar && kRoll < change * 0.7) kit.kick or 0x4000 else kit.kick
            }
            activeGrooveBassMask = when {
                change < 0.05 -> 0x1111
                section == MusicTheory.Section.INTRO -> 0x1111
                section == MusicTheory.Section.BREAK -> 0x0501
                else -> {
                    val base = kit.bass or 0x0001
                    if (isFillBar && bRoll < change) base or 0xe000 else base
                }
            }
        }

        val bit = 1 shl step
        val drumLevel = drums * section.drumEnergy
        val jitter = random.nextDouble(-0.06, 0.06)

        if ((activeGrooveKickMask and bit) != 0 && drumLevel > 0.01 && synth != null) {
            synth.triggerKick(
                baseHz = 52.0,
                velocity = (if (step == 0) 0.92 else 0.72 + jitter) * (0.45 + 0.55 * drumLevel),
                decayMs = (150.0 + 160.0 * lenFrac).coerceIn(120.0, 340.0),
                punchRatio = 2.9,
                sidechainStrength = 0.35 * drumLevel
            )
        }

        if (drumLevel > 0.01 && synth != null) {
            if ((kit.snare and bit) != 0) {
                synth.triggerSnare(
                    velocity = 0.84 * (0.42 + 0.58 * drumLevel),
                    toneHz = 195.0,
                    decayMs = 140.0,
                    clapMode = preferClap && section == MusicTheory.Section.PEAK,
                    echoSend = 0.22
                )
            }
            if ((kit.openHat and bit) != 0) {
                synth.triggerHat(0.58 * drumLevel, open = true, shaker = false, brightnessHz = 7_600.0)
            } else if ((kit.closedHat and bit) != 0) {
                synth.triggerHat(0.45 * drumLevel, open = false, shaker = bpm < 96, brightnessHz = 8_200.0)
            }
        }

        if ((activeGrooveBassMask and bit) != 0) {
            attack = true
            pitch = 1.0
            val texCutoff = random.nextDouble(280.0, 1_450.0)
            if (synth != null) {
                val untilNext = Integer.numberOfTrailingZeros((activeGrooveBassMask or 0x10000) ushr (step + 1)) + 1
                val holdMs = (stepMs * minOf(untilNext, 4) * (0.30 + 0.65 * lenFrac)).coerceIn(40.0, 900.0)
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_NOISE_TEXTURE,
                    hz = noiseRootHz,
                    velocity = (if (step == 0) 0.90 else 0.72 + jitter),
                    attackMs = 8.0,
                    decayMs = (holdMs * 0.65).coerceIn(60.0, 380.0),
                    sustain = 0.45,
                    holdMs = holdMs,
                    releaseMs = 90.0 + 180.0 * lenFrac,
                    filterCutoffHz = texCutoff,
                    filterEnvHz = 620.0 * section.filterLift,
                    filterQ = 1.5,
                    echoSend = 0.28,
                    sidechainDepth = 0.22 * drumLevel
                )
            }
        }
    }

    private fun scheduleBeatsNoise(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val pattern = MusicTheory.PULSE_PATTERNS[(pulseVariant + (bar / 8)) % MusicTheory.PULSE_PATTERNS.size]
        val bit = 1 shl step
        val phaseBrightness = 0.35 + 0.55 * (0.5 + 0.5 * sin((bar % 16) * (PI / 8.0)))

        if ((pattern.mainPulse and bit) != 0) {
            attack = true
            pitch = 1.0
            if (synth != null) {
                val beatMs = stepMs * 4.0
                val holdMs = (beatMs * (0.28 + 0.60 * lenFrac)).coerceIn(45.0, 1_400.0)
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_NOISE_TEXTURE,
                    hz = noiseRootHz,
                    velocity = if (step == 0) 0.90 else 0.72,
                    attackMs = 18.0 + 24.0 * lenFrac,
                    decayMs = (holdMs * 0.65).coerceIn(60.0, 420.0),
                    sustain = 0.62,
                    holdMs = holdMs,
                    releaseMs = 100.0 + 180.0 * lenFrac,
                    filterCutoffHz = 320.0 + 950.0 * phaseBrightness,
                    filterEnvHz = 550.0,
                    filterQ = 1.35,
                    echoSend = 0.26,
                    sidechainDepth = 0.0
                )
            }
        }
        if ((pattern.shimmerStep and bit) != 0 && synth != null) {
            synth.triggerHat(0.32 + 0.14 * phaseBrightness, open = false, shaker = true, brightnessHz = 6_400.0)
        }
    }

    private fun scheduleHitsNoise(stepSamples: Int, synth: SynthEngine?) = with(settings) {
        val lenFrac = length / 100.0
        val stepMs = stepSamples * 1000.0 / SAMPLE_RATE
        val pattern = MusicTheory.HIT_PATTERNS[(hitVariant + (bar / 4)) % MusicTheory.HIT_PATTERNS.size]
        val bit = 1 shl step
        val hitCut = random.nextDouble(340.0, 1_650.0)

        if ((pattern.mainHits and bit) != 0) {
            attack = true
            pitch = 1.0
            if (synth != null) {
                synth.triggerKick(54.0, if (step == 0) 0.85 else 0.68, 120.0 + 220.0 * lenFrac, 2.7, 0.25)
                synth.triggerVoice(
                    slotStart = SynthEngine.BASS_START,
                    slotEnd = SynthEngine.BASS_END,
                    timbre = SynthEngine.TIMBRE_NOISE_TEXTURE,
                    hz = noiseRootHz,
                    velocity = if (step == 0) 0.92 else 0.72,
                    attackMs = 4.0,
                    decayMs = 110.0 + 200.0 * lenFrac,
                    sustain = 0.12,
                    holdMs = (stepMs * (0.40 + 0.80 * lenFrac)).coerceIn(35.0, 340.0),
                    releaseMs = 80.0 + 180.0 * lenFrac,
                    filterCutoffHz = hitCut,
                    filterEnvHz = 1_100.0,
                    filterQ = 1.5,
                    echoSend = 0.30,
                    sidechainDepth = 0.0
                )
            }
        } else if ((pattern.secondaryToms and bit) != 0 && synth != null) {
            synth.triggerSnare(0.58, 210.0, 110.0 + 120.0 * lenFrac, clapMode = step % 8 == 4, echoSend = 0.26)
        }
    }

    private fun scheduleRandomPrimaryNoise(gapMs: Int, synth: SynthEngine?) = with(settings) {
        attack = true
        pitch = 1.0
        val lenFrac = length / 100.0
        val hold = random.nextInt(4) == 0
        val vel = random.nextDouble(0.52, 0.94)
        val roll = random.nextDouble()
        val noiseCut = random.nextDouble(220.0, 1_800.0)
        val noiseEnv = random.nextDouble(300.0, 1_400.0)
        val noiseQ = random.nextDouble(1.1, 2.6)

        if (synth != null) {
            val baseSpanMs = if (hold) {
                (gapMs * (0.60 + 0.45 * lenFrac)).coerceIn(90.0, 1_800.0)
            } else {
                minOf(gapMs.toDouble(), 520.0) * (0.35 + 0.65 * lenFrac)
            }
            synth.triggerVoice(
                slotStart = SynthEngine.BASS_START,
                slotEnd = SynthEngine.BASS_END,
                timbre = SynthEngine.TIMBRE_NOISE_TEXTURE,
                hz = noiseRootHz,
                velocity = vel * 0.78,
                attackMs = if (hold) 40.0 else 8.0,
                decayMs = baseSpanMs * 0.7,
                sustain = if (hold) 0.55 else 0.14,
                holdMs = baseSpanMs,
                releaseMs = 120.0 + 180.0 * lenFrac,
                filterCutoffHz = noiseCut,
                filterEnvHz = noiseEnv,
                filterQ = noiseQ,
                echoSend = 0.40,
                sidechainDepth = 0.0
            )
            if (roll < 0.45) {
                synth.triggerPerc(
                    hz = MusicTheory.padHzFor(settings, currentChordSemis[0], noiseRootHz),
                    velocity = vel * 0.62,
                    decayMs = 90.0 + 160.0 * lenFrac,
                    metallic = roll < 0.22,
                    pitchDrop = 0.45,
                    echoSend = 0.34
                )
            }
        }
    }

    // =========================================================================
    // ВТОРОЙ АСИНХРОННЫЙ ПОТОК В RANDOM (профилирован по Signal, никогда не ставит attack=true)
    // =========================================================================
    private fun scheduleRandomSecondary(synth: SynthEngine?) = with(settings) {
        val lo = (minGapMs * 0.85).toInt().coerceIn(85, 3_800)
        val hi = maxOf(lo, (maxGapMs * 1.35).toInt().coerceIn(lo, 4_800))
        val nextMs = random.nextInt(lo, hi + 1)
        secondaryRemaining = nextMs * (SAMPLE_RATE / 1000)

        val choice = random.nextDouble()
        val chordSemi = currentChordSemis[random.nextInt(currentChordSemis.size)]
        val coin = random.nextBoolean()
        val velRaw = random.nextDouble()

        if (synth == null) return@with
        val lenFrac = length / 100.0

        when (signal) {
            Signal.SUB -> {
                if (choice < 0.55) {
                    val subHz = MusicTheory.bassHzFor(settings, chordSemi, noiseRootHz)
                    synth.triggerVoice(
                        slotStart = SynthEngine.PAD_START,
                        slotEnd = SynthEngine.PAD_START + 2,
                        timbre = SynthEngine.TIMBRE_SUB_BOOM,
                        hz = subHz,
                        velocity = 0.42 + velRaw * 0.28,
                        attackMs = 14.0,
                        decayMs = 140.0 + 160.0 * lenFrac,
                        sustain = 0.24,
                        holdMs = (90.0 + 180.0 * lenFrac),
                        releaseMs = 110.0 + 120.0 * lenFrac,
                        filterCutoffHz = 135.0,
                        filterEnvHz = 45.0,
                        filterQ = 1.05,
                        echoSend = 0.0,
                        sidechainDepth = 0.12,
                        drive = 1.60
                    )
                } else {
                    synth.triggerPerc(
                        hz = hz.toDouble().coerceIn(38.0, 82.0),
                        velocity = 0.44 + velRaw * 0.24,
                        decayMs = 65.0 + 95.0 * lenFrac,
                        metallic = false,
                        pitchDrop = 1.2,
                        echoSend = 0.0,
                        darkMode = true
                    )
                }
            }
            Signal.LOW -> {
                // Короткие тёмные клубные контр-акценты (оставляем дыхание/паузы между основными событиями)
                if (choice < 0.45) {
                    val counterHz = MusicTheory.bassHzFor(settings, chordSemi, noiseRootHz)
                    synth.triggerVoice(
                        slotStart = SynthEngine.PAD_START,
                        slotEnd = SynthEngine.PAD_START + 2,
                        timbre = SynthEngine.TIMBRE_CLUB_BASS,
                        hz = counterHz,
                        velocity = 0.36 + velRaw * 0.24,
                        attackMs = 5.0,
                        decayMs = 90.0 + 110.0 * lenFrac,
                        sustain = 0.14,
                        holdMs = 65.0 + 110.0 * lenFrac,
                        releaseMs = 75.0 + 95.0 * lenFrac,
                        filterCutoffHz = 230.0,
                        filterEnvHz = 210.0,
                        filterQ = 1.80,
                        echoSend = 0.0,
                        sidechainDepth = 0.25,
                        drive = 1.65
                    )
                } else if (choice < 0.80) {
                    val percHz = (hz.toDouble() * (if (coin) 1.5 else 1.2)).coerceIn(72.0, 240.0)
                    synth.triggerPerc(
                        hz = percHz,
                        velocity = 0.42 + velRaw * 0.24,
                        decayMs = 65.0 + 95.0 * lenFrac,
                        metallic = false,
                        pitchDrop = 0.75,
                        echoSend = 0.0,
                        darkMode = true
                    )
                } else {
                    synth.triggerSnare(
                        velocity = 0.45 + velRaw * 0.22,
                        toneHz = 142.0,
                        decayMs = 85.0,
                        clapMode = false,
                        echoSend = 0.0,
                        darkMode = true
                    )
                }
            }
            Signal.HIGH -> {
                val f0 = MusicTheory.transformerFundamentalHz(hz)
                val enclosureHz = MusicTheory.transformerEnclosureHz(hz)
                synth.triggerVoice(
                    slotStart = SynthEngine.PAD_START,
                    slotEnd = SynthEngine.PAD_START + 1,
                    timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                    hz = if (coin) f0 * 1.007 else (f0 * 1.5).coerceAtMost(330.0),
                    velocity = 0.34 + velRaw * 0.24,
                    attackMs = 22.0,
                    decayMs = 130.0 + 120.0 * lenFrac,
                    sustain = 0.28,
                    holdMs = 110.0 + 180.0 * lenFrac,
                    releaseMs = 130.0 + 120.0 * lenFrac,
                    filterCutoffHz = enclosureHz * (if (coin) 0.90 else 1.25),
                    filterEnvHz = 160.0,
                    filterQ = 1.9,
                    echoSend = 0.09,
                    sidechainDepth = 0.0,
                    wobbleRateHz = 1.2 + velRaw * 2.0,
                    wobbleDepth = 0.45,
                    drive = 1.50
                )
            }
            Signal.NOISE -> {
                if (coin) {
                    synth.triggerHat(0.24 + velRaw * 0.18, open = choice < 0.3, shaker = true, brightnessHz = 6_600.0)
                } else {
                    synth.triggerVoice(
                        slotStart = SynthEngine.LEAD_START,
                        slotEnd = SynthEngine.LEAD_END,
                        timbre = SynthEngine.TIMBRE_NOISE_TEXTURE,
                        hz = noiseRootHz,
                        velocity = 0.30 + velRaw * 0.22,
                        attackMs = 24.0,
                        decayMs = 160.0 + 160.0 * lenFrac,
                        sustain = 0.20,
                        holdMs = 110.0 + 210.0 * lenFrac,
                        releaseMs = 160.0 + 180.0 * lenFrac,
                        filterCutoffHz = 650.0 + velRaw * 1_400.0,
                        filterEnvHz = 600.0,
                        filterQ = 1.8,
                        echoSend = 0.42,
                        sidechainDepth = 0.0
                    )
                }
            }
        }
    }

    // =========================================================================
    // СТИЛЬ 5: CONTINUOUS («Непрерывный») — профилированная эволюция без колоколов
    // =========================================================================
    private fun scheduleContinuousEvolution(synth: SynthEngine?) = with(settings) {
        val darkMode = signal.isBass
        val allowMotion = !signal.isBass || motion > 0
        updateBarHarmony(bar, allowProgression = allowMotion, darkClub = darkMode)
        val activeScale = if (darkMode) clubScale else scale
        val rootSemi = MusicTheory.degreeToSemitones(activeScale, currentChordRootDegree)
        val bassHz = MusicTheory.bassHzFor(settings, rootSemi, noiseRootHz)
        pitch = if (signal.isBass && hz > 0) (bassHz / hz.toDouble()).coerceIn(0.5, 2.0) else 1.0

        val surgeRoll = random.nextDouble()

        if (synth != null) {
            pushDroneHarmony(settings, synth, triggerSubDive = bar > 0 && signal == Signal.SUB)

            // Периодические низкочастотные волны/погружения (SUB/LOW) или броски нагрузки (HIGH) — НОЛЬ колоколов!
            if (bar > 0) {
                when (signal) {
                    Signal.SUB -> {
                        val diveSt = if (motion > 0) (7 + motion).coerceIn(8, 16) else 5
                        val startHz = MusicTheory.shiftHz(bassHz, diveSt).coerceAtMost(140.0)
                        synth.triggerVoice(
                            slotStart = SynthEngine.BASS_START,
                            slotEnd = SynthEngine.BASS_END,
                            timbre = SynthEngine.TIMBRE_SUB_DIVE,
                            hz = bassHz.coerceIn(15.0, 62.0),
                            velocity = 0.62,
                            attackMs = 180.0,
                            decayMs = 900.0,
                            sustain = 0.55,
                            holdMs = 1_500.0,
                            releaseMs = 1_000.0,
                            filterCutoffHz = 125.0,
                            filterEnvHz = 55.0,
                            filterQ = 1.15,
                            echoSend = 0.0,
                            sidechainDepth = 0.0,
                            startHz = startHz,
                            pitchEnvMs = 1_100.0,
                            pitchCurve = SynthEngine.PITCH_CURVE_S_PLUNGE,
                            drive = 1.65
                        )
                    }
                    Signal.LOW -> {
                        val swellHz = MusicTheory.bassHzFor(settings, currentChordSemis[bar % currentChordSemis.size], noiseRootHz)
                        synth.triggerVoice(
                            slotStart = SynthEngine.BASS_START,
                            slotEnd = SynthEngine.BASS_END,
                            timbre = SynthEngine.TIMBRE_CLUB_BASS,
                            hz = swellHz,
                            velocity = 0.52,
                            attackMs = 260.0,
                            decayMs = 800.0,
                            sustain = 0.50,
                            holdMs = 1_450.0,
                            releaseMs = 900.0,
                            filterCutoffHz = 190.0 + 180.0 * surgeRoll,
                            filterEnvHz = 190.0,
                            filterQ = 1.85,
                            echoSend = 0.0,
                            sidechainDepth = 0.0,
                            wobbleRateHz = (bpm / 60.0).coerceIn(1.2, 3.0),
                            wobbleDepth = 0.45,
                            drive = 1.60
                        )
                    }
                    Signal.HIGH -> {
                        val f0 = MusicTheory.transformerFundamentalHz(hz)
                        val enclosureHz = MusicTheory.transformerEnclosureHz(hz)
                        synth.triggerVoice(
                            slotStart = SynthEngine.BASS_START,
                            slotEnd = SynthEngine.BASS_END,
                            timbre = SynthEngine.TIMBRE_TRANSFORMER_HUM,
                            hz = f0 * (if (surgeRoll < 0.5) 1.005 else 0.994),
                            velocity = 0.46,
                            attackMs = 340.0,
                            decayMs = 750.0,
                            sustain = 0.60,
                            holdMs = 1_750.0,
                            releaseMs = 1_050.0,
                            filterCutoffHz = enclosureHz * (0.90 + 0.28 * surgeRoll),
                            filterEnvHz = enclosureHz * 0.20,
                            filterQ = 1.65,
                            echoSend = 0.06,
                            sidechainDepth = 0.0,
                            startHz = f0 * (if (surgeRoll < 0.5) 0.96 else 1.05),
                            pitchEnvMs = 650.0,
                            pitchCurve = SynthEngine.PITCH_CURVE_GLIDE,
                            wobbleRateHz = 0.6 + 1.8 * surgeRoll,
                            wobbleDepth = 0.42,
                            drive = 1.45
                        )
                    }
                    Signal.NOISE -> Unit
                }
            }
        }
    }

    internal fun syncDrone(synth: SynthEngine) {
        if (::settings.isInitialized && settings.rhythm == Rhythm.CONTINUOUS) {
            pushDroneHarmony(settings, synth, triggerSubDive = false)
        }
    }

    private fun pushDroneHarmony(s: GeneratorSettings, synth: SynthEngine, triggerSubDive: Boolean) {
        val s1 = currentChordSemis[0]
        val s2 = currentChordSemis[1 % currentChordSemis.size]
        val s3 = currentChordSemis[2 % currentChordSemis.size]
        val brightness = 0.38 + 0.48 * (0.5 + 0.5 * sin(bar * 0.75))
        synth.updateDroneTarget(s, noiseRootHz, s1, s2, s3, brightness, triggerSubDive)
    }
}
