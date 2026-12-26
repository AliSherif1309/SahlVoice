package com.sahl.voice

internal enum class EmojiCategory(val labelRes: Int) {
    RECENT(R.string.emoji_cat_recent),
    SMILEYS(R.string.emoji_cat_smileys),
    GESTURES(R.string.emoji_cat_gestures),
    HEARTS(R.string.emoji_cat_hearts),
    WORK(R.string.emoji_cat_work),
    SYMBOLS(R.string.emoji_cat_symbols)
}

internal object EmojiCatalog {
    private val smileys = listOf(
        "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂",
        "🙂", "🙃", "🫠", "😉", "😊", "😇", "🥰", "😍",
        "🤩", "😘", "😗", "😚", "😋", "😛", "😜", "🤪",
        "😝", "🤑", "🤗", "🤭", "🫢", "🤫", "🤔", "🫡",
        "🤐", "🤨", "😐", "😑", "😶", "😏", "😒", "🙄",
        "😬", "😌", "😔", "😪", "😴", "😷", "🤒", "🤕",
        "🤢", "🥵", "🥶", "🥴", "😵", "🤯", "🤠", "🥳",
        "🥸", "😎", "🤓", "🧐", "😕", "😟", "🙁", "😮",
        "😲", "😳", "🥺", "😢", "😭", "😱", "😖", "😞"
    )

    private val gestures = listOf(
        "👍", "👎", "👌", "🤌", "🤏", "✌️", "🤞", "🫰",
        "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️",
        "👋", "🤚", "🖐️", "✋", "🖖", "👏", "🙌", "🫶",
        "👐", "🤲", "🤝", "🙏", "✍️", "💪", "🦾", "👀",
        "👁️", "🧠", "🗣️", "👤", "👥", "🙋", "🤷", "🤦",
        "🧑‍💻", "👨‍💼", "👩‍💼", "🧑‍🔧", "👨‍⚕️", "👩‍⚕️", "🚶", "🏃"
    )

    private val hearts = listOf(
        "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍",
        "🤎", "💔", "❤️‍🔥", "❣️", "💕", "💞", "💓", "💗",
        "💖", "💘", "💝", "💟", "✨", "🌟", "⭐", "🔥",
        "💥", "💫", "💯", "🎉", "🎊", "🎁", "🌹", "💐",
        "🌺", "🌸", "☀️", "🌙", "🌈", "🕊️", "🧿", "🫶"
    )

    private val work = listOf(
        "💼", "📁", "📂", "📄", "📃", "📋", "📌", "📍",
        "📎", "✏️", "✒️", "🖊️", "📝", "📅", "📆", "🗓️",
        "📊", "📈", "📉", "💻", "🖥️", "⌨️", "🖱️", "📱",
        "☎️", "📧", "📨", "📩", "📤", "📥", "🔒", "🔓",
        "🔑", "🔧", "🔨", "⚙️", "🧪", "🧫", "🔬", "🩺",
        "💊", "🏥", "⏱️", "⏰", "⏳", "🚀", "💡", "🛠️"
    )

    private val symbols = listOf(
        "✅", "☑️", "✔️", "❌", "❎", "➕", "➖", "✖️",
        "➗", "⚠️", "🚫", "❗", "❓", "❕", "❔", "‼️",
        "⁉️", "🔄", "🔁", "▶️", "⏸️", "⏹️", "⏭️", "⏮️",
        "🔔", "🔕", "🔇", "🔊", "🔗", "🏷️", "🚩", "🏁",
        "🇶🇦", "🇪🇬", "🇸🇦", "🇦🇪", "🇯🇴", "🇰🇼", "🇧🇭", "🇴🇲",
        "🇱🇧", "🇲🇦", "🇹🇳", "🇩🇿", "🇮🇶", "🇵🇸", "🇺🇸", "🇬🇧"
    )

    private val keywordIndex: Map<String, List<String>> = mapOf(
        "😂" to listOf("laugh", "lol", "funny", "ضحك", "مضحك", "ههه"),
        "🤣" to listOf("rofl", "laugh", "ضحك", "ميت"),
        "😊" to listOf("smile", "happy", "ابتسامة", "سعيد", "فرح"),
        "😍" to listOf("love", "heart", "حب", "اعجاب"),
        "🥰" to listOf("love", "cute", "حب", "لطيف"),
        "😢" to listOf("sad", "cry", "حزين", "بكاء"),
        "😭" to listOf("cry", "tears", "بكاء", "دموع"),
        "🤔" to listOf("think", "hmm", "تفكير", "سؤال"),
        "👍" to listOf("ok", "good", "yes", "like", "تمام", "موافق", "حلو", "لايك"),
        "👎" to listOf("bad", "no", "dislike", "لا", "سيء"),
        "🙏" to listOf("please", "thanks", "pray", "شكرا", "لو سمحت", "دعاء"),
        "🤲" to listOf("dua", "pray", "دعاء", "يارب", "آمين"),
        "🤝" to listOf("deal", "handshake", "اتفاق", "سلام"),
        "👏" to listOf("clap", "bravo", "تصفيق", "برافو", "ممتاز"),
        "💪" to listOf("strong", "power", "قوة", "عاش", "تمام"),
        "❤️" to listOf("heart", "love", "قلب", "حب"),
        "💚" to listOf("green", "heart", "اخضر", "قلب", "سهل"),
        "🔥" to listOf("fire", "lit", "hot", "نار", "حلو"),
        "✨" to listOf("sparkle", "star", "نجم", "رائع", "لامع"),
        "🎉" to listOf("party", "congrats", "مبروك", "احتفال"),
        "🌹" to listOf("rose", "flower", "ورد", "زهرة"),
        "☀️" to listOf("sun", "morning", "شمس", "صباح"),
        "🌙" to listOf("moon", "night", "ramadan", "قمر", "ليل", "رمضان"),
        "🕊️" to listOf("peace", "سلام", "حمامة"),
        "✅" to listOf("check", "done", "yes", "تم", "صح", "موافق"),
        "❌" to listOf("no", "wrong", "cancel", "خطأ", "الغاء", "لا"),
        "⚠️" to listOf("warning", "alert", "تحذير", "تنبيه"),
        "❓" to listOf("question", "سؤال", "استفهام"),
        "🚀" to listOf("rocket", "fast", "launch", "صاروخ", "سريع"),
        "💡" to listOf("idea", "light", "فكرة"),
        "📅" to listOf("date", "calendar", "موعد", "تاريخ"),
        "⏰" to listOf("time", "alarm", "وقت", "ساعة", "منبه"),
        "💼" to listOf("work", "business", "شغل", "عمل"),
        "📧" to listOf("email", "mail", "بريد", "ايميل"),
        "📱" to listOf("phone", "mobile", "موبايل", "تليفون", "هاتف"),
        "💻" to listOf("laptop", "computer", "لابتوب", "كمبيوتر"),
        "🇪🇬" to listOf("egypt", "مصر"),
        "🇸🇦" to listOf("saudi", "السعودية"),
        "🇦🇪" to listOf("uae", "الامارات"),
        "🇶🇦" to listOf("qatar", "قطر"),
        "🇵🇸" to listOf("palestine", "فلسطين")
    )

    val QUICK_FILTERS: List<Pair<String, String>> = listOf(
        "😂" to "laugh",
        "❤️" to "love",
        "👍" to "ok",
        "🤲" to "pray",
        "🔥" to "fire",
        "🎉" to "party",
        "💼" to "work",
        "🌙" to "night"
    )

    fun suggestForWord(rawWord: String): String? {
        val norm = ArabicNormalizer.normalizeKey(rawWord)
        if (norm.length < 2) return null
        for ((emoji, tags) in keywordIndex) {
            if (tags.any { ArabicNormalizer.normalizeKey(it) == norm }) {
                return emoji
            }
        }
        return null
    }

    fun search(query: String): List<String> {
        val q = ArabicNormalizer.normalizeKey(query)
        if (q.isEmpty()) return smileys.take(24)
        val matched = LinkedHashSet<String>()
        for ((emoji, tags) in keywordIndex) {
            if (tags.any { ArabicNormalizer.normalizeKey(it).contains(q) }) matched.add(emoji)
        }
        return matched.toList()
    }

    fun items(category: EmojiCategory, recent: List<String> = emptyList()): List<String> = when (category) {
        EmojiCategory.RECENT -> recent
        EmojiCategory.SMILEYS -> smileys
        EmojiCategory.GESTURES -> gestures
        EmojiCategory.HEARTS -> hearts
        EmojiCategory.WORK -> work
        EmojiCategory.SYMBOLS -> symbols
    }
}

internal object RecentEmojiStore {
    const val MAX_RECENT = 24
    const val SEPARATOR = "\u001F"

    fun encode(emojis: List<String>): String =
        emojis.filter { it.isNotBlank() }.distinct().take(MAX_RECENT).joinToString(SEPARATOR)

    fun decode(raw: String?): List<String> =
        if (raw.isNullOrBlank()) emptyList()
        else raw.split(SEPARATOR).filter { it.isNotBlank() }.distinct().take(MAX_RECENT)

    fun record(current: List<String>, emoji: String, maxSize: Int = MAX_RECENT): List<String> {
        val cleaned = emoji.trim()
        if (cleaned.isEmpty()) return current.take(maxSize)
        return (listOf(cleaned) + current.filterNot { it == cleaned }).take(maxSize)
    }
}
