package social.hop.data.fake

/**
 * The demo network: a small, believable friend graph. Everything is keyed by a
 * short slug and is fully deterministic.
 */
internal object DemoData {

    class User(
        val slug: String,
        val displayName: String?,
        val bio: String,
    )

    class SeedPost(
        val key: String,
        val author: String,
        val minutesAgo: Int,
        val text: String,
        val replyTo: String? = null,
        val quote: String? = null,
    )

    class SeedRepost(val by: String, val post: String, val minutesAgo: Int)

    val users = listOf(
        User("maya", "Maya Okafor", "Urban planner. Trains, trees and the space between them."),
        User("theo", "Theo Lindqvist", "Writes compilers by day, bread by night."),
        User("fern", null, "Field recordings from wherever I happen to be."),
        User("priya", "Priya Raman", "Product designer. Collecting good door handles."),
        User("jonas", "Jonas Weber", "Cycling, espresso, distributed systems."),
        User("ines", "Inês Duarte", "Ceramicist in Lisbon. Kiln opens on Fridays."),
        User("kenji", "Kenji Sato", "Photographer. Mostly fog."),
        User("otter", null, "Mesh networks and community radio."),
        User("ama", "Ama Mensah", "Teacher. Building a lending library of zines."),
        User("lucas", "Lucas Moreau", "Climbing walls, and walls of text."),
        User("sofia", "Sofia Rossi", "Translator, Italian and English. Words in between."),
        User("noor", "Noor Haddad", "Astronomy outreach. Look up tonight."),
        User("elliot", "Elliot Park", "Turning a typewriter into a synthesizer."),
        User("dana", "Dana Kim", "Night-shift nurse. Serious about tea."),
        // Outside the graph until an invite connects them.
        User("rowan", "Rowan Achebe", "Runs a pub node from a closet in Lagos."),
        User("mira", "Mira Novak", "Bookbinder. Slow internet enthusiast."),
    )

    /** profile: links on a few demo profiles (#106): url to title (empty shows the site's label). */
    val links: Map<String?, List<Pair<String, String>>> = mapOf(
        "maya" to listOf(
            "https://letterboxd.com/mayao" to "",
            "https://www.instagram.com/maya.plans" to "",
            "https://mayaokafor.com" to "Portfolio",
        ),
        "theo" to listOf("https://github.com/theol" to "", "https://theo.substack.com" to "Bread notes"),
        "priya" to listOf("https://dribbble.com/priyar" to "", "https://www.behance.net/priyar" to "", "mailto:priya@example.com" to ""),
        "kenji" to listOf("https://www.instagram.com/kenji.fog" to "", "https://kenjisato.photo" to ""),
    )

    /** profile: demo birthdays, as days from today (friends only ever see each other's). */
    val birthdayOffsets = listOf("priya" to 0, "theo" to 1, "maya" to 23, "ines" to 140)

    /** profile: demo private profiles (#76). Fern is followed but not a friend, so her media shows locked. */
    val privateProfiles = setOf("fern")

    /** Who I follow right after joining the demo network. */
    val myFollows = listOf("maya", "theo", "fern", "priya", "jonas", "ines")

    /** Who follows me back right after joining. */
    val followMe = listOf("maya", "theo", "priya", "ines")

    /** 0.6: follow me without my following them back: friend requests waiting for me. */
    val wantMe = listOf("kenji")

    val outsiders = listOf("rowan", "mira")

    val follows: Map<String, List<String>> = mapOf(
        "maya" to listOf("theo", "fern", "kenji", "ama"),
        "theo" to listOf("maya", "jonas", "otter", "elliot"),
        "fern" to listOf("maya", "kenji", "noor"),
        "priya" to listOf("maya", "ines", "lucas", "sofia"),
        "jonas" to listOf("theo", "otter", "dana"),
        "ines" to listOf("priya", "sofia", "ama"),
        "kenji" to listOf("fern", "noor"),
        "otter" to listOf("jonas", "elliot"),
        "ama" to listOf("maya", "ines"),
        "lucas" to listOf("priya"),
        "sofia" to listOf("ines", "priya"),
        "noor" to listOf("fern", "kenji"),
        "elliot" to listOf("theo", "otter"),
        "dana" to listOf("jonas"),
        "rowan" to listOf("otter", "jonas"),
        "mira" to listOf("ines", "sofia"),
    )

    val posts = listOf(
        SeedPost("m1", "maya", 6, "The new tram line opened this morning and the street already sounds different. Fewer engines, more footsteps. You can hear people talking again."),
        SeedPost("t1", "theo", 14, "Rewrote the parser as a state machine. 40% faster, and for once I understand my own code."),
        SeedPost("t1r1", "jonas", 11, "State machines are underrated. Did you generate the tables or write them by hand?", replyTo = "t1"),
        SeedPost("t1r2", "theo", 9, "By hand. It's only 23 states, and writing them out is how I found two bugs in the grammar.", replyTo = "t1r1"),
        SeedPost("f1", "fern", 22, "Recorded rain on a tin roof in the hills for an hour. The best part is the moment it stops."),
        SeedPost("p1", "priya", 35, "A good settings screen is a list of promises. Every toggle says: this will keep working the way you left it."),
        SeedPost("i1", "ines", 48, "Kiln opened. Two cracked, eleven perfect, one strange glaze I will never be able to repeat. That one is the favourite."),
        SeedPost("j1", "jonas", 61, "Posts on Hop travel friend to friend. No server in the middle means no one to ask for permission, and no one to blame but your own phone battery."),
        SeedPost("j1r1", "maya", 55, "And your phone sleeping in a drawer means your friends' phones carry your posts for you. It's oddly communal.", replyTo = "j1"),
        SeedPost("j1r2", "priya", 52, "It changes how I think about posting. Less broadcasting, more passing notes along.", replyTo = "j1"),
        SeedPost("m2", "maya", 95, "Planning meeting tip: draw the map before anyone opens a laptop. It keeps the argument about the place, not the slides."),
        SeedPost("t2", "theo", 130, "Sourdough day 3. The starter has opinions now.", quote = null),
        SeedPost("k1", "kenji", 140, "Fog over the harbour at 6am. Everything one shade of grey, except one red buoy."),
        SeedPost("o1", "otter", 155, "Our community mesh node on the library roof has been up for 200 days. It survived two storms and a curious pigeon."),
        SeedPost("a1", "ama", 170, "The students made their first zine today. 12 pages, photocopied, stapled crooked. Perfect."),
        SeedPost("f2", "fern", 190, "Some places are only quiet for ten minutes a day. Worth finding them."),
        SeedPost("p2", "priya", 220, "Door handle of the week: brass, worn smooth exactly where every hand lands. Design is what's left after a thousand people use something.", ),
        SeedPost("p2r1", "ines", 210, "The same thing happens to glaze on mugs. The rim always tells you how much someone loved it.", replyTo = "p2"),
        SeedPost("s1", "sofia", 240, "There's no good English word for 'abbiocco', the drowsiness after a big lunch. I've stopped trying to translate it and just describe Sunday."),
        SeedPost("l1", "lucas", 260, "Finished the hardest route in the gym after six weeks. The secret was resting more, which nobody wants to hear."),
        SeedPost("n1", "noor", 280, "Jupiter rises around 9pm this week. Four moons visible with ordinary binoculars. Go outside."),
        SeedPost("e1", "elliot", 300, "The typewriter synth now has a working 'carriage return' that bends the pitch down an octave. I am unreasonably proud."),
        SeedPost("d1", "dana", 330, "Third night shift in a row. The hospital is so quiet at 4am that you can hear the vending machines hum in different keys."),
        SeedPost("j2", "jonas", 360, "Morning ride: 42 km, one flat tyre, one excellent espresso in a village with no name on the map."),
        SeedPost("i2", "ines", 400, "A customer asked if the bowls are dishwasher safe. They are, but I'll be sad.", ),
        SeedPost("m3", "maya", 450, "Quoting this because it's the whole argument for better streets.", quote = "d1"),
        SeedPost("t3", "theo", 520, "Reading old compiler papers from the 70s. They fit an optimiser in 4 KB and wrote it up in nine pages. Humbling."),
        SeedPost("f3", "fern", 600, "New recording: a ferry engine idling while gulls argue. Three minutes, no edits."),
        SeedPost("p3", "priya", 700, "Hot take: empty states are the most-read screens in most apps. Write them like you mean it."),
        SeedPost("p3r1", "theo", 690, "Error messages too. Mine used to say 'unexpected token'. Now they say which token and what I expected instead.", replyTo = "p3"),
        SeedPost("k2", "kenji", 760, "Developing film in the bathroom again. The cat supervises."),
        SeedPost("a2", "ama", 820, "Library update: 140 zines, 31 borrowers, zero late fees, because we don't believe in them."),
        SeedPost("o2", "otter", 900, "If your town has a community radio station, go visit. They always need someone who can solder."),
        SeedPost("j3", "jonas", 1000, "Hop sync after a week offline: phone came back, talked to Theo's laptop for four seconds, and the whole week was there. That's the demo."),
        SeedPost("m4", "maya", 1150, "Walked the old rail path with the council today. Half a kilometre of it is already a garden, nobody planned that."),
        SeedPost("s2", "sofia", 1300, "Translating a cookbook. The hardest word so far is 'quanto basta': as much as is enough. Trust the cook."),
        SeedPost("i3", "ines", 1450, "Teaching a wheel class on Saturday. Six spots, one left. Clay under the fingernails included."),
        SeedPost("n2", "noor", 1600, "Clear skies tonight and a thin moon. If you've never seen the Milky Way, drive 40 minutes away from any city and wait for your eyes to adjust."),
        SeedPost("t4", "theo", 1800, "Bread came out flat. Parser came out fast. You can't win everything."),
        SeedPost("f4", "fern", 2000, "Morning chorus at 5:12. Blackbird first, then everyone."),
        SeedPost("p4", "priya", 2300, "Sketching a calmer notification design: one dot, no numbers, no red. If it matters, you'll look."),
        SeedPost("e2", "elliot", 2600, "Typewriter synth demo is up for friends. Ask me for the file, it hops over to you."),
        SeedPost("d2", "dana", 2900, "Tea ranking for night shifts: genmaicha, then hojicha, then whatever is left in the staff room."),
        SeedPost("j4", "jonas", 3200, "Reminder that 'the cloud' is a building with a power bill. Your phone is a building too, a very small one."),
        SeedPost("m5", "maya", 3600, "Counted 34 bicycles parked outside the new library at 10am. Last year it was five."),
        // links: a video, a page and mentions, to show link cards and display-name mentions. {@slug} becomes that person's handle.
        SeedPost("n3", "noor", 18, "The first video ever uploaded to YouTube is 19 seconds long and still one of the best. https://youtu.be/jNQXAC9IVRw"),
        SeedPost("o3", "otter", 40, "Good primer on how mesh networks route around damage (and pigeons): https://en.wikipedia.org/wiki/Mesh_networking"),
        SeedPost("t5", "theo", 3700, "{@maya} the tram timings you asked for are in. Thanks {@jonas} for the scraper."),
    )

    val reposts = listOf(
        SeedRepost("maya", "n1", 120),
        SeedRepost("priya", "s1", 200),
        SeedRepost("jonas", "o1", 150),
        SeedRepost("ines", "a1", 165),
    )

    /** Notes that arrive by DM after joining. Pair: from slug to texts (true = from me). */
    val conversations: List<Pair<String, List<Pair<Boolean, String>>>> = listOf(
        "maya" to listOf(
            false to "Welcome to Hop! I'm glad the invite worked.",
            true to "Thanks for sending it. Still figuring out how this works.",
            false to "Post something. Your phone hands it to mine, mine hands it to my friends. That's the whole thing.",
        ),
        "jonas" to listOf(
            false to "Ride on Sunday? Leaving the bakery at 8.",
        ),
        "fern" to listOf(
            false to "I'll send you the rain recording. It's small, it'll hop over tonight.",
        ),
    )

    /** Photos on seed posts: scene, width, height. */
    val postImages: Map<String, List<Triple<FakeImages.Scene, Int, Int>>> = mapOf(
        "k1" to listOf(Triple(FakeImages.Scene.Fog, 1200, 800)),
        "f1" to listOf(Triple(FakeImages.Scene.Rain, 960, 1200), Triple(FakeImages.Scene.Fog, 960, 1200)),
        "i1" to listOf(Triple(FakeImages.Scene.Kiln, 1200, 900), Triple(FakeImages.Scene.Bowls, 900, 900), Triple(FakeImages.Scene.Kiln, 900, 1200)),
        "t2" to listOf(Triple(FakeImages.Scene.Bread, 1200, 900)),
        "n1" to listOf(Triple(FakeImages.Scene.Sky, 1200, 800)),
        "j2" to listOf(
            Triple(FakeImages.Scene.Path, 1200, 900),
            Triple(FakeImages.Scene.Harbour, 1200, 900),
            Triple(FakeImages.Scene.Bread, 1200, 900),
            Triple(FakeImages.Scene.Sky, 1200, 900),
        ),
    )

    class SeedGroup(
        val key: String,
        val name: String,
        val admin: String,
        val members: List<String>,
        /** (author slug or "me", text, minutes ago). */
        val lines: List<Triple<String, String, Int>>,
    )

    val groups = listOf(
        SeedGroup(
            "ride", "Sunday ride", "jonas", listOf("jonas", "theo", "maya"),
            listOf(
                Triple("jonas", "Bakery at 8, then the river road.", 180),
                Triple("theo", "I'll bring the spare tube this time.", 170),
                Triple("maya", "Can we stop at the new tram depot? I want a photo.", 95),
                Triple("jonas", "Only if there's coffee there.", 90),
            ),
        ),
        SeedGroup(
            "kiln", "Kiln Fridays", "ines", listOf("ines", "priya", "sofia"),
            listOf(
                Triple("ines", "Kiln opens at 6. Bring a bowl if you want one glazed.", 600),
                Triple("priya", "Bringing two. One is a door handle prototype, don't ask.", 560),
            ),
        ),
    )
}
