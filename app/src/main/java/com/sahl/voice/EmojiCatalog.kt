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
