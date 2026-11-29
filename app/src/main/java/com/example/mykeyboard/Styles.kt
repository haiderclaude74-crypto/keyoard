package com.example.mykeyboard

class Style(
    val name: String,
    private val sampleText: String,
    val local: Boolean,              // يصلح للكتابة المباشرة حرفاً بحرف
    val joiner: String = "",         // زخرفة تُضاف بعد الحرف (للعربي)
    private val fn: (String) -> String,
    private val post: (String) -> String = { it }
) {
    fun apply(t: String): String = post(fn(t))
    fun applyChar(c: String): String = fn(c)
    val sample: String get() = apply(sampleText)
}

object Styles {

    private fun perCp(t: String, f: (Int) -> String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            val cp = t.codePointAt(i)
            i += Character.charCount(cp)
            sb.append(f(cp))
        }
        return sb.toString()
    }

    private fun cpStr(cp: Int) = String(Character.toChars(cp))

    private fun alpha(up: Int, low: Int, dig: Int = -1): (String) -> String = { t ->
        perCp(t) { cp ->
            cpStr(
                when {
                    cp in 65..90 -> up + cp - 65
                    cp in 97..122 -> low + cp - 97
                    dig >= 0 && cp in 48..57 -> dig + cp - 48
                    else -> cp
                }
            )
        }
    }

    private const val NONJOIN = "ادذرزوأإآؤةىء"
    private const val SMALL_CAPS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ"
    private const val DECO = "ـﮩ٨ـ"

    private fun isArLetter(c: Char) = c in '\u0621'..'\u064A' || "پچگڤژک".indexOf(c) >= 0
    private fun joins(c: Char) =
        (c in '\u0621'..'\u064A' && NONJOIN.indexOf(c) < 0) || "پچگڤک".indexOf(c) >= 0

    private fun arPerChar(t: String, f: (Char, String) -> String): String =
        perCp(t) { cp ->
            val s = cpStr(cp)
            if (cp < 0x10000) f(cp.toChar(), s) else s
        }

    private fun wrap(l: String, r: String): (String) -> String = { t -> "$l $t $r" }

    // ---------- مساعدات إضافية ----------
    private fun upperOnly(base: Int): (String) -> String = { t ->
        perCp(t) { cp ->
            when (cp) {
                in 65..90 -> cpStr(base + cp - 65)
                in 97..122 -> cpStr(base + cp - 97)
                else -> cpStr(cp)
            }
        }
    }

    private fun doubleStruck(): (String) -> String {
        val ex = mapOf(
            'C' to 0x2102, 'H' to 0x210D, 'N' to 0x2115, 'P' to 0x2119,
            'Q' to 0x211A, 'R' to 0x211D, 'Z' to 0x2124
        )
        return { t ->
            perCp(t) { cp ->
                val ch = if (cp < 0x10000) cp.toChar() else ' '
                cpStr(
                    when {
                        ex.containsKey(ch) -> ex.getValue(ch)
                        cp in 65..90 -> 0x1D538 + cp - 65
                        cp in 97..122 -> 0x1D552 + cp - 97
                        cp in 48..57 -> 0x1D7D8 + cp - 48
                        else -> cp
                    }
                )
            }
        }
    }

    private fun combining(mark: String): (String) -> String = { t ->
        perCp(t) { cp -> if (Character.isWhitespace(cp)) cpStr(cp) else cpStr(cp) + mark }
    }

    /** تطويل بحرف/رمز بين الحروف المتصلة */
    private fun joinStyle(name: String, sample: String, j: String): Style =
        Style(name, sample, true, joiner = j,
            fn = { t -> arPerChar(t) { c, s -> if (joins(c)) s + j else s } },
            post = { t -> t.replace(Regex(Regex.escape(j) + "(?=\\s|$)"), "") })

    /** زخرفة بين الحروف: ـ رمز ـ */
    private fun deco(sym: String) = joinStyle("ـ$sym" + "ـ", "كتب", "ـ$sym" + "ـ")

    /** تشكيل بحركة واحدة أو أكثر */
    private fun tashkeel(name: String, marks: String): Style =
        Style(name, "كتابة", true,
            fn = { t -> arPerChar(t) { c, s -> if (isArLetter(c)) s + marks else s } })

    /** تشكيل مختلط (فتحة/ضمة/كسرة بالتناوب حسب الحرف) */
    private val mixedMarks = arrayOf("\u064E", "\u064F", "\u0650")

    private fun frame(name: String, l: String, r: String = l) =
        Style(name, "نص", false, fn = wrap(l, r))

    /** يبدّل كل حرف إنجليزي بما يقابله من جدول فيه 26 رمز (a..z) */
    private fun table(name: String, letters: String): Style =
        Style(name, "Abc", true, fn = { t ->
            perCp(t) { cp ->
                when (cp) {
                    in 97..122 -> letters[cp - 97].toString()
                    in 65..90 -> letters[cp - 65].toString()
                    else -> cpStr(cp)
                }
            }
        })

    /** أبجدية رياضية فيها حروف مكانها خارج التسلسل (ex) */
    private fun alphaEx(up: Int, low: Int, ex: Map<Char, Int>): (String) -> String = { t ->
        perCp(t) { cp ->
            val special = if (cp < 128) ex[cp.toChar()] else null
            cpStr(
                special ?: when (cp) {
                    in 65..90 -> up + cp - 65
                    in 97..122 -> low + cp - 97
                    else -> cp
                }
            )
        }
    }

    private const val SUPER = "ᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖqʳˢᵗᵘᵛʷˣʸᶻ"
    private const val FLIPPED = "ɐqɔpǝɟƃɥᴉɾʞlɯuodbɹsʇnʌʍxʎz"

    private fun upsideDown(t: String): String {
        val sb = StringBuilder()
        for (i in t.indices.reversed()) {
            val c = t[i].lowercaseChar()
            sb.append(if (c in 'a'..'z') FLIPPED[c - 'a'] else t[i])
        }
        return sb.toString()
    }

    private val newSections: List<Pair<String, List<Style>>> = listOf(
        "🆕 إنجليزي إضافي" to listOf(
            Style("Script Light", "Abc", true, fn = alphaEx(0x1D49C, 0x1D4B6, mapOf(
                'B' to 0x212C, 'E' to 0x2130, 'F' to 0x2131, 'H' to 0x210B, 'I' to 0x2110,
                'L' to 0x2112, 'M' to 0x2133, 'R' to 0x211B,
                'e' to 0x212F, 'g' to 0x210A, 'o' to 0x2134
            ))),
            Style("Fraktur Light", "Abc", true, fn = alphaEx(0x1D504, 0x1D51E, mapOf(
                'C' to 0x212D, 'H' to 0x210C, 'I' to 0x2111, 'R' to 0x211C, 'Z' to 0x2128
            ))),
            Style("Super", "Abc 123", true, fn = { t ->
                perCp(t) { cp ->
                    when (cp) {
                        in 97..122 -> SUPER[cp - 97].toString()
                        in 65..90 -> SUPER[cp - 65].toString()
                        in 48..57 -> "⁰¹²³⁴⁵⁶⁷⁸⁹"[cp - 48].toString()
                        else -> cpStr(cp)
                    }
                }
            }),
            table("Greek", "αвc∂єfgнιנкℓмησρqяѕтυνωχуz"),
            table("Currency", "₳฿₵ĐɆ₣₲ⱧłJ₭Ⱡ₥₦Ø₱QⱤ₴₮ɄV₩ӾɎⱫ"),
            table("Asian", "卂乃匚ᗪ乇千Ꮆ卄丨ﾌҜㄥ爪几ㄖ卩Ɋ尺丂ㄒㄩᐯ山乂ㄚ乙"),
            table("Accent", "ábćdéfǵhíjḱĺḿńóṕqŕśtúvẃxýź"),
            table("Strong", "ΔβĆĐ€₣ǤĦƗĴҜŁΜŇØƤQŘŞŦỮVŴЖ¥Ž"),
            Style("Brackets", "Abc", true, fn = { t ->
                perCp(t) { cp ->
                    cpStr(
                        when (cp) {
                            in 97..122 -> 0x249C + cp - 97
                            in 65..90 -> 0x249C + cp - 65
                            in 49..57 -> 0x2474 + cp - 49
                            else -> cp
                        }
                    )
                }
            }),
            Style("Flip", "Abc", false, fn = { t -> upsideDown(t) }),
            Style("Double Line", "Abc", true, fn = combining("\u0333")),
            Style("Double Over", "Abc", true, fn = combining("\u033F")),
            Style("Cross", "Abc", true, fn = combining("\u033D")),
            Style("Tilde Mid", "Abc", true, fn = combining("\u0334")),
            Style("Ring", "Abc", true, fn = combining("\u030A")),
            Style("Two Dots", "Abc", true, fn = combining("\u0308"))
        ),

        "🆕 تطويل مزخرف" to listOf(
            joinStyle("تطويل فتحة", "كتب", "ـ\u064E"),
            joinStyle("تطويل كسرة", "كتب", "ـ\u0650"),
            joinStyle("تطويل شدّة", "كتب", "ـ\u0651"),
            joinStyle("تطويل ألف", "كتب", "ـ\u0670"),
            joinStyle("تطويل مدّة", "كتب", "ـ\u0653"),
            joinStyle("تطويل نقاط", "كتب", "ـ\u06DB"),
            deco("❤"), deco("۞"), deco("✯"), deco("❦"), deco("ღ"),
            deco("♛"), deco("✶"), deco("❖"), deco("♫")
        ),

        "🆕 حركات وخطوط عربية" to listOf(
            tashkeel("ألف خنجرية", "\u0670"),
            tashkeel("مدّة", "\u0653"),
            tashkeel("نقاط فوق", "\u06DB"),
            tashkeel("خط بالنص", "\u0336"),
            tashkeel("خط تحت", "\u0332"),
            tashkeel("شدّة+تنوين", "\u0651\u064B")
        ),

        "🆕 أطر إضافية" to listOf(
            frame("تاج", "👑"),
            frame("وردة", "🌹"),
            frame("لمعان", "✨"),
            frame("نار", "🔥"),
            frame("قلب مزخرف", "ღ"),
            frame("ختم", "۞"),
            frame("أقواس ٤", "⟦", "⟧"),
            frame("أقواس ٥", "「", "」"),
            frame("أقواس ٦", "〖", "〗"),
            frame("نجوم ناعمة", "⋆｡°✩", "✩°｡⋆"),
            frame("دوائر", "◦•●", "●•◦"),
            frame("أعمدة", "▁▂▄", "▄▂▁"),
            frame("موجة", "ıllı"),
            frame("ريشة", "»»——", "——««")
        )
    )

    /** يحط رمز بين الكلمات */
    private fun between(name: String, sym: String): Style =
        Style(name, "نص حلو", false, fn = { t -> t.trim().split(Regex(" +")).joinToString(" $sym ") })

    private val moreSections: List<Pair<String, List<Style>>> = listOf(
        "✨ إنجليزي جديد" to listOf(
            table("Canadian", "ᗩᗷᑕᗪEᖴGᕼIᒍKᒪᗰᑎOᑭᑫᖇSTᑌᐯᗯXYZ"),
            table("Thai", "ค๒ς๔єŦﻮђเןкɭ๓ภ๏קợгรՇยשฬאץչ"),
            table("Hook", "ąɓƈɗɛƒɠɦıʝƙℓɱɲøƥʠɾʂƭųʋɯҳყʑ"),
            table("Cyrillic", "аъсдэfБнїјкгѫпѳрфяѕтцvшхчз"),
            table("Stroke", "Ⱥƀȼđɇfǥħɨɉꝁłmnøᵽꝗɍsŧʉvwxɏƶ"),
            Style("Tilde Below", "Abc", true, fn = combining("\u0330")),
            Style("Hat Below", "Abc", true, fn = combining("\u032D")),
            Style("X Below", "Abc", true, fn = combining("\u0353")),
            Style("Equal Below", "Abc", true, fn = combining("\u0347")),
            Style("Dot Above", "Abc", true, fn = combining("\u0307")),
            Style("Hat", "Abc", true, fn = combining("\u0302")),
            Style("Caron", "Abc", true, fn = combining("\u030C"))
        ),

        "✨ زخرفة عربية جديدة" to listOf(
            deco("❥"), deco("✪"), deco("❃"), deco("✾"), deco("☼"),
            deco("✤"), deco("❈"), deco("♣"), deco("♦"), deco("◆"),
            deco("○"), deco("☽"), deco("✺"), deco("♕"), deco("❉"),
            joinStyle("تطويل سين", "كتب", "ـ\u06DC"),
            joinStyle("تطويل ميم", "كتب", "ـ\u06D8"),
            joinStyle("تطويل طاء", "كتب", "ـ\u0615")
        ),

        "✨ حركات جديدة" to listOf(
            tashkeel("ألف تحت", "\u0656"),
            tashkeel("ضمة مقلوبة", "\u0657"),
            tashkeel("علامة نون", "\u0658"),
            tashkeel("ميم صغيرة", "\u06E2"),
            tashkeel("سين فوق", "\u06DC"),
            tashkeel("شدّة+ألف", "\u0651\u0670")
        ),

        "✨ بين الكلمات" to listOf(
            between("قلب", "♡"), between("نجمة", "✦"), between("وردة", "✿"),
            between("نقطة", "•"), between("هلال", "☾"), between("سهم", "⟵")
        ),

        "✨ أطر جديدة" to listOf(
            frame("سهام", "⊱", "⊰"),
            frame("قلوب ❥", "❥"),
            frame("بريق", "✧･ﾟ", "ﾟ･✧"),
            frame("سقف", "╰☆", "☆╮"),
            frame("باركود", "▌│█║", "║█│▌"),
            frame("تدرّج", "░▒▓", "▓▒░"),
            frame("مزدوجة", "«", "»"),
            frame("شهاب", "☆彡", "彡☆"),
            frame("أمواج", "¸.•´¯`", "´¯`•.¸"),
            frame("أقواس ٧", "⌜", "⌟"),
            frame("أقواس ٨", "⦃", "⦄"),
            frame("ماس", "◆◇", "◇◆"),
            frame("فراشة", "🦋"),
            frame("ملكي", "♛", "♛"),
            frame("موسيقى", "♫•*¨", "¨*•♫")
        )
    )

    private val longSections: List<Pair<String, List<Style>>> = listOf(
        "➰ تطويل جديد" to listOf(
            joinStyle("تطويل ٤", "كتب", "ــــ"),
            joinStyle("تطويل ٥", "كتب", "ـــــ"),
            joinStyle("تطويل ٦", "كتب", "ــــــ"),
            joinStyle("تطويل ضمة", "كتب", "ـ\u064F"),
            joinStyle("تطويل سكون", "كتب", "ـ\u0652"),
            joinStyle("تطويل تنوين", "كتب", "ـ\u064B"),
            joinStyle("تطويل تنوين ضم", "كتب", "ـ\u064C"),
            joinStyle("تطويل تنوين كسر", "كتب", "ـ\u064D"),
            joinStyle("تطويل شدّة+فتحة", "كتب", "ـ\u0651\u064E"),
            joinStyle("فتحة مزدوج", "كتب", "ـ\u064Eـ\u064E"),
            joinStyle("كسرة وفتحة", "كتب", "ـ\u064E\u0650ـ"),
            joinStyle("تطويل خط تحت", "كتب", "ـ\u0332ـ\u0332"),
            joinStyle("تطويل خط فوق", "كتب", "ـ\u0305ـ\u0305"),
            joinStyle("تطويل مشطوب", "كتب", "ـ\u0337ـ\u0337"),
            joinStyle("تطويل خطين", "كتب", "ـ\u0333ـ\u0333"),
            joinStyle("تطويل موج", "كتب", "ـ\u0303ـ\u0303"),
            joinStyle("تطويل نقطتين", "كتب", "ـ\u0308ـ\u0308"),
            joinStyle("تطويل قوس", "كتب", "ـ\u035Cـ"),
            joinStyle("تطويل دائرة", "كتب", "ـ\u06DFـ"),
            joinStyle("تطويل معين", "كتب", "ـ\u06ECـ"),
            joinStyle("تطويل نقطة تحت", "كتب", "ـ\u065Cـ"),
            joinStyle("تطويل ياء", "كتب", "ـ\u06E7ـ"),
            joinStyle("تطويل نون", "كتب", "ـ\u06E8ـ"),
            joinStyle("تطويل هاء", "كتب", "ـﮩـ"),
            joinStyle("تطويل نبض", "كتب", "ـﮩ٨ـﮩـ"),
            joinStyle("تطويل هہ", "كتب", "ـہہـ"),
            joinStyle("تطويل ۪", "كتب", "ـ\u06EAـ\u06EA"),
            joinStyle("تطويل ۫", "كتب", "ـ\u06EBـ")
        )
    )

    val sections: List<Pair<String, List<Style>>> = longSections + moreSections + newSections + listOf(
        "🔤 إنجليزي" to listOf(
            Style("Bold", "Abc 123", true, fn = alpha(0x1D400, 0x1D41A, 0x1D7CE)),
            Style("Italic", "Abc", true, fn = { t ->
                perCp(t) { cp ->
                    cpStr(
                        when {
                            cp == 104 -> 0x210E
                            cp in 65..90 -> 0x1D434 + cp - 65
                            cp in 97..122 -> 0x1D44E + cp - 97
                            else -> cp
                        }
                    )
                }
            }),
            Style("Bold Italic", "Abc", true, fn = alpha(0x1D468, 0x1D482)),
            Style("Script", "Abc", true, fn = alpha(0x1D4D0, 0x1D4EA)),
            Style("Fraktur", "Abc", true, fn = alpha(0x1D56C, 0x1D586)),
            Style("Double", "Abc 123", true, fn = doubleStruck()),
            Style("Sans", "Abc 123", true, fn = alpha(0x1D5A0, 0x1D5BA, 0x1D7E2)),
            Style("Sans Bold", "Abc 123", true, fn = alpha(0x1D5D4, 0x1D5EE, 0x1D7EC)),
            Style("Sans Italic", "Abc", true, fn = alpha(0x1D608, 0x1D622)),
            Style("Sans B-I", "Abc", true, fn = alpha(0x1D63C, 0x1D656)),
            Style("Mono", "Abc 123", true, fn = alpha(0x1D670, 0x1D68A, 0x1D7F6)),
            Style("Wide", "Abc 123", true, fn = alpha(0xFF21, 0xFF41, 0xFF10)),
            Style("Circled", "Abc 123", true, fn = { t ->
                perCp(t) { cp ->
                    cpStr(
                        when {
                            cp in 65..90 -> 0x24B6 + cp - 65
                            cp in 97..122 -> 0x24D0 + cp - 97
                            cp in 49..57 -> 0x2460 + cp - 49
                            cp == 48 -> 0x24EA
                            else -> cp
                        }
                    )
                }
            }),
            Style("Dark Circle", "Abc", true, fn = upperOnly(0x1F150)),
            Style("Squared", "Abc", true, fn = upperOnly(0x1F130)),
            Style("Dark Square", "Abc", true, fn = upperOnly(0x1F170)),
            Style("Small Caps", "Abc", true, fn = { t ->
                perCp(t) { cp ->
                    when (cp) {
                        in 97..122 -> SMALL_CAPS[cp - 97].toString()
                        in 65..90 -> SMALL_CAPS[cp - 65].toString()
                        else -> cpStr(cp)
                    }
                }
            }),
            Style("Strike", "Abc", true, fn = combining("\u0336")),
            Style("Underline", "Abc", true, fn = combining("\u0332")),
            Style("Overline", "Abc", true, fn = combining("\u0305")),
            Style("Slash", "Abc", true, fn = combining("\u0338")),
            Style("Dotted", "Abc", true, fn = combining("\u0323")),
            Style("Wavy", "Abc", true, fn = combining("\u0303"))
        ),

        "✒ تطويل" to listOf(
            joinStyle("تطويل", "كتابة", "ـ"),
            joinStyle("تطويل ٢", "كتابة", "ــ"),
            joinStyle("تطويل ٣", "كتابة", "ـــ")
        ),

        "🌸 زخرفة بين الحروف" to listOf(
            Style("مزخرف", "كتب", true, joiner = DECO,
                fn = { t -> arPerChar(t) { c, s -> if (joins(c)) s + DECO else s } },
                post = { t -> t.replace(Regex(Regex.escape(DECO) + "(?=\\s|$)"), "") }),
            deco("♥"), deco("✿"), deco("❀"), deco("★"), deco("☆"),
            deco("♡"), deco("•"), deco("°"), deco("✦"), deco("❁"),
            deco("☪"), deco("♪"), deco("✧"), deco("⚡"), deco("☘")
        ),

        "〰 تشكيل" to listOf(
            tashkeel("فتحة", "\u064E"),
            tashkeel("ضمة", "\u064F"),
            tashkeel("كسرة", "\u0650"),
            tashkeel("شدّة", "\u0651"),
            tashkeel("سكون", "\u0652"),
            tashkeel("تنوين", "\u064B"),
            tashkeel("شدّة+فتحة", "\u0651\u064E"),
            tashkeel("شدّة+ضمة", "\u0651\u064F"),
            tashkeel("شدّة+كسرة", "\u0651\u0650"),
            Style("مختلط", "كتابة", true,
                fn = { t ->
                    arPerChar(t) { c, s ->
                        if (isArLetter(c)) s + mixedMarks[c.code % 3] else s
                    }
                })
        ),

        "🎀 أطر (على النص الموجود)" to listOf(
            frame("نجوم", "★"),
            frame("نجمة", "✦"),
            frame("زهور", "❀"),
            frame("ورد", "✿"),
            frame("قلوب", "♥"),
            frame("قلب", "💗"),
            frame("هلال", "☪"),
            frame("أقواس", "『", "』"),
            frame("أقواس ٢", "【", "】"),
            frame("أقواس ٣", "《", "》"),
            frame("قرآني", "\uFD3F", "\uFD3E"),
            frame("زخرفة", "༺", "༻"),
            frame("زخرفة ٢", "꧁", "꧂"),
            frame("زخرفة ٣", "⚜", "⚜"),
            frame("زخرفة ٤", "❖", "❖"),
            frame("خطوط", "━━", "━━"),
            frame("نقاط", "•°•", "•°•"),
            frame("سهم", "➤", "◄")
        )
    )

    val all: List<Style> = sections.flatMap { it.second }
}
