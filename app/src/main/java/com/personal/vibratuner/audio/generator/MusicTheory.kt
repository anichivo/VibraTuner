package com.personal.vibratuner.audio.generator

import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

/**
 * Музыкальные лады, тяжёлые клубные/сабвуферные ритмические библиотеки и
 * частотные отображения для процедурной генерации треков.
 *
 * Профили:
 * - [Signal.SUB]: экстремальные сабвуферные паттерны (долгие взрывы-бумы, кривые погружения, быстрые серии).
 * - [Signal.LOW]: энергичные клубные басовые сеты (Hard Techno, Dark Bass House, Phonk/808, Warehouse, UK Bassline).
 * - [Signal.HIGH]: индустриальные циклы трансформатора/оборудования (НЕ музыкальные ноты).
 * - [Signal.NOISE]: атмосферные шумовые ритмы и перкуссия.
 */
internal object MusicTheory {

    /** Доступные музыкальные лады (используются для NOISE и общих вспомогательных расчётов). */
    val SCALES: Array<IntArray> = arrayOf(
        intArrayOf(0, 2, 3, 5, 7, 8, 10),   // 0: Natural Minor (Aeolian)
        intArrayOf(0, 2, 3, 5, 7, 9, 10),   // 1: Dorian
        intArrayOf(0, 3, 5, 7, 10),         // 2: Minor Pentatonic
        intArrayOf(0, 1, 3, 5, 7, 8, 10),   // 3: Phrygian
        intArrayOf(0, 2, 4, 7, 9),          // 4: Major Pentatonic
        intArrayOf(0, 2, 4, 5, 7, 9, 10),   // 5: Mixolydian
        intArrayOf(0, 2, 3, 5, 7, 8, 11)    // 6: Harmonic Minor
    )

    /** Мрачные агрессивные лады для клубного баса [Signal.LOW] и сабвуфера [Signal.SUB]. */
    val CLUB_SCALES: Array<IntArray> = arrayOf(
        intArrayOf(0, 1, 3, 5, 7, 8, 10),   // 0: Phrygian (жёсткое техно / бас-хаус / фонк)
        intArrayOf(0, 1, 3, 5, 6, 8, 10),   // 1: Locrian (мрачный тритон, индустриальный клуб)
        intArrayOf(0, 2, 3, 5, 7, 8, 10),   // 2: Natural Minor (тёмный драйвовый бас)
        intArrayOf(0, 2, 3, 5, 7, 8, 11),   // 3: Harmonic Minor (напряжённый клубный рифф)
        intArrayOf(0, 1, 3, 6, 7, 8, 10)    // 4: Dark Chromatic-Phrygian (злой басовый грув)
    )

    /** 4-тактовые гармонические последовательности (ступень лада 0..6). */
    val PROGRESSIONS_7: Array<IntArray> = arrayOf(
        intArrayOf(0, 5, 2, 6),
        intArrayOf(0, 3, 5, 4),
        intArrayOf(0, 6, 5, 6),
        intArrayOf(0, 2, 6, 3),
        intArrayOf(0, 0, 3, 4),
        intArrayOf(0, 5, 3, 4),
        intArrayOf(0, 4, 5, 2),
        intArrayOf(0, 3, 6, 2)
    )

    val PROGRESSIONS_5: Array<IntArray> = arrayOf(
        intArrayOf(0, 3, 2, 4),
        intArrayOf(0, 4, 3, 2),
        intArrayOf(0, 2, 3, 4),
        intArrayOf(0, 0, 2, 3)
    )

    /** Тёмные клубные 4-тактовые последовательности басовых опор (акцент на тонике, b2, iv, bVI). */
    val CLUB_PROGRESSIONS: Array<IntArray> = arrayOf(
        intArrayOf(0, 0, 1, 0),   // i - i - bII - i (классика Hard Techno / Dark Club)
        intArrayOf(0, 5, 6, 1),   // i - bVI - bVII - bII (Bass House драйв)
        intArrayOf(0, 3, 5, 1),   // i - iv - bVI - bII (Phonk / Trap 808)
        intArrayOf(0, 0, 3, 4),   // i - i - iv - v (Warehouse)
        intArrayOf(0, 6, 5, 4),   // i - bVII - bVI - v (Андалузский клубный ход)
        intArrayOf(0, 1, 3, 1)    // i - bII - iv - bII (агрессивное давление)
    )

    /**
     * Секции 32-тактовой формы композиции.
     * Каждая секция управляет плотностью, драйвом и раскрытием низкочастотного фильтра.
     */
    enum class Section(
        val padEnergy: Double,
        val arpEnergy: Double,
        val drumEnergy: Double,
        val percEnergy: Double,
        val filterLift: Double
    ) {
        INTRO(padEnergy = 0.72, arpEnergy = 0.45, drumEnergy = 0.82, percEnergy = 0.45, filterLift = 0.35),
        GROOVE_A(padEnergy = 0.85, arpEnergy = 0.75, drumEnergy = 0.96, percEnergy = 0.72, filterLift = 0.62),
        BUILD(padEnergy = 0.95, arpEnergy = 0.90, drumEnergy = 1.00, percEnergy = 0.92, filterLift = 0.82),
        PEAK(padEnergy = 1.00, arpEnergy = 1.00, drumEnergy = 1.00, percEnergy = 1.00, filterLift = 1.00),
        BREAK(padEnergy = 0.88, arpEnergy = 0.78, drumEnergy = 0.56, percEnergy = 0.62, filterLift = 0.46),
        GROOVE_B(padEnergy = 0.92, arpEnergy = 0.92, drumEnergy = 1.00, percEnergy = 0.92, filterLift = 0.88)
    }

    /** 32-тактовая макро-форма (по 4 такта на секцию). */
    val SONG_FORM: Array<Section> = arrayOf(
        Section.INTRO,
        Section.GROOVE_A,
        Section.BUILD,
        Section.PEAK,
        Section.BREAK,
        Section.GROOVE_B,
        Section.PEAK,
        Section.GROOVE_A
    )

    /**
     * Тяжёлые клубные басовые шаблоны для [Signal.LOW] (16 шестнадцатых шагов в такте).
     * Весь грув живёт строго в низком и низко-среднем басовом регистре (без ярких хэтов и арпеджио).
     */
    data class ClubKit(
        val kick: Int,
        val bass: Int,
        val counterBass: Int,
        val darkSnare: Int,
        val darkPerc: Int,
        val octaveJump: Int,
        val glideSteps: Int,
        val swing: Double
    )

    val CLUB_KITS: Array<ClubKit> = arrayOf(
        // 0: Hard Techno Gallop — 4-on-the-floor + безостановочный галоп 16-х басов
        ClubKit(
            kick = 0x1111,        // 0, 4, 8, 12
            bass = 0xefee,        // плотный галоп с мощной сильной долей
            counterBass = 0x4444, // 2, 6, 10, 14 (off-beat Reese growl)
            darkSnare = 0x1010,   // 4, 12
            darkPerc = 0x4824,    // 2, 5, 11, 14
            octaveJump = 0x4444,  // октавные прыжки на слабых долях
            glideSteps = 0x8080,  // 7, 15
            swing = 0.03
        ),
        // 1: Dark Bass House — мощная прямая бочка + синкопированный качающий бас
        ClubKit(
            kick = 0x1151,        // 0, 4, 6, 8, 12
            bass = 0x6b5b,        // 0,1,3,4,6,8,9,11,13,14
            counterBass = 0x2088, // 3, 7, 13
            darkSnare = 0x1010,   // 4, 12
            darkPerc = 0x8428,    // 3, 5, 10, 15
            octaveJump = 0x2084,
            glideSteps = 0x4040,  // 6, 14
            swing = 0.07
        ),
        // 2: Phonk / Heavy 808 Club — сокрушительный синкопированный 808-кач
        ClubKit(
            kick = 0x2449,        // 0, 3, 6, 10, 13
            bass = 0x5d4b,        // 0, 1, 3, 6, 8, 10, 11, 12, 14
            counterBass = 0x0410, // 4, 10
            darkSnare = 0x1010,   // 4, 12
            darkPerc = 0xa248,    // 3, 6, 9, 13, 15
            octaveJump = 0x4408,
            glideSteps = 0x4008,  // 3, 14
            swing = 0.05
        ),
        // 3: Warehouse Industrial Techno — двойные удары бочки + тяжёлый 16-й Reese
        ClubKit(
            kick = 0x5111,        // 0, 4, 8, 12, 14
            bass = 0xdadb,        // 0, 1, 3, 4, 6, 7, 9, 11, 12, 14, 15
            counterBass = 0x2424, // 2, 5, 10, 13
            darkSnare = 0x1010,   // 4, 12
            darkPerc = 0x2944,    // 2, 6, 8, 11, 13
            octaveJump = 0x8822,
            glideSteps = 0x1010,
            swing = 0.02
        ),
        // 4: UK Bassline / Dark Speed Garage — прыгучий энергичный клубный рифф
        ClubKit(
            kick = 0x1111,        // 0, 4, 8, 12
            bass = 0x5b6d,        // 0, 2, 3, 5, 6, 8, 9, 11, 12, 14
            counterBass = 0x4242, // 1, 6, 9, 14
            darkSnare = 0x1010,   // 4, 12
            darkPerc = 0xa44a,    // 1, 3, 6, 10, 13, 15
            octaveJump = 0x4242,
            glideSteps = 0x8400,  // 10, 15
            swing = 0.09
        ),
        // 5: Acid / Dark Electro Pounder — ломаная бочка + злой резонансный бас
        ClubKit(
            kick = 0x2141,        // 0, 6, 8, 13
            bass = 0xb5b5,        // 0, 2, 4, 5, 7, 8, 10, 12, 13, 15
            counterBass = 0x4848, // 3, 6, 11, 14
            darkSnare = 0x1010,   // 4, 12
            darkPerc = 0x4290,    // 4, 7, 9, 14
            octaveJump = 0x1490,
            glideSteps = 0x2220,
            swing = 0.04
        )
    )

    /** Маски клубных разгонов/сбивок перед дропом (конец 4-го и 8-го тактов, шаги 8..15). */
    val CLUB_FILL_KICKS: IntArray = intArrayOf(0x5500, 0xd500, 0xaa00, 0xf500)
    val CLUB_FILL_BASS: IntArray = intArrayOf(0xf000, 0xee00, 0xfa00, 0xff00)
    val CLUB_FILL_PERCS: IntArray = intArrayOf(0xec00, 0xaa00, 0x7600, 0xd800)

    /**
     * Экстремальные сабвуферные фразы для [Signal.SUB]:
     * - [booms]: долгие саб-взрывы (600–2400 мс с насыщенным раскатом);
     * - [dives]: кривые погружения в бас (сверху вниз в 20–45 Гц по экспоненте / S-кривой);
     * - [bursts]: быстрые 16-е / стаккато серии ударов;
     * - [kicks]: тяжёлые низкие саб-бочки;
     * - [breathStep]: короткая микропауза-вдох прямо перед дропом (например, шаг 15).
     */
    data class SubPhrase(
        val booms: Int,
        val dives: Int,
        val bursts: Int,
        val kicks: Int,
        val breathStep: Int
    )

    val SUB_PHRASES: Array<SubPhrase> = arrayOf(
        // 0: Drop & Plunge — взрыв на 0, кривое погружение на 6, быстрая очередь 12..14, вдох на 15
        SubPhrase(booms = 0x0001, dives = 0x0040, bursts = 0x7000, kicks = 0x1041, breathStep = 15),
        // 1: Rolling Sub Cannons — бум 0, погружение 4, пулемётная серия 8..10, тяжёлый бум 12, вдох 15
        SubPhrase(booms = 0x1001, dives = 0x0010, bursts = 0x0700, kicks = 0x1111, breathStep = 15),
        // 2: Staccato -> Abyss — быстрые удары 0..2, вдох 3, глубочайшее S-погружение 4, двойной бум 10, 12
        SubPhrase(booms = 0x1401, dives = 0x0010, bursts = 0x0006, kicks = 0x1411, breathStep = 3),
        // 3: 808 Earthquake — взрыв 0, короткая очередь 3..5, погружение 8, мощный держ 12, вдох 15
        SubPhrase(booms = 0x1001, dives = 0x0100, bursts = 0x0038, kicks = 0x1109, breathStep = 15),
        // 4: Pressure Wave -> Burst — долгий бум 0, S-погружение 8, стремительная 16-я серия 11..14
        SubPhrase(booms = 0x0001, dives = 0x0100, bursts = 0x7800, kicks = 0x1901, breathStep = 15)
    )

    /** Циклические паттерны тяжёлого промышленного оборудования для [Signal.HIGH] (НЕ музыка). */
    data class MachinePattern(
        val motorPulse: Int,
        val relayAccents: Int,
        val surgeSteps: Int
    )

    val MACHINE_PATTERNS: Array<MachinePattern> = arrayOf(
        MachinePattern(motorPulse = 0x1111, relayAccents = 0x4444, surgeSteps = 0x0101),
        MachinePattern(motorPulse = 0x5555, relayAccents = 0x1010, surgeSteps = 0x0001),
        MachinePattern(motorPulse = 0x5151, relayAccents = 0x0480, surgeSteps = 0x0401),
        MachinePattern(motorPulse = 0x4925, relayAccents = 0x8020, surgeSteps = 0x1001)
    )

    /** Шаблоны грува для [Signal.NOISE] (атмосферный брейк/электро-шум). */
    data class GrooveKit(
        val kick: Int,
        val snare: Int,
        val ghostSnare: Int,
        val closedHat: Int,
        val openHat: Int,
        val perc: Int,
        val bass: Int,
        val arp: Int,
        val swing: Double
    )

    val DOWNTEMPO_KITS: Array<GrooveKit> = arrayOf(
        GrooveKit(0x0501, 0x1010, 0x8280, 0x5555, 0x0404, 0x2088, 0x4509, 0x2a54, 0.14),
        GrooveKit(0x0481, 0x1010, 0x4020, 0xdddd, 0x0800, 0x8844, 0x2489, 0x5294, 0.18),
        GrooveKit(0x0901, 0x1010, 0x0240, 0xaaaa, 0x4004, 0x1248, 0x4905, 0x4a2a, 0.12)
    )

    val MID_KITS: Array<GrooveKit> = arrayOf(
        GrooveKit(0x1111, 0x1010, 0x8200, 0x5555, 0x4444, 0x2884, 0x4925, 0x5a5a, 0.08),
        GrooveKit(0x1111, 0x1010, 0x0280, 0xbbbb, 0x4040, 0x8428, 0x2549, 0xa52a, 0.10),
        GrooveKit(0x2141, 0x1010, 0x8080, 0x7777, 0x0808, 0x4290, 0x2945, 0x55a4, 0.06),
        GrooveKit(0x1511, 0x1010, 0x4000, 0xeeee, 0x4444, 0x0a42, 0x54a5, 0x294a, 0.05)
    )

    val FAST_KITS: Array<GrooveKit> = arrayOf(
        GrooveKit(0x0401, 0x1010, 0x8280, 0x5555, 0x4004, 0x2848, 0x4485, 0x52a4, 0.04),
        GrooveKit(0x1111, 0x1010, 0x8000, 0xaaaa, 0x4444, 0x2492, 0xeeee, 0x5a52, 0.0),
        GrooveKit(0x0841, 0x1010, 0x4220, 0xdddd, 0x0400, 0x8244, 0x2849, 0x4a94, 0.05)
    )

    val FILL_SNARES: IntArray = intArrayOf(0xd000, 0xa800, 0xf000, 0x5400)
    val FILL_PERCS: IntArray = intArrayOf(0xec00, 0x7600, 0xaa00, 0xd800)

    data class HitPattern(
        val mainHits: Int,
        val secondaryToms: Int,
        val rimAccents: Int,
        val metallicBell: Int
    )

    val HIT_PATTERNS: Array<HitPattern> = arrayOf(
        HitPattern(0x1111, 0x24a0, 0x4848, 0x0101),
        HitPattern(0x0941, 0x52a0, 0x2448, 0x1001),
        HitPattern(0x1511, 0xa248, 0x4044, 0x0101),
        HitPattern(0x2141, 0x4a28, 0x8490, 0x0401)
    )

    data class PulsePattern(
        val mainPulse: Int,
        val counterPulse: Int,
        val shimmerStep: Int
    )

    val PULSE_PATTERNS: Array<PulsePattern> = arrayOf(
        PulsePattern(mainPulse = 0x1111, counterPulse = 0x4924, shimmerStep = 0x4444),
        PulsePattern(mainPulse = 0x1111, counterPulse = 0x5555, shimmerStep = 0x2020),
        PulsePattern(mainPulse = 0x5151, counterPulse = 0x2a4a, shimmerStep = 0x8404),
        PulsePattern(mainPulse = 0x1111, counterPulse = 0x9249, shimmerStep = 0x0808)
    )

    /** Возвращает полутоновое смещение для ступени [degree] в выбранном ладе [scale]. */
    fun degreeToSemitones(scale: IntArray, degree: Int): Int {
        val len = scale.size
        val oct = Math.floorDiv(degree, len)
        val idx = Math.floorMod(degree, len)
        return oct * 12 + scale[idx]
    }

    /** Трезвучие/септаккорд в полутонах от тоники лада для ступени [rootDegree]. */
    fun chordSemitones(scale: IntArray, rootDegree: Int, includeSeventh: Boolean): IntArray {
        val r = degreeToSemitones(scale, rootDegree)
        val third = degreeToSemitones(scale, rootDegree + 2)
        val fifth = degreeToSemitones(scale, rootDegree + 4)
        return if (includeSeventh) {
            intArrayOf(r, third, fifth, degreeToSemitones(scale, rootDegree + 6))
        } else {
            intArrayOf(r, third, fifth)
        }
    }

    /** Частота, сдвинутая на [semitones] полутонов. */
    fun shiftHz(baseHz: Double, semitones: Int): Double =
        baseHz * 2.0.pow(semitones / 12.0)

    /**
     * Сдвигает частоту на целое число октав в целевой диапазон `[minHz, maxHz]`.
     */
    fun foldIntoRegister(hz: Double, minHz: Double, maxHz: Double): Double {
        var f = hz.coerceAtLeast(15.0)
        var guard = 0
        while (f < minHz && guard < 10) {
            f *= 2.0
            guard++
        }
        guard = 0
        while (f > maxHz && guard < 10) {
            f *= 0.5
            guard++
        }
        return f.coerceIn(15.0, 18_000.0)
    }

    /**
     * Монотонное логарифмическое отображение `Signal.HIGH` (`250..16000 Гц`) в низко-средний
     * фундамент силового трансформатора / тяжёлой техники (`55..220 Гц`).
     */
    fun transformerFundamentalHz(rawHz: Int): Double {
        val clamped = rawHz.toDouble().coerceIn(250.0, 16_000.0)
        val norm = ln(clamped / 250.0) / ln(16_000.0 / 250.0)
        return 55.0 * 4.0.pow(norm)
    }

    /**
     * Монотонное отображение `Signal.HIGH` (`250..16000 Гц`) в резонанс кожуха трансформатора (`155..980 Гц`).
     */
    fun transformerEnclosureHz(rawHz: Int): Double {
        val clamped = rawHz.toDouble().coerceIn(250.0, 16_000.0)
        val norm = ln(clamped / 250.0) / ln(16_000.0 / 250.0)
        return 155.0 * (980.0 / 155.0).pow(norm)
    }

    /** Монотонная яркость/насыщенность верхних гармоник электрического гула (`0.18..1.0`). */
    fun transformerBrightness(rawHz: Int): Double {
        val clamped = rawHz.toDouble().coerceIn(250.0, 16_000.0)
        val norm = ln(clamped / 250.0) / ln(16_000.0 / 250.0)
        return (0.18 + 0.82 * norm).coerceIn(0.18, 1.0)
    }

    /** Выбирает базовую частоту-опору для текущего [Signal] и `seed`. */
    fun baseRootHz(settings: GeneratorSettings, seedRng: Random): Double = when (settings.signal) {
        Signal.NOISE -> {
            val roots = doubleArrayOf(55.0, 61.74, 65.41, 73.42, 82.41, 98.0)
            roots[seedRng.nextInt(roots.size)]
        }
        Signal.HIGH -> transformerFundamentalHz(settings.hz)
        else -> settings.hz.toDouble()
    }

    /** Применяет ограничение перепадов тона `motion` (для LOW и SUB). */
    fun clampBassSemitones(settings: GeneratorSettings, semitones: Int): Int {
        if (!settings.signal.isBass) return semitones
        if (settings.motion == 0) return 0
        return semitones.coerceIn(-settings.motion, settings.motion)
    }

    /** Ограничивает басовую частоту допустимым диапазоном сигнала. */
    fun bassHzFor(settings: GeneratorSettings, semitones: Int, noiseRootHz: Double): Double {
        val clamped = clampBassSemitones(settings, semitones)
        return when (settings.signal) {
            Signal.LOW, Signal.SUB -> {
                val raw = shiftHz(settings.hz.toDouble(), clamped)
                raw.coerceIn(settings.signal.range.first.toDouble(), settings.signal.range.last.toDouble())
            }
            Signal.HIGH -> transformerFundamentalHz(settings.hz)
            Signal.NOISE -> shiftHz(noiseRootHz, semitones.coerceIn(-7, 12)).coerceIn(42.0, 160.0)
        }
    }

    /** Регистр аккордового подклада (используется для Signal.NOISE). */
    fun padHzFor(settings: GeneratorSettings, semitones: Int, noiseRootHz: Double): Double {
        val anchor = when (settings.signal) {
            Signal.NOISE -> foldIntoRegister(noiseRootHz, 150.0, 360.0)
            Signal.HIGH -> transformerEnclosureHz(settings.hz)
            Signal.SUB -> settings.hz.toDouble().coerceIn(20.0, 80.0)
            Signal.LOW -> settings.hz.toDouble().coerceIn(32.0, 220.0)
        }
        return shiftHz(anchor, semitones.coerceIn(-12, 12)).coerceIn(40.0, 1_400.0)
    }

    /** Регистр верхнего слоя (используется для Signal.NOISE). */
    fun leadHzFor(settings: GeneratorSettings, semitones: Int, noiseRootHz: Double): Double {
        val anchor = when (settings.signal) {
            Signal.NOISE -> foldIntoRegister(noiseRootHz, 260.0, 640.0)
            Signal.HIGH -> transformerEnclosureHz(settings.hz)
            Signal.SUB -> settings.hz.toDouble().coerceIn(20.0, 80.0)
            Signal.LOW -> settings.hz.toDouble().coerceIn(32.0, 220.0)
        }
        return shiftHz(anchor, semitones.coerceIn(-12, 12)).coerceIn(40.0, 2_800.0)
    }
}
