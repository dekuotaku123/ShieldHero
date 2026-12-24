package com.shieldhero.app.domain

/** Curated, offline starter lists. Users can toggle each category on/off. */
data class ContentCategory(
    val id: String,
    val title: String,
    val description: String,
    val domains: List<String>,
    val keywords: List<String> = emptyList(),
)

object BuiltInLists {
    /**
     * Parts of Instagram view ids, used to tell its chats from its feed for "messages don't count".
     * Any visible feed/reels id means feed time; otherwise a chat id (or a "Message..." text box)
     * means a chat. Unrecognised screens count as feed, so a renamed id can only cost chat time.
     */
    val instagramFeedIdHints = listOf("clips_viewer", "clips_video", "row_feed", "reel_viewer", "explore", "feed_tab", "main_feed")
    val instagramChatIdHints = listOf("direct_thread", "thread_composer", "row_thread", "direct_inbox", "inbox_refreshable", "thread_list", "direct_text", "message_list")

    /**
     * Adult performer names (list supplied by the user). Added to the adult category as
     * whole-word keywords, plus run-together forms ("lanarhoades") for handles and domains.
     */
    val performerNames: List<String> = listOf(
        "bonnie blue",
        "lana rhoades",
        "abella danger",
        "angela white",
        "violet myers",
        "lily phillips",
        "lexi luna",
        "alina angel",
        "yasmina khan",
        "martina smeraldi",
        "eva elfie",
        "natasha nice",
        "mia malkova",
        "brandi love",
        "sisi rose",
        "coco lovelock",
        "lexi lore",
        "mariana martix",
        "elly clutch",
        "sara diamante",
        "rae lil black",
        "sharinami",
        "jade venus",
        "bella joie",
        "aylla gattina",
        "mia khalifa",
        "riley reid",
        "dani daniels",
        "alexis texas",
        "adriana chechik",
        "nicole aniston",
        "lena paul",
        "autumn falls",
        "lauren phillips",
        "hazel moore",
        "sweetie fox",
        "lisa ann",
        "asa akira",
        "alina lopez",
        "leana lovings",
        "kylie rocket",
        "vina sky",
        "scarlett alexis",
        "angie faith",
        "luna star",
        "gianna dior",
        "kendra lust",
        "alyx star",
        "ava addams",
        "kayley gunner",
        "cherie deville",
        "cj miles",
        "lulu chu",
        "molly little",
        "emma hix",
        "eliza ibarra",
        "valentina nappi",
        "sara jay",
        "kira noir",
        "kendra sunderland",
        "alexis fawx",
        "abigail mac",
        "joanna angel",
        "sophie dee",
        "lasirena69",
        "elsa jean",
        "nicolette shea",
        "jenna jameson",
        "comatozze",
        "mia melano",
        "anna ralphs",
        "blake blossom",
        "liya silver",
        "little caprice",
        "sybil a",
        "sonya blaze",
        "connie carter",
        "krystal boyd",
        "leah gotti",
        "agatha vega",
        "stacy cruz",
        "eva lovia",
        "gabbie carter",
        "elena koshka",
        "emily willis",
        "sasha grey",
        "august ames",
        "gianna michaels",
        "sky bri",
        "jia lissa",
        "jennifer white",
        "vanna bardot",
        "octavia red",
        "anna claire clouds",
        "jewelz blu",
        "chloe amour",
        "sophia locke",
        "sunny leone",
        "skylar vox",
        "gia derza",
    )

    /** "lana rhoades" -> "lana rhoades" and "lanarhoades" (multi-word names only). */
    val performerKeywords: List<String> =
        performerNames.flatMap { n -> if (' ' in n) listOf(n, n.replace(" ", "")) else listOf(n) }.distinct()

    /** Extra adult domains added by the user (tube, cam, creator, hentai, comics, VR sites). */
    private val extraAdultDomains = listOf(
        "porntrex.com", "upornia.com", "hdzog.com", "pornone.com", "porndoe.com", "porndig.com", "porngo.com",
        "pornhat.com", "pornhd3x.tv", "pornhoarder.tw", "porn00.org", "pornwex.com", "porndish.com", "pornbaker.com",
        "porn4days.net", "3movs.com", "xmoviesforyou.com", "sxyprn.com", "anysex.com", "drtuber.com", "gotporn.com",
        "fuq.com", "daftsex.com", "thumbzilla.com", "4tube.com", "vporn.com", "hellporno.net", "sexu.com",
        "superporn.com", "inxxx.com", "erome.com", "myfreecams.com", "camsoda.com", "streamate.com", "jerkmate.com",
        "flirt4free.com", "imlive.com", "xlovecam.com", "xhamsterlive.com", "skyprivate.com", "omg.adult",
        "dirtyroulette.com", "f95zone.to", "gelbooru.com", "dlsite.com", "missav.com", "manyvids.com",
        "clips4sale.com", "loyalfans.com", "iwantclips.com", "mym.fans", "fancentro.com", "justfor.fans", "fikfap.com",
        "xfree.com", "scrolller.com", "sharesome.com", "slushy.com", "onlytik.com", "naughtyamerica.com",
        "bangbros.com", "blacked.com", "digitalplayground.com", "jable.tv", "faphouse.com", "xhamster46.desi",
        "xvideos.es", "xnxx.tv", "spankbang.party", "stripchat.global", "pornhubpremium.com", "superchatlive.com",
        "xxxvideo.link", "dinotube.com", "freshsexvideos.com", "upskirt.tv", "metaporn.com", "eporner.video",
        "milfnut.com", "yespornpleasexxx.com", "amateur8.com", "alohatube.com", "beeg.tv", "xvideos1.uk",
        "nastypornvids.com", "tubeanalporn.me", "mostmatureporn.click", "sex.com", "pussyspace.com", "pornmd.com",
        "freeones.com", "pornlib.com", "usersporn.com", "youperv.com", "porndear.com", "pornhd4k.net",
        "freepornsex.net", "mygoodporn.tv", "fuxxx.com", "sxyland.com", "zhornyhub.com", "pornbusy.com",
        "8kporner.com", "hqfap.com", "deflr.com", "tap4porn.cc", "w1mp.com", "porntape.net", "nuvid.com",
        "horny69.com", "trahkino.cc", "pornaar.com", "trendyfap.com", "sexwave.net", "yourporn.sexy",
        "fullvideosporn.com", "taxi69.com", "definebabe.com", "letmejerk.app", "freeonestube.com", "speedporn.net",
        "bigbuttshub.com", "pornsexvideo.com", "exeporn.net", "hdabla.net", "doeda.com", "solopornoitaliani.xxx",
        "yuvideos.com", "xxxgr.net", "damplips.com", "buceteiro.com", "intporn.com", "clicporn.com", "porntube.com",
        "pornann.com", "ok.porn", "hello.porn", "rat.xxx", "cum4k.com", "xpaja.net", "adultprime.com", "gifhq.com",
        "fuskator.com", "redgifs.com", "tik.porn", "kwiky.com", "xxxtik.com", "xxxfollow.com", "viraly.wtf",
        "ogfap.com", "waptap.com", "reddclips.com", "my.club", "shorts.xxx", "reelsmunkey.com", "onlyscroll.com",
        "pin.porn", "sexreels.net", "freaktok.com", "tikporn.tube", "tikpinay.com", "porntok.io", "fiqfuq.com",
        "tik.cx", "bbcrec.com", "nsfwswipe.com", "sky.porn", "swipefap.com", "cake.ski", "peachr.tv", "xxtok.com",
        "cams.com", "rabbitscams.com", "bellesacams.com", "camsoda1.com", "camster.com", "camstagestudio.com",
        "camsurf.com", "coomeet.com", "mytrannycams.com", "chatrandom.com", "3hentai.net", "hentaifox.tv",
        "hentaifreak.org", "hentaifromhell.org", "hentaipros.com", "heyhentai.com", "asmhentai.com", "xinkuro.com",
        "myreadingmanga.info", "toonily.com", "svscomics.com", "palcomix.com", "hdporncomics.com", "comics.8muses.com",
        "rule34.paheal.net", "rule34.app", "rule34.si", "rule34.net", "kurosearch.com", "danbooru.donmai.us",
        "danbooru.me", "e621.net", "furry34.com", "nozomi.la", "sankakucomplex.com", "idolcomplex.com", "iwara.tv",
        "furaffinity.net", "hiperdex.com", "bestporngames.com", "lushstories.com", "nifty.org", "kemono.cr",
        "kemono.su", "coomer.st", "coomer.cr", "bunkr.si", "hotleak.vip", "leakgallery.com", "nsfwalbum.com",
        "nudostar.tv", "adultempire.com", "javlibrary.com", "jav.guru", "javhd.com", "javhd.today", "evilangel.com",
        "mofos.com", "vixen.com", "tushy.com", "deeper.com", "teamskeet.com", "adulttime.com", "private.com",
        "bang.com", "nympho.com", "bellesa.com", "x-art.com", "mature.nl", "falconstudios.com", "randyblue.com",
        "redtubepremium.com", "sexlikereal.com", "vrporn.com", "vr-porn.tube", "vrhump.com", "povr.com", "vrphub.com",
        "vrcosplayx.com", "badoinkvr.com", "vrbangers.com", "vrsmash.com", "vrporngalaxy.com", "braindancevr.com",
        "wankzvr.com", "vrninja.tv", "sexvr.com", "stasyqvr.com", "czechvr.com", "vrhush.com", "virtualtaboo.com",
        "virtualrealporn.com", "fuckpassvr.com",
        "xxx.com", "porn.org", "porn.xxx", "freeporn.com", "spankwire.com", "keezmovies.com", "extremetube.com",
        "sunporno.com", "pornerbros.com", "playvids.com", "ixxx.com", "cumlouder.com", "porn300.com", "hclips.com",
        "tubegalore.com", "voyeurhit.com", "voyeur-house.tv", "empflix.com", "alphaporno.com", "fapdu.com",
        "iceporn.com", "analdin.com", "hotmovs.com", "biguz.net", "xxxbunker.com", "thisvid.com",
        "collectionofbestporn.com", "freeviewmovies.com", "pornhd.com", "porneec.com", "porndos.com", "pornobae.com",
        "pornkai.com", "iporn.tv", "hd-easyporn.com", "pornhex.com", "playporn.xxx", "justporn.com",
        "justfullporn.net", "just.xxx", "sextvx.com", "pervertslut.com", "ok.xxx", "perfectgirls.net",
        "jizzbunker.com", "pornhdvideos.net", "pornvideos.com", "bangyoulater.com", "hqhole.com", "hdsexdino.com",
        "pornbigvideo.com", "mylust.com", "sleazyneasy.com", "sexpulse.tv", "sexmole.com", "porn8.com",
        "hotpornshow.com", "fooxy.com", "sweetshow.com", "rawtube.com", "madthumbs.com", "freefuckvidz.com",
        "theporn1.com", "bobiporn.com", "orgasm.com", "pornotube.com", "pornomovies.com", "pornjog.com",
        "pornupload.com", "userporn.com", "xvideos.com.mx", "xvideosporn1.com", "homeporn.tv", "homeporn4you.com",
        "homepornbay.com", "homepornking.com", "fux.com", "palmtube.com", "mangoporn.net", "yesporn.vip",
        "pornvideobb.com", "casting-porno-tube.com", "pornfd.com", "j-pussy.com", "laidhub.com", "anybunny.tv",
        "babestube.com", "porntop.com", "adult.com", "tube2017.com", "pervclips.com", "cerdas.com", "benaughty.com",
        "faptube.xyz", "passion.com", "ypmate.com", "jvlook.com", "pornworld.com", "iceporn.tv", "nudevista.com",
        "noodlemagazine.com", "theporndude.com", "theporndude.vip", "theporndude.net", "pornmate.com", "bestporn.net",
        "toppornsites.com", "thepornpick.com", "mypornbible.com", "porn-star.com", "nuuporn.com", "vintagetube.xxx",
        "vintagepornfun.com", "vidsgator.com", "pornomasse.com", "pornomineiro.com", "pornolandia.xxx", "heavy-r.com",
        "eroprofile.com", "bingoporno.com", "bioporno.com", "analfuckvideo.com", "analhomeporn.com", "fapdude.com",
        "desimms.com.co", "mmsbaba2.com", "mmsbaba.com", "desihub.digital", "sexyvideo.com.co", "viralkand.com",
        "desifile.com.co", "mydesii.com", "spicymms.com", "thedesidude.com", "desitales2.com", "indian-porno.net",
        "xxxdessert.com", "sanskritporn.com", "indiapornosite.com", "kamababa.desi", "desiporn.one", "mykamababa.com",
        "kamababadesi.com", "kamababahd.com", "mmsmaza.org", "xxxvideoindian2.com", "indianpornlist.com",
        "mydesixxx3.com", "desisex2.com", "kamababa.watch", "kama-baba.com", "fsiblog5.com", "thekamababa.com",
        "desikamababa.com", "mydesi.click", "antarvasna3.com", "kamababa.cam", "kamababa1.com", "kamababa4.com",
        "kamababa7.com", "kamababa9.com", "desibaba.net", "desibf.com", "indianporn365.net", "indianporn360.com",
        "sexzindian.com", "xxxindian.org", "indianpornxtube.com", "masahub.click", "masahub.net", "masa49.com",
        "mydesi2.net", "fsiblog3.club", "pornpics.com", "imagefap.com", "pichunter.com", "pictoa.com", "babepedia.com",
        "imx.to", "smutty.com", "pics.vc", "sexynude.pics", "nudepmates.com", "sexy-beauties.com", "hqporn.pics",
        "lamalinks.com", "thenude.com", "pornstarpic.net", "100bucksbabes.com", "fitnakedgirls.com",
        "footstockings.com", "stocking-tease.com", "nudecosplaygirls.com", "vip-pussy.com", "privatenudes.com",
        "jasmin.com", "camcontacts.com", "camstreams.tv", "cam4.es", "babestation.tv", "babestation24.net",
        "babestationcams.com", "babestationtube.com", "xcams.com", "youjizzlive.com", "testmycam.com",
        "sextpanther.com", "nudelive.com", "sexedchat.com", "chatsexocam.com", "bimbolive.com", "anallivecams.com",
        "00webcams.com", "bonga-cams.net", "bonga-chats.com", "dirtyfans.com", "simpcity.su", "vipergirls.to",
        "pornolab.net", "pornolaba.mobi", "erothots.co", "thothub.to", "thothub.mx", "fapello.com", "fapelloleaks.com",
        "fapellas.com", "fapellino.com", "fapfolder.club", "fapeza.com", "ultrathots.com", "69tubed.com",
        "poringa.net", "pornozorras.com", "babes.com", "forumophilia.com", "extreme-board.com",
        "vintage-erotica-forum.com", "naughtyblog.org", "fapopedia.net", "thotleaks.org", "fans-here.com",
        "fansteek.com", "leaknud.com", "leaksmodels.com", "jizzy.org", "adultload.ws", "adultmagz.com", "aznude.com",
        "thefappeningblog.com", "missav.ws", "missav.ai", "supjav.com", "njavtv.com", "njav.tv", "javmix.tv",
        "javhdporn.net", "bestjavporn.com", "javdock.com", "imhentai.to", "hentaihaven.io", "hentaihaven.me",
        "hentaihaven.red", "hentaimangaporn.com", "hentaimovieplanet.com", "hentainanime.com", "hstream.moe",
        "h-anime.net", "porncomixonline.net", "8muses.xxx", "shadbase.xxx", "candy.ai", "crushon.ai", "spicychat.ai",
        "janitorai.com", "ourdream.ai", "dreamgf.ai", "pephop.ai", "juicychat.ai", "craveu.ai", "clothoff.net",
        "nutaku.net", "gamcore.com", "gamesofdesire.com", "kink.com", "boundhub.com", "femdom-joi.com",
        "gaymaletube.com", "boyfriendtv.com", "youporngay.com", "ashemaletube.com", "adultfriendfinder.com",
        "ashleymadison.com", "fling.com", "nubiles.net", "femjoy.com",
        "indianporngirl.com", "indianporngirl.io", "aagmaal.pro", "aagmaal.com", "aagmaal.tips", "aagmaal.cc",
        "aagmaal.online", "aagmaal.run", "aagmaal.to", "mmsbee.online", "desi52.club", "crazy18movies.com",
        "ymlporn7.net", "xxxindianporn2.com", "goindian2.com", "desixxxtube2.com", "anybunny.com", "pornolienx.com",
        "porndor.net", "dalporn.com", "homeindiansex.mobi", "freeindianporn3.com", "ruperttube.com", "pornkashtan.com",
        "desixnxx.mobi", "indiansexmovies.mobi", "desisexy2.com", "fullindiansex.com", "pornorolik.info",
        "indiansexgate.mobi", "indiancloud.mobi", "redxxx.cc", "eutbeth.xyz", "januflix.com", "kaamuu.org",
        "megapornx.com", "desijugar.com", "nudedesiactress.com", "xodesiporn.com", "onlyindianporn2.com",
        "freesexyindians.org", "freesexyindians.com", "fsiblogmms.com", "hardindiansex.pro", "pakistaniporn.tv",
        "indianfuck2.com", "pornmaster.fun", "hifiporn.fun", "indiapornfilm2.com", "indiansexy2.com",
        "watchhindiporn2.com", "porngif.cc", "mypornsnap.fun", "x-porn.click", "rhdtube.com", "masaladesi.club",
        "jerjer.me", "hdjerjer.xyz", "auntymaza.live", "desihub.sh", "masalaseen.com", "webxseries.hot",
        "uncutmaza.adult", "uncutmaza.com", "hitmaal.to", "lalamasa.mobi", "xmaza.vc", "ixiporn.live", "wowmasti.com",
        "fry99.cc", "desikahani2.net", "pornx11.com", "desisex.site", "xxxindianstories.com", "chiggywiggy.com",
        "viralmms.com", "ymaal.co", "dropmasti.com", "hotxseries.app", "uncut92.ink", "tamilsexzone.com",
        "1indiansex.net", "comicmasala.com", "slutload.com", "xhamster.desi", "desisex.xxx", "desisexvideos.rodeo",
        "desitubexxx.com", "desivideosporn.com", "indiansexstorieshub.com", "1indian.cc", "javtiful.com", "7mmtv.tv",
        "javmost.ws", "kissjav.li", "shyav.com", "sextb.net", "vjav.com", "91porn.com", "javgg.net", "javwhores.com",
        "javtasty.com", "javgiga.com", "javseen.tv", "koreanpornmovie.com", "njav.com", "mythav.org", "pornsub.cc",
        "tokyomotion.net", "japan-whores.com", "javrank.com", "herexxx.com", "sexkbj.tv", "javleak.com", "javfun.me",
        "javbraze.com", "123av.com", "11pornxxx.com", "18lust.com", "1stube.com", "1xxx.net", "26porn.net", "0xxx.org",
        "pornox.hu", "maturetube.hu", "rosextube.com", "filmeporno.ro", "filmexxx.ro", "xxxro.live", "madnessporn.com",
        "bathroomcreepers.com", "wandering-voyeurs.com", "pornospeed.net", "siteriplinks.com",
        "thecandidforum-voyeur.com", "o4ko.com", "eporner.com.es", "cyberdrop.cr", "sexitorrent.com", "xxxfiles.com",
        "krx18.com", "paradisehill.cc", "pornhd8k.net", "xfreehd.com", "porn4days.com", "fapnfuck.com", "fapgoat.com",
        "fufap.com", "69pedia.com", "cosplayporntube.com", "boink.st", "fullporner.com", "xvideos.red", "pornbox.com",
        "amateur-porn-tube.net", "amateur-porn.tv", "fetish-porno.com", "realscat.com", "abbwxxx.com", "amateur.tv",
        "flirtbate.com", "sexymeet.tv", "sakuralive.com", "slutroulette.com", "luckycrush.live", "sugarcams.com",
        "telescope.me", "xtease.com", "xpanded.com", "adultwork.com", "lizalive.com", "kinky.live", "joystick.tv",
        "islive.com", "hotica.com", "webcams.com", "fanvue.com", "bentbox.co", "feetfinder.com", "eurogirlsescort.com",
        "hentaiser.app", "2dhentai.club", "3dhentaitube.net", "3dlsite.com", "3dvideohentai.com", "3dhentai.it.com",
        "hentairox.com", "hentaichan.live", "comicporn.xxx", "hentaichannel.com", "anihentai.com", "ihentai.com",
        "hypnohub.net", "rule34hentai.net", "kisshentai.net", "doujins.com", "hentairead.com", "3d-xxx.com",
        "f95zone.com", "porngameshub.com", "fap-nation.com", "fap-nation.org", "porngames.games",
        "adultgamesworld.com", "fenoxo.com", "h-flash.com", "otomi-games.com", "feelex.fun", "lustnexus.com",
        "gyat.io", "trapquest.com", "hentakugames.com", "transpornstarharem.com", "bemyhole.com", "trannytube.tv",
        "transjizz.com", "shemalez.com", "shemalestube.com", "spicytranny.com", "tgtube.com", "shemantube.com",
        "x-tg.tube", "sweetai.chat", "novelx.ai", "redquill.net", "dreampress.ai", "smittenstories.com",
        "smutwriter.com", "pornjourney.com", "deepfiction.ai", "nsfwriting.com", "promptchan.com",
        "gptgirlfriend.online", "cumzone.com", "porn.ai", "easyoff.xyz", "playbun.com", "joi.com", "fotoxai.com",
        "createporn.com", "trynectar.ai", "brazzers.ai", "clothoff.xxx", "makeherporn.ai", "xstory.app", "seduced.com",
        "fapwise.net", "ohchat.com", "soulkyn.com", "gen.porn", "musebix.ai", "lusychat.ai", "pornx.co",
        "nudegenerator.ai", "onefap.ai", "honeypot.com", "motiongirl.app", "lovescape.com", "mistrezz.ai",
        "pornworks.app", "naughti.ai", "onenuts.ai", "otakufans.co", "dorcelclub.com", "girlsway.com", "slayed.com",
        "girlgirl.com", "twistys.com", "sweetheartvideo.com", "welivetogether.com", "girlfriendsfilms.com",
        "mommysgirl.com", "lezbebad.com", "straplez.com", "sapphicerotica.com", "ersties.com", "lesbea.com",
        "dyked.com", "webyoung.com", "sensual.love", "lesbianx.com", "girlgirlxxx.com", "vivthomas.com",
        "girlsoutwest.com", "sheseducedme.com", "agirlknows.com", "mfvideoxxx.com", "addicted2girls.com",
        "iknowthatgirl.com", "letsdoeit.com", "mylf.com", "puretaboo.com", "familystrokes.com", "vixenplus.com",
        "sislovesme.com", "julesjordan.com", "men.com",
    )

    val categories = listOf(
        ContentCategory(
            id = "adult",
            title = "Adult content",
            description = "Major adult sites plus explicit search keywords.",
            domains = listOf(
                "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com", "redtube.com", "youporn.com",
                "tube8.com", "spankbang.com", "eporner.com", "txxx.com", "hqporner.com", "beeg.com",
                "porn.com", "youjizz.com", "tnaflix.com", "motherless.com", "chaturbate.com",
                "stripchat.com", "bongacams.com", "livejasmin.com", "cam4.com", "onlyfans.com",
                "fansly.com", "brazzers.com", "realitykings.com", "nhentai.net", "hentaihaven.xxx",
                "rule34.xxx", "e-hentai.org", "literotica.com", ".xxx", ".porn", ".sex", ".adult",
                // Hentai streaming / manga sites (names rarely contain an English explicit word).
                "oppai.stream", "hanime.tv", "hentaihaven.xxx", "hentaihaven.com", "hentaihaven.org", "nhentai.net",
                "nhentai.to", "hitomi.la", "hentai2read.com", "tsumino.com", "simply-hentai.com", "hentaifox.com",
                "imhentai.xxx", "9hentai.to", "hentai.tv", "hentaimama.io", "hentaistream.com", "muchohentai.com",
                "ohentai.org", "hentaicity.com", "hentaiworld.tv", "exhentai.org", "pururin.to", "hentaiera.com",
                "hentaiporn.com", "animeidhentai.com", "hentaiplay.net", "hentaigasm.com", "watchhentai.net",
                "hentai.name", "fakku.net", "luscious.net", "multporn.net", "8muses.com", "allporncomic.com",
            ).plus(extraAdultDomains).distinct(),
            keywords = listOf(
                "porn", "xxx", "nsfw", "nude", "nudes", "hentai", "onlyfans", "camgirl", "sex video", "erotic",
                // Japanese adult slang used in hentai URLs and titles.
                "oppai", "ecchi", "ahegao", "futanari", "netorare", "paizuri", "nakadashi", "eroge", "doujinshi",
                "hanime", "rule34",
            ) + performerKeywords,
        ),
        ContentCategory(
            id = "social",
            title = "Social media",
            description = "Feeds that are designed to keep you scrolling.",
            domains = listOf(
                "facebook.com", "instagram.com", "tiktok.com", "x.com", "twitter.com", "reddit.com",
                "snapchat.com", "threads.net", "pinterest.com", "tumblr.com", "9gag.com", "bsky.app",
            ),
        ),
        ContentCategory(
            id = "video",
            title = "Video & streaming",
            description = "Endless video platforms.",
            domains = listOf("youtube.com", "youtu.be", "twitch.tv", "netflix.com", "primevideo.com", "hotstar.com", "kick.com", "dailymotion.com"),
        ),
        ContentCategory(
            id = "gambling",
            title = "Gambling & betting",
            description = "Casinos, sportsbooks and betting apps.",
            domains = listOf(
                "bet365.com", "stake.com", "betway.com", "draftkings.com", "fanduel.com", "pokerstars.com",
                "888casino.com", "williamhill.com", "paddypower.com", "dream11.com", "1xbet.com", "parimatch.com",
            ),
            keywords = listOf("casino", "betting odds", "online slots"),
        ),
        ContentCategory(
            id = "dating",
            title = "Dating",
            description = "Dating and hookup sites.",
            domains = listOf("tinder.com", "bumble.com", "hinge.co", "okcupid.com", "grindr.com", "badoo.com", "match.com"),
        ),
        ContentCategory(
            id = "gaming",
            title = "Games",
            description = "Browser games and game stores.",
            domains = listOf("roblox.com", "poki.com", "crazygames.com", "miniclip.com", "store.steampowered.com", "epicgames.com"),
        ),
    )

    fun category(id: String) = categories.firstOrNull { it.id == id }

    /** URL-bar view ids for supported browsers. */
    val browserUrlBarIds: Map<String, List<String>> = mapOf(
        "com.android.chrome" to listOf("com.android.chrome:id/url_bar"),
        "com.chrome.beta" to listOf("com.chrome.beta:id/url_bar"),
        "com.chrome.dev" to listOf("com.chrome.dev:id/url_bar"),
        "com.brave.browser" to listOf("com.brave.browser:id/url_bar"),
        "com.brave.browser_beta" to listOf("com.brave.browser_beta:id/url_bar"),
        "com.brave.browser_nightly" to listOf("com.brave.browser_nightly:id/url_bar"),
        "com.microsoft.emmx" to listOf("com.microsoft.emmx:id/url_bar"),
        "com.kiwibrowser.browser" to listOf("com.kiwibrowser.browser:id/url_bar"),
        "com.vivaldi.browser" to listOf("com.vivaldi.browser:id/url_bar"),
        "org.mozilla.firefox" to listOf("org.mozilla.firefox:id/mozac_browser_toolbar_url_view", "org.mozilla.firefox:id/url_bar_title"),
        "org.mozilla.firefox_beta" to listOf("org.mozilla.firefox_beta:id/mozac_browser_toolbar_url_view"),
        "org.mozilla.focus" to listOf("org.mozilla.focus:id/mozac_browser_toolbar_url_view", "org.mozilla.focus:id/display_url"),
        "com.sec.android.app.sbrowser" to listOf("com.sec.android.app.sbrowser:id/location_bar_edit_text", "com.sec.android.app.sbrowser:id/custom_tab_toolbar_url_bar_text"),
        "com.opera.browser" to listOf("com.opera.browser:id/url_field"),
        "com.opera.mini.native" to listOf("com.opera.mini.native:id/url_field"),
        "com.duckduckgo.mobile.android" to listOf("com.duckduckgo.mobile.android:id/omnibarTextInput"),
        "com.mi.globalbrowser" to listOf("com.mi.globalbrowser:id/url"),
        "com.android.browser" to listOf("com.android.browser:id/url", "com.android.browser:id/title_bar_url"), // Mi Browser on older MIUI
    ) + if (com.shieldhero.app.BuildConfig.DEBUG) {
        // Test hook: a "supported" browser whose URL-bar id is wrong, to exercise the unreadable-bar path.
        mapOf("com.example.testbrowser" to listOf("com.example.testbrowser:id/no_such_bar"))
    } else emptyMap()

    /**
     * Apps that answer generic web links but are not browsers a person browses with
     * (system resolvers, the Google search app). Never treated as "unsupported browsers".
     */
    val browserExemptPackages = setOf(
        "android", "com.android.intentresolver", "com.google.android.gms",
        "com.google.android.googlequicksearchbox", "com.android.htmlviewer",
    )

    fun isSupportedBrowser(pkg: String): Boolean = pkg in browserUrlBarIds

    /** View-id fragments used by address bars across browsers. */
    val ADDRESS_BAR_ID_HINTS = listOf("url", "address", "omnibox", "location", "search_box", "searchbox", "addressbar", "toolbar_title")

    private val URL_LIKE = Regex(
        "^(https?://)?(([a-z0-9-]+\\.)+[a-z]{2,}|\\d{1,3}(\\.\\d{1,3}){3})(:\\d{1,5})?([/?#]\\S*)?$",
        RegexOption.IGNORE_CASE,
    )

    /** "example.com/path", "https://x.y", "10.0.2.2:8765/a" -> true; "search words" -> false. */
    fun looksLikeUrl(text: String): Boolean = ' ' !in text.trim() && URL_LIKE.matches(text.trim())

    /** Reddit's Android app. */
    val redditPackages = setOf("com.reddit.frontpage")

    /**
     * Big general-purpose sites. Page-text detection blocks the *page* on these but never
     * auto-adds the whole domain to the blocklist (one bad search result must not block Google).
     */
    val generalPurposeDomains = setOf(
        "google.com", "google.co.in", "bing.com", "duckduckgo.com", "yahoo.com", "yandex.com", "baidu.com",
        "brave.com", "ecosia.org", "startpage.com", "youtube.com", "reddit.com", "x.com", "twitter.com",
        "facebook.com", "instagram.com", "tumblr.com", "wikipedia.org", "wikimedia.org", "github.com",
        "medium.com", "quora.com", "pinterest.com", "imgur.com", "discord.com", "telegram.org", "t.me",
        "blogspot.com", "wordpress.com", "archive.org", "amazon.com", "amazon.in",
    )

    /**
     * ShieldHero's own website explains what the app blocks, so its text is full of the words the page scan looks
     * for. Its pages are never scanned (the domain lists and DNS filter still apply as usual).
     */
    fun isShieldHeroSite(url: String): Boolean {
        val u = url.trim().lowercase().substringAfter("://")
        return u == "dekuotaku123.github.io/shieldhero" || u.startsWith("dekuotaku123.github.io/shieldhero/") ||
            u.startsWith("dekuotaku123.github.io/shieldhero?") || u.startsWith("dekuotaku123.github.io/shieldhero#")
    }

    fun isGeneralPurpose(rootDomain: String): Boolean =
        rootDomain in generalPurposeDomains || rootDomain.startsWith("google.") || rootDomain.startsWith("bing.")

    /** Packages whose screens the Settings Tamper Guard watches. */
    val settingsPackages = setOf(
        "com.android.settings", "com.samsung.android.settings", "com.miui.securitycenter",
        "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.coloros.safecenter", "com.oplus.safecenter",
        "com.miui.packageinstaller", "com.miui.powerkeeper", "com.miui.permcenter",
    )

    /** Package installer and "install unknown apps" wording (AOSP, Google and MIUI) for ShieldHero's own update. */
    val selfUpdateCues = listOf(
        "install unknown apps", "allow from this source", "unknown sources", "unknown apps",
        "do you want to update", "update this app", "want to install", "install this app",
        "installing", "app installed", "updating", "install anyway", "update anyway",
    )

    val tamperKeywords = listOf(
        "force stop", "uninstall", "clear storage", "clear data", "deactivate", "device admin",
        "turn off", "use service", "stop service", "disable",
    )

    /** Confirmation dialogs that end protection outright (AOSP and MIUI wording). */
    val tamperDialogCues = listOf(
        "force stop?", "may misbehave", "stop app?", "uninstall this app", "want to uninstall", "uninstall app?",
        "clear app data", "delete app data", "clear all data", "data will be permanently deleted", "app's data will be deleted",
        "deactivate this device admin", "deactivate & uninstall", "deactivate and uninstall",
    )

    /** Settings and SystemUI screens that add or switch to another user (tablets): rules don't follow other users. */
    val userSwitchKeywords = listOf(
        "multiple users", "allow multiple users", "add guest", "switch to guest", "add user", "add new user",
        "switch user", "allow user switching", "guest mode",
    )

    /**
     * ShieldHero's own page for a permission (overlay, usage access, notifications). With its switch
     * on, the only thing to do there is turn it off.
     */
    val overlayPageCues = listOf("display over other apps", "appear on top", "draw over other apps", "display pop-up window", "allow display over")
    val usagePageCues = listOf("usage access", "usage data access", "permit usage")
    val notificationPageCues = listOf("allow notifications", "show notifications", "all shieldhero notifications")

    /**
     * An app's own battery page, where it can be moved off "No restrictions" / "Unrestricted" so the
     * phone may kill it in the background. Matched by two of its choices side by side, so App info
     * (which shows only the current choice as a summary) never counts.
     */
    private val batteryChoicePairs = listOf(
        // MIUI / HyperOS (App info → Battery saver)
        "no restrictions" to "restrict background",
        // Android 12+ Pixel, Samsung, most others (App info → App battery usage / Battery)
        "unrestricted" to "optimized",
        "unrestricted" to "optimised",
        // Older Android: the per-app battery optimisation dialog
        "don't optimize" to "optimize",
        "don't optimise" to "optimise",
        "don’t optimize" to "optimize",
        "don’t optimise" to "optimise",
    )

    /** [text] is lower-case screen text. */
    fun isBatteryChoicePage(text: String): Boolean =
        batteryChoicePairs.any { (a, b) -> text.contains(a) && text.replace(a, " ").contains(b) }

    /** The selected battery option (lower-case label) leaves the app free to run in the background. */
    fun isUnrestrictedChoice(label: String): Boolean =
        listOf("no restriction", "unrestricted", "don't optimi", "don’t optimi", "not optimi").any { label.contains(it) }

    /** The Private DNS dialog (AOSP, Samsung, MIUI wording). */
    val privateDnsCues = listOf("private dns provider hostname", "hostname of dns provider", "private dns mode", "dns provider hostname")

    /**
     * Extreme battery saver modes (Xiaomi/Redmi/POCO "Ultra battery saver", Samsung "Maximum power
     * saving", Pixel "Extreme Battery Saver", Huawei "Ultra power saving"). They stop ShieldHero and
     * on MIUI also take its accessibility permission away.
     */
    val ultraSaverCues = listOf(
        "ultra battery saver", "ultra battery saving", "ultra saver", "ultra power saving", "ultra power saver", "ultra saving mode",
        "extreme battery saver", "extreme power saving", "maximum power saving", "super power saving", "super battery saver",
    )

    val dateTimeKeywords = listOf("automatic date", "set date", "set time", "date & time", "date and time")
}

/** A short-video feed that can be blocked inside an otherwise allowed app. */
data class FeedRule(
    val id: String,
    val title: String,
    val packageName: String,
    /** View ids whose presence means the feed is on screen. */
    val viewIds: List<String>,
    /** Fallback: selected tab / content description text that identifies the feed. */
    val selectedTextCues: List<String> = emptyList(),
)

object BuiltInFeeds {
    val all = listOf(
        FeedRule(
            "yt_shorts", "YouTube Shorts", "com.google.android.youtube",
            listOf(
                "com.google.android.youtube:id/reel_recycler",
                "com.google.android.youtube:id/reel_player_page_container",
                "com.google.android.youtube:id/reel_watch_player",
            ),
            listOf("Shorts"),
        ),
        FeedRule(
            "ig_reels", "Instagram Reels", "com.instagram.android",
            listOf(
                "com.instagram.android:id/clips_viewer_view_pager",
                "com.instagram.android:id/clips_viewer_container",
                "com.instagram.android:id/clips_video_container",
            ),
            listOf("Reels"),
        ),
        FeedRule("fb_reels", "Facebook Reels", "com.facebook.katana", emptyList(), listOf("Reels", "Watch")),
        FeedRule(
            "snap_spotlight", "Snapchat Spotlight", "com.snapchat.android",
            listOf("com.snapchat.android:id/spotlight_container"), listOf("Spotlight"),
        ),
        FeedRule(
            "x_video", "X video feed", "com.twitter.android",
            listOf("com.twitter.android:id/immersive_video_player", "com.twitter.android:id/video_player_view"),
        ),
        FeedRule("tiktok", "TikTok (whole feed)", "com.zhiliaoapp.musically", listOf("*")),
        FeedRule("tiktok_lite", "TikTok Lite", "com.zhiliaoapp.musically.go", listOf("*")),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** Custom feed rules are stored as `package|viewId`. */
    fun parseCustom(value: String): FeedRule? {
        val pkg = value.substringBefore('|').trim()
        val id = value.substringAfter('|', "").trim()
        if (pkg.isEmpty() || id.isEmpty()) return null
        val fullId = if (id.contains(":id/")) id else "$pkg:id/$id"
        return FeedRule("custom:$value", "Custom: $pkg", pkg, listOf(fullId))
    }
}

/** SafeSearch enforcement for search engines, implemented as a URL rewrite. */
/**
 * SafeSearch is always enforced (it can't be switched off in ShieldHero):
 *  - [enforcedUrl] rewrites search URLs seen in a browser's URL bar, replacing any
 *    attempt to turn it off (e.g. `safe=off`) with the strict value;
 *  - [dnsOverride] maps search hosts to the engines' own forced-SafeSearch servers
 *    when the DNS filter is running, which also covers browsers that hide the URL.
 */
object SafeSearch {
    /** Google's forcesafesearch.google.com and Bing's strict.bing.com, as documented by each engine. */
    const val GOOGLE_SAFE_IP = "216.239.38.120"
    const val BING_STRICT_IP = "204.79.197.220"

    private val GOOGLE_HOST = Regex("^(www\\.)?google\\.[a-z]{2,3}(\\.[a-z]{2})?$")
    /** A Reddit search page: /search, /r/<sub>/search or /user/<name>/search, with or without a trailing slash. */
    private val REDDIT_SEARCH = Regex("reddit\\.com/((r|u|user)/[^/?#]+/)?search(\\.json)?/?([?#]|$)")

    fun enforcedUrl(url: String): String? {
        val host = DomainNormalizer.host(url) ?: return null
        val lower = url.lowercase()
        val (key, value) = when {
            GOOGLE_HOST.matches(host) && lower.contains("/search") -> "safe" to "active"
            (host == "bing.com" || host.endsWith(".bing.com")) && lower.contains("/search") -> "adlt" to "strict"
            (host == "duckduckgo.com" || host.endsWith(".duckduckgo.com")) && lower.contains("q=") -> "kp" to "1"
            host.endsWith("search.yahoo.com") -> "vm" to "r"
            host == "search.brave.com" && (lower.contains("/search") || lower.contains("/images") || lower.contains("/videos")) -> "safesearch" to "strict"
            // Reddit leaves NSFW results out of search unless the search asks with include_over_18=on.
            (host == "reddit.com" || host.endsWith(".reddit.com")) && REDDIT_SEARCH.containsMatchIn(lower) -> "include_over_18" to "off"
            else -> return null
        }
        val full = if (lower.startsWith("http")) url else "https://$url"
        val param = Regex("([?&])" + Regex.escape(key) + "=([^&#]*)", RegexOption.IGNORE_CASE)
        val found = param.findAll(full).toList()
        if (found.size == 1 && found[0].groupValues[2].equals(value, ignoreCase = true)) return null
        // Drop every existing value of the parameter (e.g. safe=off), then add the strict one.
        val stripped = param.replace(full) { if (it.groupValues[1] == "?") "?" else "" }
            .replace("?&", "?").trimEnd('?', '&')
        val sep = if (stripped.contains('?')) "&" else "?"
        return "$stripped$sep$key=$value"
    }

    /** IPv4 address to answer with for [host], or null to resolve normally. */
    fun dnsOverride(host: String): String? = when {
        GOOGLE_HOST.matches(host) -> GOOGLE_SAFE_IP
        host == "bing.com" || host == "www.bing.com" -> BING_STRICT_IP
        else -> null
    }
}
