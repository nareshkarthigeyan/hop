package social.hop.data

/**
 * chat: the emoji the reaction picker offers, by category, each with a name and a few
 * search words. A curated list (a few hundred) rather than a bundled emoji library: it keeps
 * the APK small, sticks to emoji every supported Android version draws, and the
 * names stay searchable offline. Pure Kotlin, so the search is unit tested.
 */
object EmojiCatalog {
    data class Emoji(val glyph: String, val name: String, val words: String) {
        /** All words, lower case, for matching. */
        val haystack: String = "$name $words".lowercase()
    }

    data class Category(val key: String, val title: String, val emoji: List<Emoji>)

    val categories: List<Category> by lazy {
        listOf(
            Category("smileys", "Smileys", parse(SMILEYS)),
            Category("people", "People", parse(PEOPLE)),
            Category("animals", "Animals & nature", parse(NATURE)),
            Category("food", "Food & drink", parse(FOOD)),
            Category("activity", "Activities", parse(ACTIVITY)),
            Category("travel", "Travel & places", parse(TRAVEL)),
            Category("objects", "Objects", parse(OBJECTS)),
            Category("symbols", "Symbols", parse(SYMBOLS)),
        )
    }

    val all: List<Emoji> by lazy { categories.flatMap { it.emoji } }

    private val byGlyph: Map<String, Emoji> by lazy { all.associateBy { it.glyph } }

    fun named(glyph: String): Emoji? = byGlyph[glyph]

    /**
     * Emoji whose name or words match every term of [query] (word prefixes, any order),
     * best first: a name that starts with the query, then a name word, then a search word.
     */
    fun search(query: String): List<Emoji> {
        val terms = query.lowercase().split(' ', ',').map { it.trim() }.filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        fun wordStarts(hay: String, t: String) = hay.startsWith(t) || hay.contains(" $t") || hay.contains("-$t")
        return all
            .filter { e -> terms.all { t -> wordStarts(e.haystack, t) } }
            .sortedBy { e ->
                val name = e.name.lowercase()
                when {
                    name.startsWith(terms[0]) -> 0
                    wordStarts(name, terms[0]) -> 1
                    else -> 2
                }
            }
    }

    /** "😀 grinning face | happy smile" per line. */
    private fun parse(block: String): List<Emoji> = block.lines().mapNotNull { line ->
        val l = line.trim()
        if (l.isEmpty()) return@mapNotNull null
        val space = l.indexOf(' ')
        if (space <= 0) return@mapNotNull null
        val glyph = l.substring(0, space)
        val rest = l.substring(space + 1)
        val (name, words) = rest.split('|', limit = 2).let { it[0].trim() to it.getOrElse(1) { "" }.trim() }
        Emoji(glyph, name, words)
    }

    private const val SMILEYS = """
😀 grinning face | happy smile
😃 grinning face with big eyes | happy smile joy
😄 grinning face with smiling eyes | happy smile laugh
😁 beaming face | grin happy teeth
😆 grinning squinting face | laugh happy
😅 grinning face with sweat | relief nervous laugh
🤣 rolling on the floor laughing | rofl lol laugh
😂 face with tears of joy | lol laugh crying funny
🙂 slightly smiling face | smile ok
🙃 upside-down face | silly sarcasm
😉 winking face | wink flirt
😊 smiling face with smiling eyes | blush happy
😇 smiling face with halo | angel innocent
🥰 smiling face with hearts | love adore crush
😍 smiling face with heart-eyes | love crush
🤩 star-struck | wow amazing starry
😘 face blowing a kiss | kiss love
😗 kissing face | kiss
😚 kissing face with closed eyes | kiss
😙 kissing face with smiling eyes | kiss
😋 face savoring food | yum delicious tasty
😛 face with tongue | tongue playful
😜 winking face with tongue | crazy playful joke
🤪 zany face | crazy wild goofy
😝 squinting face with tongue | playful
🤑 money-mouth face | rich money
🤗 hugging face | hug thanks
🤭 face with hand over mouth | oops giggle
🤫 shushing face | quiet secret shh
🤔 thinking face | hmm think wonder
🤐 zipper-mouth face | secret quiet
🤨 face with raised eyebrow | suspicious skeptical
😐 neutral face | meh blank
😑 expressionless face | blank meh
😶 face without mouth | speechless silent
😏 smirking face | smirk smug
😒 unamused face | meh annoyed
🙄 face with rolling eyes | eyeroll whatever
😬 grimacing face | awkward yikes
🤥 lying face | liar pinocchio
😌 relieved face | calm relief
😔 pensive face | sad thoughtful
😪 sleepy face | tired
🤤 drooling face | drool want
😴 sleeping face | sleep zzz tired
😷 face with medical mask | sick mask ill
🤒 face with thermometer | sick ill fever
🤕 face with head-bandage | hurt injured
🤢 nauseated face | sick gross
🤮 face vomiting | sick gross puke
🤧 sneezing face | sick cold sneeze
🥵 hot face | hot heat sweat
🥶 cold face | cold freezing
🥴 woozy face | dizzy drunk tipsy
😵 dizzy face | dizzy shocked
🤯 exploding head | mind blown shocked wow
🤠 cowboy hat face | cowboy yeehaw
🥳 partying face | party celebrate birthday
😎 smiling face with sunglasses | cool sunglasses
🤓 nerd face | nerd geek glasses
🧐 face with monocle | curious inspect
😕 confused face | confused unsure
😟 worried face | worried nervous
🙁 slightly frowning face | sad frown
😮 face with open mouth | wow surprised oh
😯 hushed face | surprised wow
😲 astonished face | shocked surprised wow
😳 flushed face | embarrassed blush shocked
🥺 pleading face | please puppy eyes beg
😦 frowning face with open mouth | shocked
😧 anguished face | shocked pain
😨 fearful face | scared afraid
😰 anxious face with sweat | nervous scared
😥 sad but relieved face | phew sad
😢 crying face | sad tear cry
😭 loudly crying face | sob sad cry
😱 face screaming in fear | scream scared horror
😖 confounded face | frustrated
😣 persevering face | struggle
😞 disappointed face | sad disappointed
😓 downcast face with sweat | tired sad
😩 weary face | tired exhausted
😫 tired face | tired exhausted
🥱 yawning face | yawn bored tired sleepy
😤 face with steam from nose | frustrated triumph huff
😡 enraged face | angry mad furious
😠 angry face | angry mad
🤬 face with symbols on mouth | swearing cursing angry
😈 smiling face with horns | devil evil mischief
👿 angry face with horns | devil angry
💀 skull | dead dying lol
☠️ skull and crossbones | danger death poison
💩 pile of poo | poop
🤡 clown face | clown joke
👻 ghost | boo spooky halloween
👽 alien | ufo space
🤖 robot | bot machine
😺 grinning cat | cat happy
😹 cat with tears of joy | cat laugh
😻 smiling cat with heart-eyes | cat love
🙈 see-no-evil monkey | monkey shy oops
🙉 hear-no-evil monkey | monkey
🙊 speak-no-evil monkey | monkey secret oops
"""

    private const val PEOPLE = """
👋 waving hand | hi hello bye wave
🤚 raised back of hand | hand stop
✋ raised hand | high five stop hand
🖖 vulcan salute | spock live long
👌 ok hand | ok okay perfect
🤏 pinching hand | small tiny little
✌️ victory hand | peace victory two
🤞 crossed fingers | luck hope
🤟 love-you gesture | love you rock
🤘 sign of the horns | rock metal
🤙 call me hand | call shaka hang loose
👈 backhand index pointing left | point left
👉 backhand index pointing right | point right
👆 backhand index pointing up | point up
👇 backhand index pointing down | point down
☝️ index pointing up | point up one
👍 thumbs up | like yes ok agree good
👎 thumbs down | dislike no bad
✊ raised fist | fist power solidarity
👊 oncoming fist | punch fist bump
🤛 left-facing fist | fist bump
🤜 right-facing fist | fist bump
👏 clapping hands | clap applause bravo congrats
🙌 raising hands | celebrate hooray praise
👐 open hands | hug open
🤲 palms up together | pray please
🤝 handshake | deal agree shake
🙏 folded hands | please thanks pray thank you
✍️ writing hand | write
💅 nail polish | nails fabulous
💪 flexed biceps | strong muscle power
🦾 mechanical arm | strong
👀 eyes | look see watching
👁️ eye | see look
👅 tongue | lick taste
👄 mouth | lips kiss
🧠 brain | smart think
👶 baby | child newborn
🧒 child | kid
👦 boy | kid
👧 girl | kid
🧑 person | adult
👨 man | adult
👩 woman | adult
🧓 older person | old elder
👴 old man | grandpa
👵 old woman | grandma
🙋 person raising hand | hi question me
🙇 person bowing | sorry thanks bow
🤦 person facepalming | facepalm ugh
🤷 person shrugging | shrug dunno whatever
💁 person tipping hand | information sassy
🙆 person gesturing ok | ok yes
🙅 person gesturing no | no stop
🧑‍💻 technologist | coder developer computer laptop
🧑‍🍳 cook | chef cooking
🧑‍🎓 student | graduate school
🧑‍🏫 teacher | school
🧑‍⚕️ health worker | doctor nurse
🧑‍🚀 astronaut | space
🦸 superhero | hero power
🧙 mage | wizard magic
🧛 vampire | dracula
🧟 zombie | undead
🧜 merperson | mermaid
🧚 fairy | magic
💃 woman dancing | dance party
🕺 man dancing | dance party
👯 people with bunny ears | party dance
🧘 person in lotus position | yoga calm meditate
🏃 person running | run jog
🚶 person walking | walk
👪 family | parents kids
💑 couple with heart | love couple
💏 kiss | couple love
🗣️ speaking head | talk speak
👤 bust in silhouette | person user
"""

    private const val NATURE = """
🐶 dog face | dog puppy pet
🐱 cat face | cat kitten pet
🐭 mouse face | mouse
🐹 hamster | pet
🐰 rabbit face | bunny rabbit
🦊 fox | fox
🐻 bear | bear
🐼 panda | panda
🐨 koala | koala
🐯 tiger face | tiger
🦁 lion | lion king
🐮 cow face | cow
🐷 pig face | pig
🐸 frog | frog
🐵 monkey face | monkey
🐔 chicken | chicken hen
🐧 penguin | penguin
🐦 bird | bird
🐤 baby chick | chick bird
🦆 duck | duck
🦅 eagle | eagle bird
🦉 owl | owl night
🦇 bat | bat night
🐺 wolf | wolf
🐗 boar | pig
🐴 horse face | horse
🦄 unicorn | magic
🐝 honeybee | bee
🐛 bug | caterpillar
🦋 butterfly | pretty
🐌 snail | slow
🐞 lady beetle | ladybug
🐢 turtle | slow
🐍 snake | snake
🦖 t-rex | dinosaur
🐙 octopus | octopus
🦑 squid | squid
🦀 crab | crab
🐠 tropical fish | fish
🐬 dolphin | dolphin
🐳 spouting whale | whale
🦈 shark | shark
🐊 crocodile | crocodile
🐘 elephant | elephant
🦒 giraffe | giraffe
🐕 dog | dog
🐈 cat | cat
🐓 rooster | chicken
🐾 paw prints | paws pet
💐 bouquet | flowers
🌸 cherry blossom | flower spring
🌹 rose | flower love
🌺 hibiscus | flower
🌻 sunflower | flower sun
🌼 blossom | flower
🌷 tulip | flower
🌱 seedling | plant grow
🌲 evergreen tree | tree pine
🌳 deciduous tree | tree
🌴 palm tree | tree beach
🌵 cactus | desert
🍀 four leaf clover | luck lucky
🍁 maple leaf | autumn fall
🍂 fallen leaf | autumn fall
🍄 mushroom | mushroom
🌍 globe showing europe-africa | earth world
🌎 globe showing americas | earth world
🌏 globe showing asia-australia | earth world
🌙 crescent moon | moon night
🌕 full moon | moon night
⭐ star | star favourite
🌟 glowing star | star shine
✨ sparkles | sparkle magic shiny
⚡ high voltage | lightning zap fast
☀️ sun | sunny weather
🌤️ sun behind small cloud | weather
⛅ sun behind cloud | weather cloudy
☁️ cloud | cloudy weather
🌧️ cloud with rain | rain weather
⛈️ cloud with lightning and rain | storm
❄️ snowflake | snow cold winter
☃️ snowman | snow winter
🌈 rainbow | rainbow pride
☔ umbrella with rain drops | rain
💧 droplet | water drop
🌊 water wave | wave ocean sea
🔥 fire | fire lit hot flame
"""

    private const val FOOD = """
🍏 green apple | apple fruit
🍎 red apple | apple fruit
🍐 pear | fruit
🍊 tangerine | orange fruit
🍋 lemon | fruit sour
🍌 banana | fruit
🍉 watermelon | fruit summer
🍇 grapes | fruit
🍓 strawberry | fruit
🍒 cherries | fruit
🍑 peach | fruit
🥭 mango | fruit
🍍 pineapple | fruit
🥥 coconut | fruit
🥝 kiwi fruit | fruit
🍅 tomato | vegetable
🥑 avocado | vegetable
🍆 eggplant | aubergine vegetable
🥕 carrot | vegetable
🌽 ear of corn | corn
🌶️ hot pepper | chili spicy
🥦 broccoli | vegetable
🧄 garlic | garlic
🥔 potato | potato
🍞 bread | bread toast
🥐 croissant | bread breakfast
🥖 baguette bread | bread french
🥨 pretzel | snack
🧀 cheese wedge | cheese
🥚 egg | egg breakfast
🍳 cooking | egg breakfast fry
🥞 pancakes | breakfast
🧇 waffle | breakfast
🥓 bacon | breakfast
🍗 poultry leg | chicken
🍖 meat on bone | meat
🍔 hamburger | burger
🍟 french fries | fries chips
🍕 pizza | pizza
🌭 hot dog | hotdog
🥪 sandwich | sandwich
🌮 taco | taco mexican
🌯 burrito | burrito
🥗 green salad | salad healthy
🍿 popcorn | movie snack
🍝 spaghetti | pasta
🍜 steaming bowl | ramen noodles soup
🍲 pot of food | stew soup
🍛 curry rice | curry
🍣 sushi | sushi japanese
🍱 bento box | bento japanese
🥟 dumpling | dumpling
🍚 cooked rice | rice
🍙 rice ball | onigiri
🍤 fried shrimp | tempura
🍦 soft ice cream | ice cream dessert
🍩 doughnut | donut dessert
🍪 cookie | cookie biscuit
🎂 birthday cake | cake birthday
🍰 shortcake | cake dessert
🧁 cupcake | cake dessert
🍫 chocolate bar | chocolate
🍬 candy | sweet
🍭 lollipop | sweet candy
🍯 honey pot | honey
☕ hot beverage | coffee tea
🍵 teacup without handle | tea green
🥤 cup with straw | soda drink
🧃 beverage box | juice
🍶 sake | drink
🍺 beer mug | beer drink cheers
🍻 clinking beer mugs | beer cheers drinks
🥂 clinking glasses | cheers celebrate toast champagne
🍷 wine glass | wine drink
🍸 cocktail glass | cocktail drink
🍹 tropical drink | cocktail summer
🧉 mate | drink
🍾 bottle with popping cork | champagne celebrate
🧊 ice | ice cold
🍽️ fork and knife with plate | dinner meal
"""

    private const val ACTIVITY = """
⚽ soccer ball | football soccer sport
🏀 basketball | sport
🏈 american football | football sport
⚾ baseball | sport
🎾 tennis | sport
🏐 volleyball | sport
🏉 rugby football | rugby sport
🎱 pool 8 ball | billiards
🏓 ping pong | table tennis
🏸 badminton | sport
🏒 ice hockey | hockey
🏏 cricket game | cricket
⛳ flag in hole | golf
🏹 bow and arrow | archery
🎣 fishing pole | fishing
🥊 boxing glove | boxing fight
🥋 martial arts uniform | karate judo
⛸️ ice skate | skating
🎿 skis | ski snow
🏂 snowboarder | snowboard
🏋️ person lifting weights | gym workout
🚴 person biking | bike cycling
🏊 person swimming | swim
🧗 person climbing | climb
🏆 trophy | win winner champion
🥇 1st place medal | gold first winner
🥈 2nd place medal | silver second
🥉 3rd place medal | bronze third
🏅 sports medal | medal
🎖️ military medal | medal
🎗️ reminder ribbon | ribbon
🎫 ticket | ticket
🎟️ admission tickets | tickets
🎪 circus tent | circus
🎭 performing arts | theatre drama
🎨 artist palette | art paint
🎬 clapper board | movie film
🎤 microphone | sing karaoke
🎧 headphone | music listen
🎼 musical score | music
🎹 musical keyboard | piano music
🥁 drum | music
🎷 saxophone | music jazz
🎺 trumpet | music
🎸 guitar | music rock
🎻 violin | music
🎲 game die | dice game
♟️ chess pawn | chess
🎯 bullseye | target goal dart
🎳 bowling | bowling
🎮 video game | game controller gaming
🧩 puzzle piece | puzzle
🎉 party popper | party celebrate congrats tada
🎊 confetti ball | party celebrate
🎈 balloon | party birthday
🎁 wrapped gift | present gift birthday
🎀 ribbon | bow gift
🎄 christmas tree | christmas holiday
🎃 jack-o-lantern | halloween pumpkin
🎆 fireworks | celebrate new year
🎇 sparkler | celebrate
🧨 firecracker | celebrate
"""

    private const val TRAVEL = """
🚗 automobile | car drive
🚕 taxi | cab
🚌 bus | bus
🚎 trolleybus | bus
🏎️ racing car | race fast
🚓 police car | police
🚑 ambulance | ambulance
🚒 fire engine | fire truck
🚚 delivery truck | truck delivery
🚜 tractor | farm
🛵 motor scooter | scooter
🏍️ motorcycle | motorbike
🚲 bicycle | bike
🛴 kick scooter | scooter
🚂 locomotive | train
🚆 train | train
🚇 metro | subway underground
🚊 tram | tram
✈️ airplane | plane flight travel
🛫 airplane departure | flight takeoff
🛬 airplane arrival | flight landing
🚀 rocket | rocket launch space ship it
🛸 flying saucer | ufo
🚁 helicopter | helicopter
⛵ sailboat | boat sail
🚤 speedboat | boat
🛳️ passenger ship | cruise ship
⚓ anchor | anchor ship
⛽ fuel pump | gas petrol
🚦 vertical traffic light | traffic
🗺️ world map | map travel
🧭 compass | direction
🏔️ snow-capped mountain | mountain
⛰️ mountain | mountain
🌋 volcano | volcano
🏕️ camping | camp tent
🏖️ beach with umbrella | beach holiday
🏝️ desert island | island holiday
🏠 house | home
🏡 house with garden | home
🏢 office building | office work
🏥 hospital | hospital
🏦 bank | bank money
🏨 hotel | hotel
🏫 school | school
⛪ church | church
🕌 mosque | mosque
🛕 hindu temple | temple
🕍 synagogue | synagogue
🏰 castle | castle
🗼 tokyo tower | tower
🗽 statue of liberty | new york
🗿 moai | statue
🎡 ferris wheel | fair
🎢 roller coaster | ride fun
⛲ fountain | fountain
🌅 sunrise | morning sun
🌄 sunrise over mountains | morning
🌇 sunset | evening
🌃 night with stars | night city
🌌 milky way | stars space night
🏙️ cityscape | city
"""

    private const val OBJECTS = """
⌚ watch | time
📱 mobile phone | phone
💻 laptop | computer
⌨️ keyboard | typing
🖥️ desktop computer | computer
🖨️ printer | print
🖱️ computer mouse | mouse
💾 floppy disk | save
📷 camera | photo
📸 camera with flash | photo picture
📹 video camera | video
🎥 movie camera | film video
📞 telephone receiver | phone call
☎️ telephone | phone call
📺 television | tv
📻 radio | radio
🎙️ studio microphone | podcast mic
⏰ alarm clock | time alarm wake
⏳ hourglass not done | time wait
🔋 battery | battery power
🔌 electric plug | power plug
💡 light bulb | idea light
🔦 flashlight | torch
🕯️ candle | candle light
💸 money with wings | money spend
💵 dollar banknote | money cash
💰 money bag | money rich
💳 credit card | card pay
💎 gem stone | diamond jewel
🔧 wrench | tool fix
🔨 hammer | tool build
🛠️ hammer and wrench | tools fix
⚙️ gear | settings cog
🧲 magnet | magnet
🔫 water pistol | water gun
💣 bomb | bomb boom
🔪 kitchen knife | knife
🛡️ shield | shield protect
🔮 crystal ball | magic future fortune
💊 pill | medicine
💉 syringe | vaccine shot
🧬 dna | science
🔬 microscope | science
🔭 telescope | science space
🧹 broom | clean sweep
🧺 basket | laundry
🧻 roll of paper | toilet paper
🛁 bathtub | bath
🛏️ bed | sleep
🛋️ couch and lamp | sofa home
🚪 door | door
🪑 chair | seat
🧸 teddy bear | toy
🖼️ framed picture | art picture
🛍️ shopping bags | shopping
🛒 shopping cart | shopping
🎒 backpack | school bag
👓 glasses | eyeglasses
🕶️ sunglasses | cool
👔 necktie | shirt work
👕 t-shirt | shirt clothes
👖 jeans | pants clothes
👗 dress | clothes
👟 running shoe | sneaker shoe
👠 high-heeled shoe | heel shoe
👑 crown | king queen royal
🎩 top hat | hat
🧢 billed cap | cap hat
💄 lipstick | makeup
💍 ring | wedding engagement
✉️ envelope | email letter mail
📧 e-mail | email
📦 package | box parcel delivery
📮 postbox | mail
📝 memo | note write
📅 calendar | date
📆 tear-off calendar | date
📌 pushpin | pin
📎 paperclip | attach
✂️ scissors | cut
🖊️ pen | write
✏️ pencil | write
📚 books | read study library
📖 open book | read
🔒 locked | lock private secure
🔓 unlocked | unlock open
🔑 key | key password
🗝️ old key | key
🧯 fire extinguisher | fire
🗑️ wastebasket | trash bin
🔔 bell | notification ring
🔕 bell with slash | mute silent
📣 megaphone | announce
📢 loudspeaker | announce
💬 speech balloon | chat talk message
💭 thought balloon | think thought
🗯️ right anger bubble | angry
"""

    private const val SYMBOLS = """
❤️ red heart | love heart like
🧡 orange heart | love heart
💛 yellow heart | love heart
💚 green heart | love heart
💙 blue heart | love heart
💜 purple heart | love heart
🖤 black heart | love heart
🤍 white heart | love heart
🤎 brown heart | love heart
💔 broken heart | sad heartbreak
❣️ heart exclamation | love
💕 two hearts | love
💞 revolving hearts | love
💓 beating heart | love
💗 growing heart | love
💖 sparkling heart | love
💘 heart with arrow | love cupid
💝 heart with ribbon | love gift
💟 heart decoration | love
💯 hundred points | 100 perfect score
💢 anger symbol | angry
💥 collision | boom bang
💫 dizzy | star dizzy
💦 sweat droplets | water
💨 dashing away | fast wind
🕳️ hole | hole
💤 zzz | sleep sleepy tired
✅ check mark button | yes done ok correct
☑️ check box with check | done yes
✔️ check mark | yes done
❌ cross mark | no wrong cancel
❎ cross mark button | no
➕ plus | add
➖ minus | subtract
➗ divide | division
✖️ multiply | times
❓ red question mark | question what
❔ white question mark | question
❗ red exclamation mark | exclamation important
❕ white exclamation mark | exclamation
‼️ double exclamation mark | exclamation
⁉️ exclamation question mark | what
⚠️ warning | warning caution
🚫 prohibited | no forbidden
⛔ no entry | stop forbidden
🔞 no one under eighteen | adult
♻️ recycling symbol | recycle green
🔆 bright button | bright
🆗 ok button | ok
🆕 new button | new
🆒 cool button | cool
🆓 free button | free
🆙 up button | up
🔝 top arrow | top
🔜 soon arrow | soon
⬆️ up arrow | up
⬇️ down arrow | down
⬅️ left arrow | left
➡️ right arrow | right
↩️ right arrow curving left | back return
🔄 counterclockwise arrows button | refresh repeat
🔁 repeat button | repeat loop
▶️ play button | play
⏸️ pause button | pause
⏹️ stop button | stop
🎵 musical note | music
🎶 musical notes | music
♾️ infinity | forever
💲 heavy dollar sign | money
©️ copyright | copyright
®️ registered | registered
™️ trade mark | trademark
🔴 red circle | red dot
🟠 orange circle | orange dot
🟡 yellow circle | yellow dot
🟢 green circle | green dot
🔵 blue circle | blue dot
🟣 purple circle | purple dot
⚫ black circle | black dot
⚪ white circle | white dot
🟥 red square | red
🟩 green square | green
🟦 blue square | blue
🔶 large orange diamond | orange
🔷 large blue diamond | blue
🏳️ white flag | surrender flag
🏴 black flag | flag
🏁 chequered flag | race finish flag
🚩 triangular flag | red flag
🏳️‍🌈 rainbow flag | pride lgbt flag
"""
}
