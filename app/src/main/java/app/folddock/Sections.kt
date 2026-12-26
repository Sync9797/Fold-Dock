package app.folddock

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.MediaStore
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import org.json.JSONArray
import org.json.JSONObject

/** One drawer section. The id never changes, so renaming keeps its apps. */
class Section(val id: String, var name: String, var on: Boolean = true, var icon: String? = null)

object Sections {
    /** id, name, then words that point to it. Whole words match names and package names; phrases match names. */
    private val built = listOf(
        S("talk", "Communication", "phone dialer dial call calls contacts contact messages messaging message sms mms mail email gmail outlook k9 " +
            "thunderbird protonmail whatsapp telegram signal messenger orca skype viber wechat kakaotalk line threema zoom meet webex duo facetime voip " +
            "textnow voicemail chat hangouts beeper truecaller element conversations textra spark"),
        S("social", "Social", "facebook katana instagram snapchat tiktok musically twitter threads barcelona reddit discord pinterest tumblr mastodon " +
            "bluesky linkedin bereal tinder bumble hinge grindr clubhouse nextdoor quora lemmy vsco weibo boost relay social dating meetup"),
        S("web", "Internet", "google browser chrome firefox fenix opera edge brave duckduckgo vivaldi sbrowser internet tor kiwi web quicksearchbox bing " +
            "arc mullvad vpn nordvpn expressvpn protonvpn surfshark 1dot1dot1dot1 speedtest ookla wifi perplexity"),
        S("ai", "AI assistants", "chatgpt openai claude anthropic gemini bard copilot perplexity grok character assistant bixby deepseek mistral poe pi ai llm"),
        S("work", "Work", "docs sheets slides word excel powerpoint office onenote notion evernote slack teams trello asana jira confluence todoist calendar " +
            "keep notes note tasks drive dropbox onedrive box acrobat adobe pdf scanner camscanner monday clickup airtable workday okta authenticator " +
            "obsidian docusign miro figma github gitlab todo reminder reminders planner office365 hub"),
        S("money", "Finance", "bank banking pay wallet paypal venmo cashapp cash zelle chase wellsfargo citi capitalone amex americanexpress discover " +
            "robinhood coinbase binance crypto fidelity schwab vanguard mint ynab revolut wise monzo stripe finance budget credit karma invest stocks " +
            "trading tax turbotax payroll insurance geico progressive statefarm sofi chime klarna affirm afterpay loan mortgage"),
        S("shop", "Shopping", "amazon ebay etsy walmart target shop shopping store bestbuy costco aliexpress temu shein wish ikea homedepot lowes wayfair " +
            "offerup mercari poshmark craigslist sephora nike adidas zara groupon coupon rakuten honey kroger publix aldi samsclub vending galaxystore"),
        S("food", "Food & drink", "food doordash ubereats grubhub instacart starbucks mcdonalds dominos chipotle tacobell chickfila wendys burgerking subway " +
            "yelp opentable recipe recipes cooking restaurant pizza coffee deliveroo seamless postmates toast dunkin panera sonic resy untappd vivino"),
        S("travel", "Travel & maps", "maps waze uber lyft airbnb booking expedia hotels hotel flight flights airline airlines delta united southwest " +
            "tripadvisor kayak hopper transit citymapper moovit earth navigation trip travel parking parkmobile spothero gasbuddy tesla fordpass " +
            "marriott hilton vrbo turo amtrak train bus auto car chargepoint compass"),
        S("music", "Music & audio", "music spotify soundcloud pandora tidal deezer audible podcast podcasts pocketcasts shazam radio tunein iheart " +
            "bandcamp ytmusic poweramp audiobook audiobooks libby soundcore bose sonos headphones buds equalizer recorder wearable castbox lyrics"),
        S("video", "Video & TV", "youtube netflix hulu disney disneyplus max hbo hbomax primevideo plex twitch peacock paramount crunchyroll vlc mxplayer " +
            "video videos movie movies tv roku tubi pluto kodi jellyfin vimeo appletv fubo sling espn imdb letterboxd stremio emby chromecast fandango"),
        S("photo", "Photos & camera", "camera photos photo gallery lightroom photoshop snapseed picsart canva capcut editor lens gcam expert raw " +
            "facetune remini collage inshot kinemaster wallpaper wallpapers screenshot draw sketch procreate"),
        S("games", "Games", "game games gaming minecraft roblox pokemon clash candy crush chess sudoku solitaire steam xbox playstation epicgames fortnite " +
            "genshin honkai callofduty pubg supercell zynga king wordle puzzle retroarch emulator dolphin ppsspp moonlight geforce geforcenow delta launcher64 " +
            "gamelauncher gamehub discordgames nintendo stadia"),
        S("health", "Health & fitness", "health fitness fitbit strava shealth myfitnesspal peloton nikerun workout gym calm headspace sleep meditation " +
            "step steps garmin whoop oura flo period pharmacy cvs walgreens goodrx mychart doctor medical teladoc weight diet yoga run running hevy strong"),
        S("news", "News & books", "news nytimes cnn bbc guardian washingtonpost wsj flipboard feedly kindle books book reader magazine medium substack " +
            "webtoon manga comics goodreads weather accuweather wattpad kobo pocket smartnews newsbreak apnews npr inoreader forecast radar"),
        S("learn", "Education", "duolingo khan khanacademy coursera udemy quizlet anki school classroom canvas blackboard learn learning language " +
            "photomath wolframalpha brilliant babbel memrise dictionary translate translator education university college kids remind"),
        S("home", "Smart home", "smartthings home homeassistant alexa amazonalexa echo ring nest hue philips wyze arlo tuya smartlife ecobee govee roborock roomba " +
            "irobot kasa tapo lifx eufy blink remote thermostat garage myq printer lg thinq matter"),
        S("tools", "Tools", "calculator clock files file manager myfiles settings setting tools utility utilities flashlight compass voice " +
            "terminal termux backup cleaner battery tasker shizuku nova launcher folddock widget kwgt klwp goodlock device care secure " +
            "password 1password bitwarden lastpass keepass dashlane keyboard gboard swiftkey safety find finder theme themes localsend kdeconnect sim " +
            "tmobile verizon att activator qr barcode measure level developer adb root magisk"),
    )
    private class S(val id: String, val name: String, words: String) { val words = words.split(' ').toSet() }

    private val old = mapOf("Communication" to "talk", "Internet" to "web", "Media" to "video", "Games" to "games", "Travel" to "travel",
        "Shopping & money" to "shop", "Tools" to "tools")

    fun list(c: Context): MutableList<Section> {
        val out = mutableListOf<Section>()
        runCatching {
            val a = JSONArray(Prefs.of(c).getString("sections", "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let { out += Section(it.getString("id"), it.getString("n"), it.optBoolean("on", true), it.optString("ic").ifEmpty { null }) }
        }
        built.forEach { b -> if (out.none { it.id == b.id }) out += Section(b.id, b.name) }
        return out
    }

    fun save(c: Context, l: List<Section>) = Prefs.of(c).edit().putString("sections",
        JSONArray(l.map { JSONObject().put("id", it.id).put("n", it.name).put("on", it.on).putOpt("ic", it.icon) }).toString()).apply()

    /** Every icon a section can have. The names are saved, so they must never change. */
    val icons = linkedMapOf(
        "talk" to R.drawable.sec_talk, "social" to R.drawable.sec_social, "web" to R.drawable.sec_web, "ai" to R.drawable.sec_ai,
        "work" to R.drawable.sec_work, "money" to R.drawable.sec_money, "shop" to R.drawable.sec_shop, "food" to R.drawable.sec_food,
        "travel" to R.drawable.sec_travel, "music" to R.drawable.sec_music, "video" to R.drawable.sec_video, "photo" to R.drawable.sec_photo,
        "games" to R.drawable.sec_games, "health" to R.drawable.sec_health, "news" to R.drawable.sec_news, "learn" to R.drawable.sec_learn,
        "home" to R.drawable.sec_home, "tools" to R.drawable.sec_tools, "star" to R.drawable.sec_star, "bell" to R.drawable.pick_bell,
        "person" to R.drawable.pick_person, "clock" to R.drawable.pick_clock, "bolt" to R.drawable.pick_bolt, "moon" to R.drawable.pick_moon,
        "sun" to R.drawable.pick_sun, "cloud" to R.drawable.pick_cloud, "leaf" to R.drawable.pick_leaf, "paw" to R.drawable.pick_paw,
        "car" to R.drawable.pick_car, "coffee" to R.drawable.pick_coffee, "gift" to R.drawable.pick_gift, "flag" to R.drawable.pick_flag,
        "bookmark" to R.drawable.pick_bookmark, "key" to R.drawable.pick_key, "lock" to R.drawable.pick_lock, "code" to R.drawable.pick_code)

    /** The icon a section shows: the chosen one, else the one it came with, else a star. No section means all apps. */
    fun icon(s: Section?) = if (s == null) R.drawable.sec_all else icons[iconName(s)] ?: R.drawable.sec_star
    fun iconName(s: Section) = s.icon?.takeIf { it in icons } ?: s.id.takeIf { isBuilt(it) } ?: "star"

    fun isBuilt(id: String) = built.any { it.id == id }

    /** The section an app shows in. Apps whose section is off or gone fall back to Tools. */
    fun of(c: Context, a: AppInfo, on: Set<String>): String {
        val mine = Prefs.of(c).getString("cat_${a.key}", null)?.let { old[it] ?: it }
        return listOfNotNull(mine, a.category, "tools").firstOrNull { it in on } ?: on.firstOrNull() ?: "tools"
    }

    /** Also takes the app out of a folder that is in another section, or it wouldn't show in this one. */
    fun move(c: Context, key: String, id: String) {
        Prefs.of(c).edit().putString("cat_$key", id).apply()
        val all = DrawerFolders.list(c)
        all.firstOrNull { key in it.apps && it.section != id }?.let { it.apps -= key; DrawerFolders.save(c, all) }
    }

    /** Scores every section for an app and takes the best. Runs on the phone, with nothing sent anywhere. */
    class Sorter(private val c: Context) {
        private val able = HashMap<String, MutableSet<String>>()
        private val taught = ArrayList<Pair<Set<String>, String>>()

        private val dull = setOf("com", "org", "net", "android", "app", "apps", "google", "samsung", "sec", "mobile", "client", "the", "and", "for", "my",
            "main", "co", "uk", "us", "io", "de", "inc", "free", "pro", "lite", "plus", "activity", "ui", "release", "prod", "production", "shared")
        private fun words(s: String) = s.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").lowercase().split(Regex("[^a-z0-9]+"))
            .filter { it.length > 1 && it !in dull }.toSet()
        private fun maker(pkg: String) = words(pkg.split('.').drop(1).take(1).joinToString("."))

        init {
            fun can(id: String, i: Intent) = runCatching {
                c.packageManager.queryIntentActivities(i, 0).forEach { able.getOrPut(it.activityInfo.packageName) { HashSet() } += id }
            }
            can("talk", Intent(Intent.ACTION_DIAL))
            can("talk", Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")))
            can("talk", Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")))
            can("photo", Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            can("web", Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE))
            val ids = list(c).map { it.id }.toSet()
            // Every app the user moved by hand is an example to learn from.
            Prefs.of(c).all.forEach { (k, v) ->
                if (k.startsWith("cat_") && v is String) {
                    val pkg = k.removePrefix("cat_").substringBefore('/')
                    val to = old[v] ?: v
                    if (to in ids) taught += maker(pkg) to to
                }
            }
        }

        fun sort(info: ApplicationInfo, title: String): String {
            // "Pokémon" should match "pokemon".
            val label = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            val name = words(label); val joined = label.lowercase().filter { it.isLetterOrDigit() }
            val pkg = words(info.packageName)
            val score = HashMap<String, Float>()
            fun add(id: String, v: Float) { score[id] = (score[id] ?: 0f) + v }
            built.forEach { s ->
                if (joined in s.words) add(s.id, 7f)
                name.forEach { if (it in s.words) add(s.id, 4f) }
                pkg.forEach { if (it in s.words) add(s.id, 3f) }
            }
            when (info.category) {
                ApplicationInfo.CATEGORY_GAME -> add("games", 12f)
                ApplicationInfo.CATEGORY_SOCIAL -> { add("social", 2.5f); add("talk", 2f) }
                ApplicationInfo.CATEGORY_AUDIO -> add("music", 4f)
                ApplicationInfo.CATEGORY_VIDEO -> add("video", 4f)
                ApplicationInfo.CATEGORY_IMAGE -> add("photo", 4f)
                ApplicationInfo.CATEGORY_NEWS -> add("news", 4f)
                ApplicationInfo.CATEGORY_MAPS -> add("travel", 4f)
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> { add("work", 2f); add("tools", 1.5f) }
            }
            able[info.packageName]?.forEach { add(it, 3.5f) }
            val by = maker(info.packageName)
            if (by.isNotEmpty()) taught.filter { it.first == by }.forEach { add(it.second, 2f) }
            return score.maxByOrNull { it.value }?.key ?: "tools"
        }
    }
}

/** Icons to choose from, [rows] high and scrolling sideways, or six to a row when [rows] is 0. Tells [onPick] the name of the one tapped. */
fun sectionIcons(c: Context, now: String, rows: Int, onPick: (String) -> Unit): ViewGroup {
    val pal = Palette(c); val d = c.resources.displayMetrics.density
    val across = if (rows == 0) 6 else (Sections.icons.size + rows - 1) / rows
    val grid = GridLayout(c).apply { columnCount = across }
    var chosen = now
    fun paint() = Sections.icons.keys.forEachIndexed { i, k ->
        (grid.getChildAt(i) as ImageView).apply {
            isSelected = k == chosen
            background = rounded(if (isSelected) pal.accent else 0, 14 * d); setColorFilter(if (isSelected) pal.surface else pal.text)
        }
    }
    Sections.icons.forEach { (k, r) ->
        grid.addView(ImageView(c).apply {
            setImageResource(r); contentDescription = "$k icon"; val p = (11 * d).toInt(); setPadding(p, p, p, p)
            setOnClickListener { chosen = k; paint(); onPick(k) }
        }, ViewGroup.LayoutParams((48 * d).toInt(), (48 * d).toInt()))
    }
    paint()
    return if (rows == 0) FrameLayout(c).apply { addView(grid, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER_HORIZONTAL)) }
        else HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(grid) }
}
