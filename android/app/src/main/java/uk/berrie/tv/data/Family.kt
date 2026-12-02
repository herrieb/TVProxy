package uk.berrie.tv.data

/**
 * Family profiles (app/family.py; webOS app.js loadProfiles … blockedByTime): the plain logic, tested in
 * FamilyTest. Each person has their own lists and settings on the device; a kids profile sees only kids
 * content (the server filters), is left only with the parent PIN and can have a daily time limit.
 */
object Family {
    /** The ages a kids profile can have (family.py AGES). */
    val AGES = listOf(3, 6, 9, 12, 14, 16)
    /** Minutes of TV a day for a kids profile (0 = no limit), as on webOS. */
    val MINUTES = listOf(0, 30, 60, 90, 120, 180)
    /** More time today, given with the parent PIN. */
    val EXTRA_MINUTES = listOf(15, 30, 60)
    /** The app's languages (family.py LANGS) with their names. */
    val LANGS = listOf("en" to "English", "nl" to "Nederlands", "tr" to "Türkçe")
    /** The parent PIN pad's length (the server takes 4-8 digits; the TV apps set 4). */
    const val PIN_LENGTH = 4
    /** Seconds between two usage reports while a kids profile with a limit is open. */
    const val REPORT_EVERY_S = 60
    /** "5 more minutes" is said once when this little time is left. */
    const val WARN_LEFT_S = 300L

    /**
     * Settings kept per profile on the device (webOS PERSONAL), by their store names. Everything else
     * (server, token, quality, theme, notifications, …) belongs to the device.
     */
    val PERSONAL = setOf(
        "last_channel", "hidden_groups", "tv_start_live", "live_tab", "radio_tab", "vis_mode", "film_genre",
        "last_station", "series_seasons", "subtitle_prefs", "subtitle_lang", "equal_volume", "watch_time",
        // for the next groups (Today, Ask Berrie, languages): keep them per profile from the start
        "watch_hours", "recent", "ask_log", "told_episodes", "lang",
    )

    /** The store key of setting [name] for profile [profileId]: "p<id>.<name>" for a personal one of another profile. */
    fun key(name: String, profileId: Long): String = if (profileId > 0 && name in PERSONAL) "p$profileId.$name" else name

    /** The main profile (id 0) of [list], or one made of the account's [fallbackName]. */
    fun main(list: ProfileList?, fallbackName: String = ""): Profile =
        list?.items?.firstOrNull { it.main } ?: Profile(0, fallbackName.ifBlank { "Me" })

    /** The profile watching: [chosen] (null = the main profile) as the list knows it now. */
    fun current(chosen: Profile?, list: ProfileList?, fallbackName: String = ""): Profile =
        chosen?.let { c -> list?.items?.firstOrNull { it.id == c.id } ?: c } ?: main(list, fallbackName)

    /** The chosen profile again after a new list: null when it is the main one or was deleted (back to the main one). */
    fun refreshed(chosen: Profile?, list: ProfileList): Profile? =
        chosen?.takeIf { !it.main }?.let { c -> list.items.firstOrNull { it.id == c.id } }

    /** The language of the profile watching ("en" when none was chosen): for the UI text (G6). */
    fun lang(chosen: Profile?, list: ProfileList?, stored: String = ""): String {
        val l = current(chosen, list).lang
        return l.takeIf { v -> LANGS.any { it.first == v } } ?: stored.takeIf { v -> LANGS.any { it.first == v } } ?: "en"
    }

    /** "Who's watching?" at the start: when there is more than one profile and a kids profile is not watching. */
    fun askAtStart(chosen: Profile?, list: ProfileList): Boolean = list.items.size > 1 && chosen?.kid != true

    /** Leaving [chosen] for another profile needs the parent PIN: a kids profile, when a PIN is set. */
    fun pinToLeave(chosen: Profile?, pinSet: Boolean): Boolean = chosen?.kid == true && pinSet

    /** True when [p] has a daily time limit (only then the usage is reported). */
    fun limited(p: Profile?): Boolean = p != null && p.kid && p.minutesPerDay > 0

    /** Playing may not start: a kids profile whose time today is up. */
    fun blocked(p: Profile?, leftS: Long?): Boolean = p?.kid == true && leftS != null && leftS <= 0

    enum class Usage { NONE, WARN, TIME_UP }

    /** What to do with a usage answer: [leftS] left today while [watching] ([warned]: "5 more minutes" was said). */
    fun usage(leftS: Long?, watching: Boolean, warned: Boolean): Usage = when {
        leftS == null || !watching -> Usage.NONE
        leftS <= 0 -> Usage.TIME_UP
        leftS <= WARN_LEFT_S && !warned -> Usage.WARN
        else -> Usage.NONE
    }

    /** The seconds to report now: a full period while something plays, else 0 (only asking). */
    fun reportSeconds(watching: Boolean): Int = if (watching) REPORT_EVERY_S else 0

    /** The body of a save: the main profile (id 0) only has a name and a language. */
    fun body(p: Profile?, name: String, kind: String, maxAge: Int, minutes: Int, lang: String, pin: String): ProfileBody =
        if (p?.main == true) ProfileBody(name.trim(), lang, pin)
        else ProfileBody(name.trim(), lang, pin, kind = kind, maxAge = if (kind == "kid") maxAge else 0,
            minutesPerDay = if (kind == "kid") minutes else 0)

    /** One line about a profile: "Noor (kids, 9+, 60 min a day)". */
    fun describe(p: Profile): String = p.name + if (p.kid)
        " (kids, ${p.maxAge ?: 0}+" + (if (p.minutesPerDay > 0) ", ${p.minutesPerDay} min a day" else "") + ")" else ""

    /** The Settings line under Profiles. */
    fun summary(list: ProfileList?): String {
        val others = list?.items?.filter { !it.main }.orEmpty()
        return (if (others.isEmpty()) Text.ONLY_YOU else others.joinToString(" · ") { describe(it) }) +
            if (list?.pinSet == true) Text.PIN_IS_SET else Text.NO_PIN_YET
    }

    /** The face of a profile in the picker: a teddy for kids, else the first letter. */
    fun face(p: Profile): String = if (p.kid) "🧸" else (p.name.firstOrNull()?.uppercase() ?: "?")

    /** The user-visible text of the family profiles, in one place (translated in G6). */
    object Text {
        const val WHO = "Who’s watching?"
        const val PROFILES = "Profiles"
        const val PROFILES_ABOUT = "Each person their own favourites, continue watching and subtitles. " +
            "A kids profile shows only kids channels and films for its age."
        const val ONLY_YOU = "Only you"
        const val PIN_IS_SET = " · parent PIN set"
        const val NO_PIN_YET = " · no parent PIN yet"
        const val ADD_KID = "+ Kids profile"
        const val ADD_PERSON = "+ Person"
        const val SET_PIN = "Set parent PIN"
        const val CHANGE_PIN = "Change parent PIN"
        const val NEW_KID = "New kids profile"
        const val NEW_PERSON = "New person"
        const val KID_ABOUT = "Kids channels, and films and series rated for this age or younger (ratings from TMDB)."
        const val PERSON_ABOUT = "A person with their own lists."
        const val NAME = "Name"
        const val LANGUAGE = "Language"
        const val AGE = "Age"
        const val TV_A_DAY = "TV a day"
        const val NO_LIMIT = "No limit"
        const val SAVE = "Save"
        const val DELETE = "Delete"
        const val CANCEL = "Cancel"
        const val OK = "OK"
        const val NAME_NEEDED = "A name is needed"
        const val PARENT_PIN = "Parent PIN"
        const val THE_PARENT_PIN = "The parent PIN"
        const val CHANGES_NEED_PIN = "Parent PIN · changes to the profiles"
        const val CURRENT_PIN = "Parent PIN · the current one"
        const val NEW_PIN = "Parent PIN · the new one (4 digits)"
        const val NEW_PIN_AGAIN = "Parent PIN · the new one once more"
        const val NOT_THE_SAME = "Not the same PIN"
        const val PIN_SET_DONE = "Parent PIN set"
        const val TIME_UP = "Time’s up for today"
        const val MORE_TIME = "More time (parent)"
        const val MORE_TIME_TITLE = "More time today"
        const val FIVE_MINUTES = "5 more minutes of TV today"
        const val SWITCH = "Switch profile"
        const val SET_PIN_HINT = ": set a parent PIN, so the kids profile can only be left with it"
        fun leave(name: String) = "Leave $name’s profile · the parent PIN"
        fun delete(name: String) = "Delete $name · the parent PIN"
        fun watchingAs(name: String) = "Watching as $name"
        fun saved(name: String) = "Saved $name"
        fun added(name: String) = "Added $name"
        fun deleted(name: String) = "Deleted $name"
        fun minutes(m: Int) = if (m > 0) "$m min" else NO_LIMIT
        fun age(a: Int) = "$a+"
        fun timeUpText(name: String, minutes: Int) =
            "$name has had " + (if (minutes > 0) "$minutes minutes of" else "enough") + " TV today. Tomorrow there is more."
        fun extra(m: Int) = "+$m min"
        fun extraGiven(m: Int) = "$m more minutes today"
    }
}

/** A family dialog the app shows (one at a time, by [uk.berrie.tv.ui.common.FamilyDialogs]). */
sealed interface FamilyAsk {
    /** "Who's watching?" */
    data object Who : FamilyAsk
    /** Edit profile [p], or add one of [kind] (adult | kid) when [p] is null. */
    data class Edit(val p: Profile?, val kind: String = "adult") : FamilyAsk
    /** Set or change the parent PIN. */
    data object ParentPin : FamilyAsk
}
