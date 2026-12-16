// Word associations adapted from Dot-Play lyricIcons.ts (0c73d0cf), Copyright (c) 2026 Ansh Bhatt.
// MIT license in the app's open-source notices. The outline drawings here are original.
package com.prism.music.ui.tv.kinetic

import android.graphics.Path
import androidx.core.graphics.PathParser

private val nonWord = Regex("""[^\p{L}\p{M}']""")
private fun normalized(word: String) =
    word.lowercase().replace('’', '\'').replace(nonWord, "").removeSuffix("'s")

private class LyricSymbol(pathData: String) {
    val path: Path by lazy { requireNotNull(PathParser.createPathFromPathData(pathData)) }
}

// A shared, lazily decoded outline per subject, including Hindi and romanized cues.
private val keywords = buildMap<String, LyricSymbol> {
    fun icon(words: String, pathData: String) {
        val symbol = LyricSymbol(pathData)
        for (word in words.split(' ')) put(word, symbol)
    }
    icon("wait waiting intezaar intezar इंतज़ार", "M5 3H19M5 21H19M7 3V6Q7 8 10 10L14 14Q17 16 17 18V21M17 3V6Q17 8 14 10L10 14Q7 16 7 18V21")
    icon("time minute minutes hour clock waqt samay pal वक़्त वक्त पल", "M12 3A9 9 0 1 0 12 21A9 9 0 1 0 12 3M12 7V12L16 14")
    icon("heart love loving dil pyaar pyar ishq mohabbat jaan दिल प्यार इश्क़ मोहब्बत जान", "M12 21L4 13C-2 6 7 0 12 7C17 0 26 6 20 13Z")
    icon("fire burn burning flame flames hot aag आग", "M12 22C-1 20 5 8 9 7L10 12Q15 8 12 2C24 12 20 21 12 22Z")
    icon("rain raining tears cry crying baarish barish aansu बारिश आँसू", "M6 14C0 12 2 6 7 7C9 0 19 2 18 8Q25 10 20 14M9 13L7 17M14 14L11 21M18 17L17 19")
    icon("night nights moon raat chaand chand रात चाँद", "M21 14C17 25 3 22 3 12Q3 4 12 3C9 10 14 16 21 14Z")
    icon("sun day sunshine morning din suraj दिन सूरज", "M7 12A5 5 0 1 0 17 12A5 5 0 1 0 7 12M12 2V4M12 20V22M2 12H4M20 12H22M5 5L6 6M18 18L19 19M5 19L6 18M18 6L19 5")
    icon("star stars tara taare तारे", "M12 2L15 8L22 10L17 15L18 21L12 18L6 21L7 15L2 10L9 8Z")
    icon("music song songs sing singing gaana gana गाना", "M9 18V6L20 3V15M9 18A3 3 0 1 1 3 18A3 3 0 1 1 9 18M20 15A3 3 0 1 1 14 15A3 3 0 1 1 20 15")
    icon("phone call calling", "M7 3H5Q2 3 3 8C5 16 15 22 19 21Q21 21 21 18V16L16 14L14 16Q10 14 8 10L10 8Z")
    icon("car drive driving ride gaadi gaddi गाड़ी", "M3 17V12L6 6H18L21 12V17ZM3 12H21M6 17V20M18 17V20M7 14.5H8M16 14.5H17")
    icon("money cash paisa paise पैसा", "M2 6H22V18H2ZM15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12M5 12H5.5M18.5 12H19")
    icon("home house ghar घर", "M2 11L12 3L22 11M5 10V21H10V15H14V21H19V10")
    icon("eyes eye see look aankhein ankhiyan नज़र आँखें", "M2 12Q12 -3 22 12Q12 27 2 12ZM15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12")
    icon("fly flying plane udd udna", "M3 9L5 7L13 9L18 4Q22 2 20 6L15 11L17 19L15 21L11 14L7 17L6 20L4 16L2 14L6 14L9 12Z")
    icon("magic dream dreams sapna sapne ख़्वाब सपना", "M10 4Q11 12 18 13Q11 14 10 22Q9 14 2 13Q9 12 10 4ZM18 2V8M15 5H21")
    icon("energy electric lightning bijli", "M14 2L4 14H11L10 22L20 10H13Z")
    icon("king queen crown raja rani", "M3 7L8 12L12 4L16 12L21 7L19 17H5ZM6 21H18")
    icon("diamond diamonds ice gold", "M2 9L7 4H17L22 9L12 21ZM2 9H22M12 4L8 9L12 21L16 9Z")
    icon("flower flowers rose roses phool phul फूल", "M12 7C14 1 21 5 17 10C25 12 20 20 15 16C15 23 7 23 8 16C2 20 0 10 7 10C3 5 10 1 12 7ZM10 12A2 2 0 1 0 14 12A2 2 0 1 0 10 12")
    icon("city street streets road gali shehar", "M12 22Q4 14 4 10A8 8 0 0 1 20 10Q20 14 12 22ZM15 10A3 3 0 1 1 9 10A3 3 0 1 1 15 10")
    icon("drink drinks wine whiskey daaru sharaab", "M7 3H17C22 18 2 18 7 3ZM7 8H17M12 14V21M8 21H16")
    icon("gift", "M3 8H21V12H3ZM5 12V21H19V12M12 21V8C3 8 7 0 10 4L12 8L14 4C17 0 21 8 12 8")
    icon("photo picture camera", "M3 7H8L10 4H15L17 7H21V20H3ZM16 13A4 4 0 1 1 8 13A4 4 0 1 1 16 13")
    icon("smile smiling happy hasi muskaan", "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3M8 14Q12 19 16 14M9 9V10M15 9V10")
    icon("dead death die maut", "M7 21V17C0 14 2 3 12 3C22 3 24 14 17 17V21ZM9 11V13M15 11V13M12 18V21")
    icon("ghost ghosts", "M4 21V10C4 0 20 0 20 10V21L16 18L12 21L8 18ZM9 10V11M15 10V11")
    icon("rocket moonwalk", "M8 14Q9 4 21 3Q20 15 10 16ZM9 9L6 9L3 13L8 14M15 15V18L11 21L10 16M6 17L3 20M16 8L15 9")
    icon("key", "M13 11C8 4 21 -1 21 8Q21 15 14 13L6 21H3V17L5 16L7 17ZM17 7V8")
    icon("lock locked", "M5 10H19V21H5ZM8 10V7C8 1 16 1 16 7V10M12 14V17")
    icon("letter mail", "M3 5H21V19H3ZM3 6L12 13L21 6")
    icon("text message baat baatein", "M4 21L5 16C-1 7 10 -1 18 5C25 10 20 23 9 20Z")
    icon("world duniya jahan दुनिया", "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3M12 3Q4 12 12 21Q20 12 12 3M3 12H21")
    icon("ocean sea wave waves samundar dariya लहरें", "M2 7Q4 4 8 6T15 6T22 6M2 13Q4 10 8 12T15 12T22 12M2 19Q4 16 8 18T15 18T22 18")
    icon("snow cold", "M12 2V22M3 7L21 17M3 17L21 7M9 4L12 7L15 4M9 20L12 17L15 20M4 11L7 9L6 6M18 18L17 15L20 13")
    icon("wind hawa हवा", "M3 8H13C18 8 17 1 13 4M2 12H19Q24 11 20 8M5 16H13C19 16 18 24 13 20")
    icon("umbrella chhatri छाता", "M2 12C3 1 21 1 22 12Q18 9 15 12Q12 9 9 12Q6 9 2 12ZM12 12V19Q10 23 8 19M12 2V4")
    icon("coffee chai", "M3 9H17V15Q17 20 12 20H8Q3 20 3 15ZM17 10C24 8 23 17 17 16M6 6V3M10 6V3M14 6V3")
    icon("bed sleep sleeping neend नींद", "M3 6V20M3 16H21V20M3 11H9V16M9 9H17Q21 9 21 13V16")
    icon("walk walking run running chal chalna", "M5 13Q1 3 7 3Q11 3 9 13ZM6 17H9V19H6ZM15 15Q13 5 17 5Q23 5 19 15ZM15 19H18V21H15Z")
    icon("mic", "M9 6C9 1 15 1 15 6V11C15 15 9 15 9 11ZM5 11C5 20 19 20 19 11M12 18V22")
    icon("headphones", "M3 17V13C3 1 21 1 21 13V17M3 13H8V20H5Q3 20 3 17M21 13H16V20H19Q21 20 21 17")
    icon("sky clouds cloud aasmaan asmaan baadal आसमान", "M6 18C1 18 0 11 5 10C6 1 19 2 18 11C23 10 24 18 18 18Z")
    icon("mountain mountains pahad", "M2 20L10 4L15 13L18 9L22 20ZM7 11L10 13L13 10")
    icon("forest trees", "M9 3L2 16H16ZM9 16V21M14 8L17 3L22 15H19M17 18V21")
    icon("bird birds chidiya", "M3 20C12 18 9 1 18 5L22 8L18 9Q17 21 3 20ZM6 17L3 11L11 12")
    icon("baby", "M4 10C4 1 20 1 20 10C23 10 23 15 20 15C17 23 7 23 4 15C1 15 1 10 4 10ZM9 11V12M15 11V12M10 16Q12 18 14 16M12 4Q8 9 14 7")
    icon("hand hands haath", "M4 11Q6 9 8 13V5Q10 2 11 5V10V3Q14 1 14 4V10V5Q17 3 17 6V11V8Q20 6 20 9V14C19 24 10 23 7 17Z")
    icon("mind brain", "M12 5C9 1 5 4 6 7Q1 9 4 13C2 17 8 23 12 19C16 23 22 17 20 13Q23 9 18 7C19 4 15 1 12 5V19M8 9L6 7M16 9L18 7M9 14L7 16M15 14L17 16")
    icon("forever always hamesha हमेशा", "M12 12C-1 -5 -1 29 12 12C25 -5 25 29 12 12Z")
}

internal fun lyricIcon(text: String): Path? {
    val key = normalized(text)
    val hit = keywords[key] ?: if (key.length > 3 && key.endsWith('s')) keywords[key.dropLast(1)] else null
    return hit?.path
}
