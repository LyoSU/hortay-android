package dev.lyo.hortay.data.topics

/**
 * Hand-picked, multilingual cue words per [ChannelTopic] (en, uk, ru, es, de, fr, it, pt, pl,
 * tr, id, fa, ar). A term is a whole word, or a stem ending in `*` that matches any word
 * starting with it (inflected languages: "війн*" → війна, війни, війною). Terms and text go
 * through the same [TopicText.normalize], so accents, case, ё/е and Arabic letter variants
 * don't matter here.
 *
 * Precision over recall: a word that means something else in another listed language
 * ("ton", "sol", "chat", "ai"), or a stem that swallows unrelated words ("авто*" → автор,
 * "мем*" → меморандум, "премьер*" → премьер-министр), is left out or spelled as whole words.
 * Hashtags count as words (the `#` is dropped).
 */
internal object TopicLexicon {

    /** Cue words per topic; [ChannelTopic.Other] and [ChannelTopic.Local] have none here. */
    val terms: Map<ChannelTopic, String> = mapOf(
        ChannelTopic.News to """
            news breaking headlines newsroom journalism journalist reporters coverage
            новини новина новин терміново наживо
            новости новость срочно
            noticias noticia periodico diario ultima informacion actualidad
            nachrichten eilmeldung zeitung aktuell aktuelle ausland panorama
            actualites infos journal
            notizie notizia ultimora giornale
            noticia noticias jornal
            wiadomosci wiadomosc informacje kraj swiata
            haber haberler haberleri sondakika gundem
            berita kabar
            اخبار خبر خبرگزاری فوری
            عاجل الاخبار
        """,
        ChannelTopic.War to """
            war wartime military army troops drone drones missile missiles shelling frontline airstrike airstrikes
            ceasefire invasion occupied soldiers artillery offensive weapons warplane warplanes airforce defence defense
            війн* військ* військов* зсу зс фронті фронту фронтом фронтов* обстріл* ракет* дрон* бпла шахед* ворог*
            окупант* окупац* окупов* атак* артилер* бойов* збройн* мобілізац* вибух* ппо контрнаступ* генштаб* бригад*
            штурм* армія армії армію повітрян* міноборон* оборони
            войн* военн* обстрел* армия армии армию всу фронте фронта артиллер* наступлен* взрыв* мобилизац* пво бригад* штурм*
            gaza israel guerra militar militares ejercito misil misiles ataque ataques ofensiva tropas bombardeo
            nahost gaza krieg kriegs* militar* armee soldaten rakete raketen angriff angriffe drohne drohnen bundeswehr waffen
            guerre militaire armee missile missiles frappe frappes attaque soldats
            esercito missili attacco attacchi soldati
            exercito missil misseis tropas
            wojna wojny wojnie wojsk* rakiet* atak ataku zolnierz*
            gazze israil savas savasi asker askeri ordu fuze saldiri saldirisi cephe
            perang militer tentara serangan rudal
            جنگ حمله موشک ارتش نظامی پهپاد
            حرب الحرب غاره غارات صاروخ صواريخ جيش الجيش عسكري هجوم قصف
        """,
        ChannelTopic.Politics to """
            president election elections parliament government minister senate congress politics political
            vote voting democrats republicans sanctions diplomacy diplomatic negotiations kremlin nato
            trump biden putin zelensky zelenskyy
            президент* вибор* парламент* верховн* уряд* міністр* депутат* політи* санкці* переговор* дипломат*
            зеленськ* путін* трамп* кремл* нато
            выбор* госдум* правительств* министр* полити* санкци* дипломат* зеленск* путин* кремл*
            presidenta psoe congreso senado presidente elecciones gobierno ministro parlamento congreso politica politico sanciones diputados
            bundesregierung afd cdu spd grune koalition prasident* wahl wahlen regierung bundestag kanzler* politik* sanktion* partei
            election elections gouvernement ministre parlement politique
            elezioni governo parlamento sanzioni
            eleicoes governo congresso
            tusk nawrocki pis prezydent* wybory wyborach rzad* sejm* polityk* sankcj*
            erdogan chp akp muhalefet cumhurbaskani secim secimi hukumet bakan bakani meclis siyaset siyasi
            presiden pemilu pemerintah menteri dpr politik
            ترامپ اسراییل غزه نتانیاهو انتخابات دولت وزیر مجلس سیاسی تحریم رییسجمهور
            ترامب اسراییل غزه نتنیاهو ایران رییس الرییس الحکومه حکومه البرلمان سیاسی عقوبات
        """,
        ChannelTopic.Economy to """
            economy economic economics inflation gdp markets stocks shares bank banks banking investors investment
            finance financial budget taxes prices oil recession earnings dividends bonds mortgage
            економік* економічн* інфляц* ввп банк* бюджет* податк* інвест* фінанс* нбу облігац* депозит* економіст*
            экономик* экономич* инфляц* банк* бюджет* налог* инвест* финанс* облигац* вклад* нефт* ставк* экономист* economist economists
            economia economico inflacion mercados bolsa banco bancos inversion impuestos precios
            wirtschaft* inflation borse aktie aktien zinsen steuer steuern preise finanz*
            economie inflation marches bourse banque banques impots finance
            inflazione mercati borsa banca banche tasse prezzi
            inflacao mercado bolsa impostos precos
            gospodar* inflacj* gield* podatk* finans*
            ekonomi enflasyon borsa banka faiz vergi fiyat fiyatlari piyasa piyasalar
            ekonomi inflasi saham pajak keuangan rupiah
            اقتصاد اقتصادی تورم بورس بانک دلار
            الاقتصاد اقتصادی التضخم البورصه بنک الدولار النفط
        """,
        ChannelTopic.Crypto to """
            bitcoin btc ethereum eth crypto cryptocurrency cryptocurrencies blockchain altcoin altcoins defi nft nfts
            web3 binance solana usdt usdc stablecoin stablecoins airdrop airdrops toncoin memecoin memecoins staking
            onchain hodl satoshi xrp
            біткоїн* біткоін* біткойн* криптовалют* крипто криптобірж* блокчейн*
            биткоин* биткойн* криптовалют* крипто криптобирж* блокчейн*
            criptomoneda* criptomoeda* kripto* kryptowalut* krypto*
            بیتکوین رمزارز
            بیتکوین البیتکوین العملات
        """,
        ChannelTopic.Business to """
            startup startups founder founders venture vc funding unicorn ipo business entrepreneur entrepreneurs
            acquisition merger revenue saas
            бізнес* стартап* підприєм* засновник* інвестор* венчур*
            бизнес* стартап* предприним* основател* инвестор* венчур* выручк*
            empresa empresas negocio negocios emprendedor emprendedores
            unternehmen grunder firma firmen
            entreprise entreprises entrepreneur
            azienda aziende impresa imprenditori
            empresa negocios empreendedor
            biznes* firma przedsiebior*
            sirket sirketi girisim
            bisnis perusahaan usaha
            کسبوکار استارتاپ شرکت
            شرکه الشرکات الاعمال
        """,
        ChannelTopic.Jobs to """
            job jobs vacancy vacancies hiring career careers resume salary salaries internship recruiter recruiting
            remote junior middle senior
            вакансі* кар'єр* карєр* резюме стажуван* рекрут* зарплат*
            ваканси* карьер* стажир* рекрут* трудоустр* собеседован* зарплат*
            empleo empleos vacante vacantes
            stellenangebot* karriere bewerbung*
            emploi recrutement carriere salaire
            lavoro carriera stipendio
            emprego vagas carreira salario
            rekrutacj* wynagrodz* praca pracy
            kariyer maas ilan
            lowongan loker karir gaji
            استخدام شغل
            وظیفه وظایف توظیف
        """,
        ChannelTopic.Tech to """
            tech technology technologies gpt chatgpt openai llm llms neural software app apps android ios iphone ipad
            apple google microsoft samsung programming programmer programmers developer developers coding python
            javascript github linux gadget gadgets smartphone smartphones laptop chip chips nvidia anthropic gemini
            claude robot robots robotics telegram frontend backend fullstack devops cybersecurity cyberattack
            cyberattacks cybercrime infosec hacker hackers hacking malware phishing ransomware vulnerability
            vulnerabilities exploit beta телеграм* телеграмм* тг тгк
            фронтенд* бекенд* фулстек* кібербез* кібератак* кіберзлоч* кіберполіц* хакер* вразлив* фішинг* шкідлив*
            бета
            фронтэнд* бэкенд* кибербез* кибератак* киберпреступ* уязвим* вредонос*
            технолог* штучн* смартфон* гаджет* програміст* програмуван* розробник* розробк* алгоритм* айті нейромереж* ші
            технолог* искусствен* нейросет* ии смартфон* гаджет* программист* программирован* разработчик* разработк* алгоритм* айти
            tecnologia inteligencia programacion
            technologie technologien kunstliche programmier* software
            technologie logiciel programmation
            tecnologia intelligenza
            tecnologia inteligencia
            technologi* sztuczn* oprogramowan* programist*
            teknoloji yapay yazilim
            teknologi kecerdasan aplikasi
            فناوری تکنولوژی هوش برنامهنویسی
            التکنولوجیا تقنیه الذکاء
        """,
        ChannelTopic.Science to """
            science scientist scientists researchers physics chemistry biology astronomy nasa universe galaxy
            galaxies telescope dna quantum evolution species fossil fossils asteroid planets mars spacex
            наук* науков* дослідник* вчені фізик* хімі* біолог* астроном* космос* космічн* всесвіт* планет* галакти*
            наук* ученые исследовател* физик* хими* биолог* астроном* космос* космическ* вселенн* планет* галакти*
            ciencia cientificos investigacion universo
            wissenschaft* forscher physik universum weltraum
            science scientifiques chercheurs univers
            scienza scienziati ricerca universo
            ciencia cientistas pesquisa universo
            nauk* naukowc* wszechswiat* kosmos*
            bilim bilimsel arastirma evren uzay
            ilmu ilmuwan penelitian sains
            علم علمی پژوهش دانشمندان
            العلم العلماء علماء الفضاء
        """,
        ChannelTopic.Health to """
            health medical medicine doctor doctors hospital disease diseases cancer vaccine symptoms mental
            psychology psychologist therapy therapist anxiety depression wellbeing fitness workout nutrition
            здоров'я здоровя медиц* лікар* лікуван* хвороб* симптом* психолог* психотерап* тривожн* депрес*
            здоровье медицин* врач* лечени* болезн* симптом* психолог* психотерап* тревожн* депресс*
            salud medico medicos enfermedad psicologia
            gesundheit arzt arzte krankheit psycholog*
            sante medecin maladie psycholog*
            salute medico malattia psicolog*
            saude doenca psicolog*
            zdrowi* lekarz* chorob* psycholog*
            saglik doktor hastalik psikolog*
            kesehatan dokter penyakit psikologi
            سلامت پزشکی بیماری روانشناسی
            الصحه صحه طبیب مرض الامراض
        """,
        ChannelTopic.Sport to """
            sport sports football soccer match goal goals league championship tournament coach player players nba nfl
            ufc fifa uefa olympic olympics tennis boxing hockey basketball f1 formula transfer transfers
            спорт* футбол* матч* гол голи ліга ліги чемпіонат* турнір* тренер* гравц* гравець збірн* хокей* баскетбол* теніс* бокс* олімп*
            спорт* футбол* матч* голы лига лиги чемпионат* турнир* тренер* игрок* сборн* хоккей* баскетбол* теннис* бокс* олимп*
            futbol partido gol liga campeonato jugador jugadores
            fussball meisterschaft bundesliga
            ligue championnat joueur joueurs
            calcio partita campionato squadra giocatore giocatori
            futebol campeonato jogador jogadores
            pilka pilkarz* mecz meczu
            futbol mac maci lig sampiyon* takim
            sepakbola liga pertandingan
            فوتبال ورزش ورزشی بازیکن
            مباراه الدوری المنتخب ریاضه
        """,
        ChannelTopic.Games to """
            game games gaming gamer gamers playstation ps5 xbox nintendo steam console esports videogame videogames
            gta minecraft dota fortnite dlc indie rpg
            ігри ігор ігрова ігровий ігрові ігрових відеоігор геймер* геймінг* кіберспорт*
            игры игр игровой игровые игровых видеоигр* геймер* гейминг* киберспорт*
            videojuego videojuegos
            videospiel videospiele
            jeux jeu
            videogioco videogiochi
            jogos videogame
            gry gier
            oyun oyunlar oyunu
            گیم
            العاب الالعاب
        """,
        ChannelTopic.Culture to """
            film films movie movies cinema series actor actress director oscar netflix hbo music album song songs singer
            band concert book books novel author writer literature reading library art artist artists museum exhibition
            theater theatre painting festival anime premiere poetry
            фільм* кіно серіал* актор* акторк* режисер* музик* пісн* альбом* співак* співачк* концерт* книг* письменни*
            літератур* мистец* художни* музе* вистав* театр* поез*
            фильм* кино сериал* актер* актрис* режиссер* музык* песн* альбом* певиц* певец* концерт* книг* писател*
            литератур* искусств* художни* музе* выставк* театр* поэз*
            pelicula peliculas cine serie musica cancion libro libros novela arte museo teatro
            film kino serie musik album buch bucher kunst museum theater
            cinema musique chanson livre livres musee theatre
            cinema musica canzone libro libri romanzo arte museo teatro
            filme filmes musica livro livros museu teatro
            serial muzyk* ksiazk* sztuk* teatr*
            dizi muzik sarki kitap sanat tiyatro
            musik lagu buku seni
            فیلم سینما سریال موسیقی کتاب هنر تئاتر
            فیلم السینما مسلسل موسیقی کتاب الفن
        """,
        ChannelTopic.Humor to """
            meme memes funny lol humor humour joke jokes comedy
            мем меми мемів мемас* мемчик* гумор* жарт* смішн* прикол* анекдот*
            мем мемы мемов мемас* юмор* шутк* смешн* прикол* анекдот* ржак*
            chiste chistes
            witz witze lustig
            blague blagues humour drole
            umorismo divertente
            piada piadas engracado
            memy smieszn* zart*
            mizah komik
            lucu
            طنز خنده
            نکت مضحک
        """,
        ChannelTopic.Food to """
            recipe recipes cooking food dish dinner breakfast lunch cake dessert baking ingredients kitchen chef pasta
            рецепт* кулінар* страв* смачн* випічк* десерт* інгредієнт* сніданок вечеря обід
            рецепт* кулинар* блюд* вкусн* выпечк* десерт* ингредиент* завтрак ужин
            receta recetas cocina comida postre ingredientes
            rezept rezepte kochen kuche
            recette recettes cuisine ingredients
            ricetta ricette cucina ingredienti
            receita receitas cozinha comida sobremesa ingredientes
            przepis przepisy kuchnia gotowanie deser
            tarifi yemek yemekleri mutfak tatli
            resep masakan makanan
            آشپزی غذا
            وصفه وصفات طبخ الطبخ حلویات مطبخ
        """,
        ChannelTopic.Travel to """
            travel trip tour tours tourism tourist flights airline airlines airport hotel hotels visa beach vacation
            destination
            подорож* туризм* турист* авіаквит* готел* відпочин* мандрів* авіакомпан*
            путешеств* туризм* турист* авиабилет* отел* отдых* перелет* авиакомпан*
            viaje viajes turismo vuelo vuelos vacaciones
            reise reisen urlaub flug fluge
            voyage voyages tourisme vacances
            viaggio viaggi turismo voli vacanze
            viagem viagens turismo voos ferias
            podroz* turyst* wakacj*
            seyahat tatil otel ucus turizm
            wisata perjalanan liburan tiket
            سفر گردشگری هتل
            السفر سیاحه فندق رحلات
        """,
        ChannelTopic.Lifestyle to """
            fashion style beauty makeup skincare outfit outfits interior decor parenting kids children baby mom
            pets dog dogs cat cats relationships wedding
            мода моди модн* стиль* краса макіяж* догляд* інтер'єр* інтерєр* декор* родин* мама мами котик* собак* весіл*
            мода моды модн* стиль* красот* макияж* интерьер* декор* семья семьи семейн* мама мамы ребен* котик* собак* свадьб*
            moda belleza maquillaje familia ninos mascotas perro perros gato gatos
            mode schonheit familie kinder hund katze
            beaute maquillage famille enfants
            bellezza trucco famiglia bambini cane gatto
            beleza maquiagem familia filhos cachorro
            uroda makijaz rodzina dzieci kot koty
            guzellik makyaj aile cocuk kedi kopek
            kecantikan keluarga anak
            زیبایی آرایش خانواده
            موضه جمال مکیاج الاسره
        """,
        ChannelTopic.Auto to """
            car cars auto automotive vehicle vehicles tesla bmw mercedes toyota driver drivers driving engine motor
            motorcycle sedan suv crossover ev evs
            авто автомобіл* електромобіл* електрокар* водії водій двигун* кросовер* седан* автопром*
            автомобил* электромобил* водител* двигател* кроссовер* седан* пробег* автопром*
            coche coches automovil
            autos fahrzeug fahrzeuge
            voiture voitures automobile
            automobile automobili
            carro carros automovel
            samochod samochody
            otomobil araba arac
            mobil otomotif
            خودرو
            سیاره سیارات
        """,
        ChannelTopic.Deals to """
            deal deals discount discounts sale sales coupon coupons promo promocode promocodes cashback aliexpress
            amazon freebie freebies
            знижк* розпродаж* промокод* кешбек* купон*
            скидк* распродаж* промокод* кешбэк* купон* халяв*
            descuento descuentos oferta ofertas cupon
            rabatt angebot angebote gutschein
            reduction soldes
            sconto sconti offerta offerte
            desconto descontos promocao cupom
            promocja promocje rabat znizka kupon
            indirim kampanya kupon
            diskon promo
            تخفیف
            خصم تخفیضات عروض
        """,
    )

    /**
     * Cue words that count only in a channel's name (title or @username), never in post text:
     * "gram" is also a unit of weight in a post. (Words channels write under every post, such
     * as "наш телеграм", need no entry here: the classifier counts a post word only when the
     * channel uses it more than the pool does.)
     */
    val nameTerms: Map<ChannelTopic, String> = mapOf(
        ChannelTopic.Tech to "gram",
    )

    /**
     * Latin fragments a channel's @username may carry glued to other words ("cointelegraph",
     * "football_ua"); matched as substrings of the username only, never in post text.
     */
    val usernameFragments: Map<ChannelTopic, List<String>> = mapOf(
        ChannelTopic.News to listOf("news", "novyn", "novost", "haber", "noticia"),
        ChannelTopic.Crypto to listOf("crypto", "bitcoin", "binance", "coin", "btc"),
        ChannelTopic.War to listOf("zsu", "army", "military", "airforce", "defence", "defense", "genshtab"),
        ChannelTopic.Games to listOf("game", "igro", "igra", "gaming"),
        ChannelTopic.Sport to listOf("sport", "football", "futbol", "soccer", "formula1"),
        ChannelTopic.Humor to listOf("mem", "humor", "prikol"),
        ChannelTopic.Jobs to listOf("job", "vakans", "career", "rabot", "robot"),
        ChannelTopic.Tech to listOf("tech", "dev", "gadget", "program", "frontend", "cybersec", "kiberbez", "infosec"),
        ChannelTopic.Science to listOf("science", "nauka", "nauk"),
        ChannelTopic.Food to listOf("recipe", "recept", "food", "cook", "kitchen"),
        ChannelTopic.Travel to listOf("travel", "avia", "tour", "trip"),
        ChannelTopic.Deals to listOf("deal", "skidk", "promo", "kupon", "coupon", "discount", "sale"),
        ChannelTopic.Auto to listOf("auto", "avto", "cars", "mashina", "drive"),
        ChannelTopic.Health to listOf("psych", "health", "zdorov", "medic"),
        ChannelTopic.Culture to listOf("kino", "film", "movie", "music", "muzyk", "books", "culture", "theatre"),
        ChannelTopic.Lifestyle to listOf("fashion", "beauty", "style", "moda"),
    )

    /**
     * Cities and regions, for [ChannelTopic.Local]: a channel NAMED after a place (title or
     * username) that doesn't present itself as national or international.
     */
    const val places: String = """
        kyiv kiev київ києва києві київщин* киев* kharkiv харків* харьков* odesa odessa одес* lviv львів* львов*
        dnipro дніпр* днепр* zaporizhzhia запоріж* запорож* mykolaiv миколаїв* николаев* vinnytsia вінниц* винниц*
        poltava полтав* chernihiv черніг* чернигов* kherson херсон* zhytomyr житомир* rivne рівне ровно lutsk луцьк*
        ternopil тернопіл* uzhhorod ужгород* франків* chernivtsi чернівц* кропивниц* cherkasy черкас* кривий кривого
        sumy суми bucha буча ірпін* бровар*
        moscow москв* moskva petersburg петербург* питер* спб новосибир* екатеринбург* казан* minsk минск* мінськ*
        warszawa warsaw warszaw* krakow wroclaw gdansk poznan istanbul ankara izmir madrid barcelona sevilla valencia
        berlin munchen hamburg koln paris marseille lyon london manchester milano roma napoli torino lisboa porto
        jakarta surabaya bandung tehran تهران مشهد اصفهان riyadh الریاض dubai دبی cairo القاهره
        almaty алмат* tashkent ташкент* tbilisi тбілісі тбилиси
    """

    /** Words that mark a channel as national or international — they rule [ChannelTopic.Local] out. */
    const val wideScope: String = """
        ukraine україна україни україні україн* украин* russia россия росси* world світ світу світі мир мира global
        international worldwide europe europa spain espana deutschland germany france italia polska turkiye
        indonesia iran ایران
    """

    /** Words in a channel's name or about that say it covers a city or region. */
    const val localCues: String = """
        city місто міста місті області район* город города городе области районе oblast region regional
        ciudad stadt ville citta cidade miasto sehir kota شهر استان
    """
}
