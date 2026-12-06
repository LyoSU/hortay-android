package dev.lyo.hortay.data.topics

/**
 * A broad subject a whole CHANNEL is about, from our own fixed list — used to sort the
 * Channels tab, never to filter or rank the feed. [id] is persisted (the topic store and the
 * reader's manual choices), so ids are stable: rename a label, never an id. [symbol] is a
 * Material Symbols name resolved by `ui.icons.Symbol`.
 *
 * [Other] is the honest "not sure" bucket: the classifier abstains into it rather than force
 * a topic (precision over recall).
 */
enum class ChannelTopic(val id: String, val symbol: String) {
    News("news", "newspaper"),
    War("war", "shield"),
    Politics("politics", "account_balance"),
    Economy("economy", "payments"),
    Crypto("crypto", "currency_bitcoin"),
    Business("business", "rocket_launch"),
    Jobs("jobs", "work"),
    Tech("tech", "memory"),
    Science("science", "science"),
    Health("health", "favorite"),
    Sport("sport", "sports_soccer"),
    Games("games", "sports_esports"),
    Culture("culture", "theater_comedy"),
    Humor("humor", "sentiment_very_satisfied"),
    Food("food", "restaurant"),
    Travel("travel", "flight"),
    Lifestyle("lifestyle", "spa"),
    Auto("auto", "directions_car"),
    Deals("deals", "shopping_bag"),
    Local("local", "location_city"),
    Other("other", "category"),
    ;

    companion object {
        private val byId = entries.associateBy { it.id }

        /** The topic with this persisted [id]; null for an id this build doesn't know. */
        fun fromId(id: String): ChannelTopic? = byId[id]
    }
}
