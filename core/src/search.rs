//! Offline search: `search.bin` via mmap. An FST maps normalized words to hit lists;
//! each query word yields a dense score table over all entries (about 100 000, under 1 ms).

use crate::api::{Hit, LatLon, Open, Place, PlacesReq, SearchReq};
use crate::format::Node;
use crate::hours;
use bytemuck::{Pod, Zeroable};
use fst::{Automaton, IntoStreamer, Map, MapBuilder, Streamer};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::{io, path::Path, sync::LazyLock};
#[cfg(not(target_arch = "wasm32"))]
use std::fs::File;

pub const MAGIC: [u8; 8] = *b"LCFIND\0\x02";
/// `Entry::place` without a parent place.
pub const NONE: u32 = u32::MAX;
/// Marks a category instead of an entry in hit lists.
pub const KIND: u32 = 1 << 31;

/// Category and the words (en de es ca fr it pt nl pl tr) it is searched by. A `_`
/// joins what only counts together ("gare_routiere"). Index = `Entry::kind`.
pub const KINDS: &[(&str, &str)] = &[
    ("place", ""),
    ("street", ""),
    ("square", ""),
    ("beach", "strand badestrand badestelle sandstrand beach beaches playa playas platja platges plage plages spiaggia spiagge praia praias stranden zandstrand plaza plaze plaj kumsal"),
    ("bay", "bucht cala bay bahia badia baie baia calanque baai zatoka koy"),
    ("viewpoint", "aussichtspunkt aussicht ausblick aussichtsplattform mirador miradores miradors vistas viewpoint lookout view_point scenic_overlook point_de_vue belvedere punto_panoramico miradouro mirante ponto_de_vista uitkijkpunt uitzichtpunt punkt_widokowy taras_widokowy manzara_noktasi seyir_terasi"),
    ("peak", "berggipfel gipfel berg pico cima cim pic montana muntanya peak summit mountain sommet vetta cume szczyt zirve"),
    ("park", "park parks parkanlage grunanlage parque parc parco garten jardin jardines jardi garden jardim giardino ogrod"),
    ("nature_reserve", "naturschutzgebiet naturpark reserva_natural nature_reserve parque_natural parc_natural parco_naturale reserve_naturelle parc_naturel natuurreservaat rezerwat"),
    ("water", "see teich lago estany lake pond lac etang meer jezioro gol"),
    ("cafe", "cafe cafes kaffee kaffeehaus cafeteria coffee coffee_shop coffeehouse caffe caffetteria cafetaria koffie koffiebar koffiehuis kawiarnia kawa kafe kahve kahvehane salon_de_the"),
    ("restaurant", "restaurant restaurants restaurante restaurantes gaststatte essen comida menjar food comer lokal ristorante ristoranti trattoria osteria brasserie bistro bistrot eethuis restauracja restoran lokanta meson"),
    ("fast_food", "imbiss schnellimbiss fastfood fast_food comida_rapida pizza doner kebab burger snackbar friterie"),
    ("bar", "bar bars kneipe pub cerveceria biergarten taverna kroeg"),
    ("ice_cream", "eis eisdiele eisdielen eiscafe heladeria gelateria helado gelat gelats gelato ice_cream glacier gelataria gelado sorveteria ijssalon ijs lodziarnia lody dondurma dondurmaci"),
    ("bakery", "backerei backer bakery baker panaderia pasteleria forn forner horno konditorei pastisseria boulangerie patisserie panificio forno pasticceria padaria pastelaria bakkerij bakker piekarnia cukiernia firin pastane"),
    ("supermarket", "supermarkt supermercado supermercat supermarket supermarche lebensmittel groceries grocery epicerie supermercato alimentari minimercado kruidenier sklep_spozywczy market bakkal"),
    ("market", "markt wochenmarkt markthalle mercado mercat market marche mercato targ pazar"),
    ("fuel", "tankstelle tanken benzin gasolinera gasolineres gas_station petrol_station fuel estacion_de_servicio estacio_de_servei station_service pompe_a_essence essence distributore benzinaio stazione_di_servizio posto_de_gasolina posto_de_combustivel gasolina tankstation benzinestation stacja_paliw stacja_benzynowa benzyna benzinlik akaryakit"),
    ("charging", "ladesaule ladestation ladepunkt charger charging charging_station charge_point cargador punto_de_carga estacion_de_carga carregador punt_de_carrega borne_de_recharge colonnina colonnina_di_ricarica stazione_di_ricarica posto_de_carregamento laadpaal laadpunt laadstation ladowarka stacja_ladowania sarj_istasyonu coche_electrico cotxe_electric electric_car e_auto voiture_electrique auto_elettrica carro_eletrico elektrische_auto samochod_elektryczny elektrikli_arac"),
    ("parking", "parkplatz parkhaus parken parking car_park aparcamiento estacionamiento aparcament stationnement parcheggio autorimessa estacionamento parkeerplaats parkeergarage parkowanie otopark"),
    ("shop", "laden geschaft tienda botiga shop store magasin boutique negozio loja winkel sklep dukkan"),
    ("mall", "einkaufszentrum mall shopping_mall shopping_center centro_comercial centre_comercial centre_commercial centro_commerciale winkelcentrum galeria_handlowa avm"),
    ("bike_shop", "fahrradladen fahrradwerkstatt radladen bike_shop bicycle_shop tienda_de_bicicletas taller_de_bicicletas botiga_de_bicicletes magasin_de_velos velociste negozio_di_biciclette loja_de_bicicletas fietsenwinkel fietsenmaker sklep_rowerowy serwis_rowerowy bisikletci"),
    ("bike_rental", "fahrradverleih leihrad stadtrad bike_rental alquiler_de_bicicletas alquiler_bicicletas lloguer_de_bicicletes location_de_velos noleggio_bici aluguer_de_bicicletas fietsverhuur wypozyczalnia_rowerow bisiklet_kiralama"),
    ("station", "bahnhof haltestelle bhf station bahn sbahn ubahn estacion estacio tren metro train railway gare stazione estacao comboios dworzec gar istasyonu train_station railway_station estacion_de_tren estacio_de_tren gare_ferroviaire stazione_ferroviaria estacao_de_comboios dworzec_kolejowy tren_istasyonu bus_station gare_routiere gare_de_bus estacion_de_autobuses estacio_d'autobusos autostazione rodoviaria busstation dworzec_autobusowy otogar"),
    ("stop", "haltestelle bushaltestelle busbahnhof zob bus parada autobus stop tram bus_stop parada_de_autobus parada_d'autobus arret arret_de_bus fermata paragem halte bushalte przystanek durak otobus_duragi"),
    ("ferry", "fahre fahranleger anleger ferry terminal embarcadero transbordador landungsbrucke traghetto veerboot prom feribot vapur"),
    ("harbour", "hafen jachthafen yachthafen bootshafen puerto port deportivo marina harbour harbor nautico porto haven liman"),
    ("airport", "flughafen aeropuerto aeroport airport flugplatz aeroporto luchthaven lotnisko havalimani"),
    ("pharmacy", "apotheke farmacia pharmacy chemist drugstore pharmacie apotheek apteka eczane"),
    ("hospital", "krankenhaus klinik klinikum notaufnahme hospital clinica clinic urgencias urgencies hopital urgences ospedale pronto_soccorso ziekenhuis spoedeisende_hulp szpital hastane acil_servis"),
    ("doctor", "arzt arztin praxis zahnarzt medico metge dentista doctor dentist centro_de_salud centro_salud centre_de_salut medecin dentiste dokter tandarts lekarz dentysta doktor disci"),
    ("toilets", "toilette toiletten wc klo aseo aseos servicios lavabo lavabos banos toilet toilets restroom toilettes bagni gabinetti casa_de_banho banheiro toaleta tuvalet bano_publico banos_publicos aseo_publico aseos_publicos public_toilet public_toilets offentliche_toilette toilettes_publiques bagno_pubblico toaleta_publiczna"),
    ("drinking_water", "trinkwasser trinkbrunnen wasser agua potable aigua drinking water fuente font drinking_water eau_potable acqua_potabile fontanella agua_potavel drinkwater woda_pitna icme_suyu"),
    ("fountain", "brunnen springbrunnen fuente font fountain fontaine fontana fontein fontanna cesme"),
    ("museum", "museum museo museu ausstellung musee musea muzeum muze"),
    ("gallery", "galerie kunstgalerie galeria arte gallery kunst galleria galeri"),
    ("theatre", "theater teatro teatre theatre oper opera musical konzerthaus auditorio auditori teatr tiyatro"),
    ("cinema", "kino cine cinema bioscoop sinema"),
    ("church", "kirche kapelle dom iglesia esglesia ermita parroquia church chapel cathedral catedral kathedrale eglise chapelle cathedrale chiesa duomo igreja capela kerk kathedraal kosciol katedra kilise"),
    ("mosque", "moschee mezquita mesquita mosque mosquee moschea moskee meczet cami"),
    ("synagogue", "synagoge sinagoga synagogue synagoga sinagog"),
    ("castle", "burg schloss festung castillo castell castle fortress fort palacio palau palace chateau castello castelo kasteel zamek kale"),
    ("lighthouse", "leuchtturm faro far lighthouse phare farol vuurtoren latarnia deniz_feneri"),
    ("tower", "turm torre tower tour toren wieza kule"),
    ("ruins", "ruine ruinen ruinas ruines ruins ausgrabung yacimiento rovine ruiny harabe"),
    ("monument", "denkmal mahnmal monumento monument memorial pomnik anit"),
    ("art", "kunstwerk skulptur statue escultura estatua sculpture artwork mural statua standbeeld rzezba heykel"),
    ("attraction", "sehenswurdigkeit sehenswurdigkeiten atraccion turistica attraction sights ausflugsziel attrazione atracao bezienswaardigheid atrakcja"),
    ("zoo", "zoo tierpark wildpark zoologico aquarium acuario dierentuin hayvanat"),
    ("theme_park", "freizeitpark parque_de_atracciones parque_atracciones theme_park amusement_park parc_d'attractions parco_divertimenti pretpark lunapark"),
    ("cave", "hohle cueva cova cave grotte grotta gruta grot jaskinia magara"),
    ("cape", "kap cabo cap cape landzunge capo kaap przyladek burun"),
    ("island", "insel isla illa island ile isola ilha eiland wyspa ada"),
    ("spring", "quelle manantial font spring source sorgente nascente bron zrodlo kaynak"),
    ("waterfall", "wasserfall cascada salt waterfall cascade cascata cachoeira waterval wodospad selale"),
    ("bridge", "brucke puente pont bridge ponte brug most kopru"),
    ("playground", "spielplatz playground parque_infantil parc_infantil juegos aire_de_jeux parco_giochi speeltuin plac_zabaw cocuk_parki oyun_alani"),
    ("picnic", "picknick picknickplatz grillplatz merendero picnic picnic_area area_de_picnic pique-nique piquenique piknik"),
    ("swimming", "schwimmbad freibad hallenbad piscina piscinas swimming pool swimming_pool piscine zwembad basen plywalnia havuz"),
    ("sports", "sportplatz sporthalle stadion estadio polideportivo poliesportiu stadium sports gym fitness"),
    ("golf", "golfplatz golf campo"),
    ("cemetery", "friedhof cementerio cementeri cemetery cimetiere cimitero cemiterio begraafplaats cmentarz mezarlik"),
    ("hotel", "hotel hotels pension hostal unterkunft alojamiento guest_house albergo pensione pousada auberge otel pansiyon"),
    ("hostel", "hostel jugendherberge albergue youth_hostel ostello auberge_de_jeunesse jeugdherberg schronisko"),
    ("campsite", "campingplatz camping campsite zeltplatz campeggio terrain_de_camping kampeerterrein kamping pole_namiotowe kamp_alani"),
    ("tourist_info", "touristeninformation touristinfo information oficina turismo turisme tourist info office_de_tourisme"),
    ("townhall", "rathaus ayuntamiento ajuntament town_hall city_hall bezirksamt burgeramt mairie municipio comune camara_municipal gemeentehuis stadhuis ratusz belediye"),
    ("police", "polizei policia police wache polizia politie policja polis commissariat"),
    ("post", "post postamt correos correus post_office paketshop poste posta correios postkantoor poczta postane"),
    ("bank", "bank sparkasse banco banc geldautomat atm cajero cajero_automatico caixer distributeur banque bancomat banca multibanco caixa_automatico geldautomaat pinautomaat bankomat banka"),
    ("library", "bibliothek bucherhalle biblioteca library bucherei bibliotheque bibliotheek biblioteka kutuphane"),
    ("school", "schule gymnasium colegio escuela escola instituto institut school college ecole scuola szkola okul"),
    ("university", "universitat hochschule uni universidad university campus universite universita universidade universiteit uniwersytet"),
    ("kindergarten", "kindergarten kita guarderia nursery creche asilo przedszkole anaokulu"),
    ("embassy", "konsulat botschaft consulado embajada consulate embassy ambassade ambasciata embaixada ambasada konsulosluk"),
    ("bench", "bank sitzbank banco bench banc panchina lawka"),
    ("poi", ""),
];

/// Multi-word terms from `KINDS` in normal form, longest first.
static PHRASES: LazyLock<Vec<(Vec<String>, usize)>> = LazyLock::new(|| {
    let mut v: Vec<_> = KINDS
        .iter()
        .enumerate()
        .flat_map(|(k, (_, names))| names.split_whitespace().filter(|w| w.contains('_')).map(move |w| (words(w), k)))
        .collect();
    v.sort_by_key(|p| std::cmp::Reverse(p.0.len()));
    v
});

pub fn kind(name: &str) -> u8 {
    KINDS.iter().position(|k| k.0 == name).unwrap_or_else(|| panic!("category {name} missing")) as u8
}

/// Common trades without a category of their own, and how people ask for them (OSM value first).
const TRADES: &[(&str, &str)] = &[
    ("shop=books", "buchhandlung buchladen bucher bookshop bookstore libreria llibreria librairie livraria boekhandel ksiegarnia kitapci"),
    ("shop=hairdresser", "friseur friseursalon frisor hairdresser barber peluqueria perruqueria coiffeur parrucchiere cabeleireiro kapper fryzjer kuafor berber"),
    ("shop=hardware", "eisenwaren baumarkt hardware ferreteria quincaillerie ferramenta ferragens bouwmarkt hirdavatci"),
    ("shop=doityourself", "baumarkt ferreteria bricolaje bricolage doe-het-zelf"),
    ("shop=tobacco", "tabak tabakladen tobacco tobacconist estanco estanc tabac tabaccheria tabacaria tytoniowy tekel"),
    ("shop=clothes", "kleidung bekleidung clothes clothing ropa roba vetements abbigliamento roupa kleding odziez giyim"),
    ("shop=shoes", "schuhe schuhladen shoes zapateria sabateria chaussures calzature sapataria schoenen obuwniczy ayakkabi"),
    ("shop=optician", "optiker optician optica opticien ottico oculista optyk gozlukcu"),
    ("shop=florist", "blumen blumenladen florist floristeria fleuriste fiorista florista bloemist kwiaciarnia cicekci"),
    ("shop=butcher", "metzger metzgerei fleischer fleischerei fleischhauer schlachter schlachterei butcher butchers carniceria carnicerias carnisseria charcuteria boucherie macelleria talho slager rzeznik kasap"),
    ("shop=greengrocer", "gemuseladen obsthandler greengrocer fruteria verduleria primeur fruttivendolo frutaria groenteboer warzywniak manav"),
    ("shop=chemist", "drogerie drogeriemarkt drogueria drogheria drogaria drogisterij drogeria"),
    ("shop=kiosk", "kiosk kiosco quiosco quiosc kiosque edicola quiosque bufe"),
    ("shop=laundry", "waschsalon wascherei laundry laundromat lavanderia bugaderia laverie lavandaria wasserette pralnia camasirhane"),
    ("shop=electronics", "elektronik elektroladen elektronikladen electronics electronica electrodomesticos elettronica eletronica elektronica elektronika"),
    ("shop=mobile_phone", "handy handyladen handyshop moviles telefonia telephonie telefoonwinkel"),
    ("shop=furniture", "mobel mobelhaus furniture muebles mobles meubles mobili moveis meubels meble mobilya"),
    ("shop=toys", "spielzeug spielwaren spielzeugladen toys jugueteria joguines jouets giocattoli brinquedos speelgoed zabawki oyuncakci"),
    ("shop=pet", "tierhandlung zoohandlung tierbedarf petshop mascotas mascotes animalerie dierenwinkel zoologiczny petsop"),
    ("shop=jewelry", "juwelier schmuck jewelry jeweller jeweler joyeria joieria bijouterie gioielleria joalharia jubiler kuyumcu"),
    ("shop=stationery", "schreibwaren stationery papeleria papereria papeterie cartoleria papelaria papiernia kirtasiye"),
    ("shop=seafood", "fischladen fischhandler fischgeschaft fishmonger pescaderia peixateria poissonnerie pescheria peixaria viswinkel rybny balikci"),
    ("shop=alcohol", "getrankemarkt spirituosen liquor licoreria"),
    ("shop=wine", "weinladen weinhandlung vinoteca bodega enoteca wijnwinkel sarapci"),
    ("shop=gift", "geschenke geschenkeladen souvenirs gifts regalos regals cadeaux regali presentes cadeaus prezenty hediyelik"),
    ("shop=beauty", "kosmetik kosmetikstudio nagelstudio beauty estetica cosmetica esthetique estetista schoonheidssalon kosmetyczka guzellik"),
    ("shop=sports", "sportgeschaft sportladen deportes esports"),
    ("shop=travel_agency", "reiseburo reisbureau"),
    ("office=travel_agent", "reiseburo reisbureau"),
    ("shop=car_repair", "autowerkstatt werkstatt garage mechanic taller tallers garagiste officina oficina autogarage warsztat tamirci"),
    ("shop=tailor", "schneider schneiderei anderungsschneiderei tailor sastre modista tailleur sarto alfaiate kleermaker krawiec terzi"),
    ("craft=tailor", "schneider schneiderei anderungsschneiderei tailor sastre modista tailleur sarto alfaiate kleermaker krawiec terzi"),
    ("shop=locksmith", "schlusseldienst locksmith cerrajero cerrajeria manya serrurier serralheiro slotenmaker slusarz cilingir"),
    ("craft=locksmith", "schlusseldienst locksmith cerrajero cerrajeria manya serrurier serralheiro slotenmaker slusarz cilingir"),
    ("amenity=car_wash", "autowasche waschanlage waschstrasse lavadero rentacotxes autolavaggio autowasstraat myjnia"),
    ("amenity=car_rental", "autovermietung mietwagen autonoleggio autoverhuur"),
    ("amenity=veterinary", "tierarzt veterinary vet veterinario veterinari veterinaire dierenarts weterynarz veteriner"),
];
/// Word in normal form → OSM values.
static TRADE: LazyLock<HashMap<String, Vec<&str>>> = LazyLock::new(|| {
    let mut map: HashMap<String, Vec<&str>> = HashMap::new();
    for (tag, names) in TRADES {
        for w in words(names) {
            map.entry(w).or_default().push(tag);
        }
    }
    map
});

/// Equivalent words in names. The packer files every name under all forms.
/// The first `TYPES` groups are generic words and count little when comparing.
pub const SAME: &[&str] = &[
    "carrer calle c cl street",
    "avinguda avenida avda av avd avenue",
    "platz plaza placa pl plz pza",
    "passeig paseo pso pg promenade",
    "cami camino cno",
    "carretera ctra crta",
    "str",
    "urbanitzacio urbanizacion urb",
    "partida pda ptda",
    "passatge pasaje ptge pje",
    "travessera travessia travesia trv",
    // normal words from here on
    "sant san santo sankt st saint",
    "santa sta",
    "hbf hauptbahnhof",
    "bhf bahnhof",
    "zob busbahnhof",
    "alacant alicante",
    "xabia javea",
    "calp calpe",
    "port puerto",
    "platja playa",
    "major mayor",
    "nou nuevo nueva nova",
    "vell viejo vella vieja",
    "castell castillo",
    "esglesia iglesia",
    "font fuente",
    "riu rio",
    "torre torres",
    "barranc barranco",
    "cap cabo",
    "cova cueva",
    "far faro",
    "mercat mercado",
    "museu museo",
    "estacio estacion",
    "parc parque",
    "jardi jardin",
    "platges playas",
    "doctor dr",
    "professor prof",
    "general gral gen",
];
const TYPES: usize = 11;
const TYPE_WEIGHT: f32 = 0.35;

/// Filler words: need not occur.
const STOP: &str = "de del della la el els l d les los las lo dels en i y e a al s u der die das den dem des am an im in \
    zu zum zur und the of at to und auf bei vom von nahe nah nahes near nearby me cerca mi prop nr no n num numero \
    hausnummer nachste nachster nachstes nearest";

/// What a whole sentence wraps around the thing itself: "Ich möchte eine Bäckerei in … suchen". Per language as in `KINDS`.
/// Only used when the words as typed do not all fit, so that names made of them stay findable.
static ASK: LazyLock<HashSet<String>> = LazyLock::new(|| {
    words(
        "ich wir mir uns mich mochte mochten will wollen wurde gern gerne suche suchen such finde finden find zeig zeige zeigen \
        brauche brauchen wo ist sind gibt es gibts gebe kann konnen man bitte ein eine einen einem einer eines hier irgendwo der nahe umgebung \
        gehen fahren kaufen bring bringe fuhre nach hin wohin mal eigentlich welche welcher welches gute guten gutes guter naheste \
        i we us want would like need looking look for search show where is are there any can could please some a an with good get go take around here \
        quiero queremos quisiera busco buscar busca encontrar encuentra necesito donde hay esta estan un una unos unas por favor para muestrame ir llevame aqui algun alguna \
        vull busca cerco cercar trobar necessito hi ha son sisplau porta'm aqui \
        je nous veux voudrais cherche chercher trouver trouve besoin ou est sont y a t il un une des du dans pres s'il vous plait montre moi aller ici \
        voglio vorrei cerca cercare trovare trova bisogno dove sono c'e ci uno per favore mostrami andare qui vicino nel nella nei di \
        quero queria procuro procurar encontre preciso onde fica ha um uma uns umas no na nos nas do da perto favor mostre \
        ik wij wil graag zoek zoeken vind vinden waar zijn er een het van naar dichtbij alstublieft laat zien hier \
        chce chcialbym chcialabym szukam szukac znajdz znalezc potrzebuje gdzie jest sa w we na blisko prosze pokaz jakis jakas tutaj \
        istiyorum ariyorum ara bul bulmak nerede var mi bir icin lutfen goster bana yakin yakinda burada",
    )
    .into_iter()
    .collect()
});

fn is_stop(w: &str) -> bool {
    STOP.split_ascii_whitespace().any(|s| s == w)
}
/// Normal form → number of the group in `SAME`.
static GROUP: LazyLock<HashMap<String, usize>> =
    LazyLock::new(|| SAME.iter().enumerate().flat_map(|(i, g)| words(g).into_iter().map(move |w| (w, i))).collect());
fn is_type(w: &str) -> bool {
    GROUP.get(w).is_some_and(|g| *g < TYPES)
}
/// Counts fully when comparing.
pub fn is_core(w: &str) -> bool {
    !is_stop(w) && !is_type(w)
}

/// Splits into comparable words: lower case, no accents, `ß`=`ss`, `ü`=`ue`=`u`, `…straße`=`…str`.
/// The start of a word always gives the start of its normal form (needed while typing).
pub fn words(s: &str) -> Vec<String> {
    let mut out = vec![String::new()];
    for c in s.chars().flat_map(char::to_lowercase) {
        let w = out.last_mut().expect("never empty");
        let base = match c {
            'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' | 'ā' | 'ă' | 'ą' => 'a',
            'ç' | 'ć' | 'č' => 'c',
            'è' | 'é' | 'ê' | 'ë' | 'ē' | 'ę' | 'ě' => 'e',
            'ì' | 'í' | 'î' | 'ï' | 'ı' => 'i',
            'ñ' | 'ń' | 'ň' => 'n',
            'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'ø' | 'ő' => 'o',
            'ù' | 'ú' | 'û' | 'ü' | 'ū' | 'ů' | 'ű' => 'u',
            'ş' | 'š' | 'ś' | 'ș' => 's',
            'ł' => 'l',
            'ž' | 'ź' | 'ż' => 'z',
            'ğ' => 'g',
            'ý' => 'y',
            'ß' => {
                w.push_str("ss");
                continue;
            }
            '·' | '\u{300}'..='\u{36f}' => continue,
            c => c,
        };
        if !base.is_alphanumeric() {
            if !w.is_empty() {
                out.push(String::new());
            }
        } else if !(base == 'e' && w.ends_with(['a', 'o', 'u'])) {
            w.push(base);
        }
    }
    out.retain(|w| !w.is_empty());
    for w in &mut out {
        // With the most common typos: the ending is long and would else add up to three errors.
        for end in ["strasse", "strase", "strsse", "srtasse", "stasse", "strass", "stras", "stra"] {
            if w.ends_with(end) {
                w.truncate(w.len() - end.len());
                w.push_str("str");
                break;
            }
        }
    }
    out
}

/// All words a name is found by.
pub fn index_words(name: &str) -> Vec<String> {
    let mut out = words(name);
    for w in out.clone() {
        if w.ends_with("str") && w.len() > 3 {
            out.push("str".into());
        }
        if let Some(g) = GROUP.get(&w) {
            out.extend(words(SAME[*g]));
        }
    }
    out.sort();
    out.dedup();
    out
}

/// House number with letter (0 = none): `7`, `7a`.
pub fn house_number(w: &str) -> Option<(u16, u8)> {
    let digits = w.trim_end_matches(|c: char| c.is_ascii_lowercase());
    let sfx = &w.as_bytes()[digits.len()..];
    if digits.is_empty() || digits.len() > 4 || sfx.len() > 1 || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    Some((digits.parse().ok()?, sfx.first().copied().unwrap_or(0)))
}

const PLUS: &str = "23456789CFGHJMPQRVWX";

/// "RJRP+QP Dénia", the short form Google Maps copies → the code without its first 2 or 4 digits, and the town it is
/// near (empty if none is named).
pub fn short_code(q: &str) -> Option<(&str, &str)> {
    let q = q.trim();
    let (code, rest) = q.split_once(|c: char| c.is_whitespace() || c == ',').unwrap_or((q, ""));
    let (head, tail) = code.split_once('+')?;
    let digits = head.chars().chain(tail.chars()).all(|c| PLUS.contains(c.to_ascii_uppercase()));
    let town = rest.split(',').map(str::trim).find(|s| !s.is_empty()).unwrap_or("");
    (matches!(head.len(), 4 | 6) && (2..=7).contains(&tail.len()) && digits).then_some((code, town))
}

/// The place nearest to `near` whose full plus code ends in `code` ("recover nearest" of Open Location Code).
pub fn recover(code: &str, near: LatLon) -> Option<LatLon> {
    let missing = 8usize.checked_sub(code.find('+')?)?;
    // The side of the area the missing digits name, in degrees: 20 for two of them, 1 for four.
    let cell = 20f64.powi(2 - missing as i32 / 2);
    let near = [near[0].clamp(-90.0, 89.999_999), (near[1] + 180.0).rem_euclid(360.0) - 180.0];
    let mut full = String::new();
    for i in 0..missing / 2 {
        let size = 20.0 / 20f64.powi(i as i32);
        for v in [near[0] + 90.0, near[1] + 180.0] {
            full.push(PLUS.as_bytes()[(v / size) as usize % 20] as char);
        }
    }
    full.push_str(code);
    let [mut lat, mut lon] = plus_code(&full)?;
    // The neighbouring area may hold a closer one.
    if near[0] + cell / 2.0 < lat && lat - cell >= -90.0 {
        lat -= cell;
    } else if near[0] - cell / 2.0 > lat && lat + cell <= 90.0 {
        lat += cell;
    }
    if near[1] + cell / 2.0 < lon {
        lon -= cell;
    } else if near[1] - cell / 2.0 > lon {
        lon += cell;
    }
    Some([lat, (lon + 180.0).rem_euclid(360.0) - 180.0])
}

/// Full plus code such as "8FWH4HX8+QR" → the middle of its area. Short ones need a town: `short_code`.
fn plus_code(q: &str) -> Option<LatLon> {
    let (head, tail) = q.split_once('+')?;
    if head.len() != 8 || !(2..=7).contains(&tail.len()) {
        return None;
    }
    let digits: Vec<f64> = head.chars().chain(tail.chars())
        .map(|c| PLUS.find(c.to_ascii_uppercase()).map(|i| i as f64)).collect::<Option<_>>()?;
    let (mut lat, mut lon, mut size) = (-90.0, -180.0, 20.0);
    for pair in digits[..10].chunks(2) {
        lat += pair[0] * size;
        lon += pair[1] * size;
        size /= 20.0;
    }
    // Ten digits give a square, each further one a cell of its 5 rows and 4 columns.
    let (mut high, mut wide) = (size * 20.0, size * 20.0);
    for d in &digits[10..] {
        (high, wide) = (high / 5.0, wide / 4.0);
        lat += (d / 4.0).floor() * high;
        lon += d % 4.0 * wide;
    }
    let (lat, lon) = (lat + high / 2.0, lon + wide / 2.0);
    (lat < 90.0 && lon < 180.0).then_some([lat, lon])
}

/// "38.8408, 0.1057", "38,8408; 0,1057", "38°50'27"N 0°6'20"E", "lat 38.8408 lon 0.1057" or a full plus code
/// → [latitude, longitude]. `O` means east.
/// Each half needs decimals, a degree sign or a compass direction: "Calle 5 10" is not a point.
pub fn coordinate(q: &str) -> Option<LatLon> {
    if q.len() > 80 {
        return None;
    }
    if let Some(at) = plus_code(q.trim()) {
        return Some(at);
    }
    let low = q.to_lowercase();
    // Longest first, or "itude" would be left over.
    let place = |names: &[&'static str]| names.iter().find_map(|n| low.find(n).map(|i| (i, *n)));
    if let (Some((a, lat)), Some((b, lon))) = (place(&["latitude", "lat"]), place(&["longitude", "long", "lng", "lon"])) {
        let mut both = low.clone();
        if b < a {
            // Latitude first, before anything is read. The labels stand in front of their numbers or behind them.
            let edge = |c: char| c.is_whitespace() || ",;/.()[]".contains(c);
            let (x, y) = low.split_at(if low[..b].trim_matches(edge).is_empty() { a } else { b + lon.len() });
            both = format!("{} {}", y.trim_matches(edge), x.trim_matches(edge));
        }
        return coordinate(&both.replacen(lat, " ", 1).replacen(lon, " ", 1).replace([':', '='], " "));
    }
    let q = q.trim().trim_end_matches('.').trim_matches(['(', ')', '[', ']']);
    // With a dot in the text commas separate, without one they are decimal marks.
    let dot = q.contains('.');
    let s: Vec<char> = q
        .replace("''", "\"")
        .chars()
        .map(|c| match c {
            '′' | '’' | '‘' | '´' => '\'',
            '″' | '“' | '”' => '"',
            '−' | '–' => '-',
            'º' | '˚' => '°',
            c => c.to_ascii_uppercase(),
        })
        .collect();
    let is = |i: usize, f: &dyn Fn(char) -> bool| s.get(i).is_some_and(|&c| f(c));
    let skip = |i: &mut usize, seps: bool| {
        while is(*i, &|c| c.is_whitespace() || seps && matches!(c, ',' | ';' | '/')) {
            *i += 1;
        }
    };
    let eat = |i: &mut usize, want: char| {
        let hit = is(*i, &|c| c == want);
        *i += usize::from(hit);
        hit
    };
    let number = |i: &mut usize| -> Option<(f64, bool)> {
        let mut text = String::new();
        let mut fraction = false;
        loop {
            if is(*i, &|c| c.is_ascii_digit()) {
                text.push(s[*i]);
            } else if !fraction && !text.is_empty() && is(*i, &|c| c == '.' || c == ',' && !dot) && is(*i + 1, &|c| c.is_ascii_digit()) {
                text.push('.');
                fraction = true;
            } else {
                break;
            }
            *i += 1;
        }
        Some((text.parse().ok()?, fraction))
    };
    let side = |i: &mut usize| {
        let c = s.get(*i).copied().filter(|c| "NSEWO".contains(*c))?;
        *i += 1;
        Some(c)
    };
    // One half: (degrees, compass direction).
    let half = |i: &mut usize| -> Option<(f64, Option<char>)> {
        skip(i, true);
        let mut dir = side(i);
        skip(i, false);
        let minus = eat(i, '-');
        let (mut v, mut marked) = number(i)?;
        skip(i, false);
        if eat(i, '°') {
            marked = true;
            for (mark, per_degree) in [('\'', 60.0), ('"', 3600.0)] {
                let mut j = *i;
                skip(&mut j, false);
                if let Some((part, _)) = number(&mut j)
                    // "N 50° 33.277": with a compass direction the mark of the minutes may lack.
                    && (eat(&mut j, mark) || mark == '\'' && !is(j, &|c| c == '°') && (dir.is_some() || is(j + 1, &|c| "NSEWO".contains(c))))
                {
                    if part >= 60.0 {
                        return None;
                    }
                    v += part / per_degree;
                    *i = j;
                }
            }
        }
        if dir.is_none() {
            skip(i, false);
            dir = side(i);
        }
        let negative = matches!(dir, Some('S' | 'W'));
        if !marked && dir.is_none() || minus && dir.is_some() {
            return None;
        }
        Some((if minus || negative { -v } else { v }, dir))
    };
    let mut i = 0;
    let (a, b) = (half(&mut i)?, half(&mut i)?);
    skip(&mut i, true);
    let north = |d: Option<char>| d.map(|c| matches!(c, 'N' | 'S'));
    let (x, y) = (north(a.1), north(b.1));
    if i != s.len() || x.is_some() && x == y {
        return None;
    }
    let (lat, lon) = if x == Some(false) || y == Some(true) { (b.0, a.0) } else { (a.0, b.0) };
    (lat.abs() <= 90.0 && lon.abs() <= 180.0).then_some([lat, lon])
}

/// Of "12-14" the first house number counts.
fn drop_range(q: &str) -> String {
    let mut parts = q.split(['-', '–']);
    let mut out = parts.next().unwrap_or_default().to_string();
    for part in parts {
        let rest = part.trim_start();
        if out.trim_end().ends_with(|c: char| c.is_ascii_digit()) && rest.starts_with(|c: char| c.is_ascii_digit()) {
            out.push(' ');
            out.push_str(rest.trim_start_matches(|c: char| c.is_ascii_digit()));
        } else {
            out.push('-');
            out.push_str(part);
        }
    }
    out
}

/// Brands whose pieces alone say nothing, as one word: "A.T.U", "C&A", "Mc Donalds". And the letters if it was spelled.
fn brand(q: &[String]) -> Option<(Vec<String>, String)> {
    let letter = |w: &String| w.len() == 1 && w.bytes().all(|b| b.is_ascii_lowercase());
    let mut out = q.to_vec();
    if let Some(i) = q.windows(2).position(|w| letter(&w[0]) && letter(&w[1])) {
        let n = q[i..].iter().take_while(|w| letter(w)).count();
        let whole = q[i..i + n].concat();
        out.splice(i..i + n, [whole.clone()]);
        return Some((out, whole));
    }
    let i = q.iter().position(|w| w == "mc").filter(|i| i + 1 < q.len())?;
    let rest = out.remove(i + 1);
    out[i].push_str(&rest);
    Some((out, String::new()))
}

/// "10 D", "10/D" → "10d"; "10 bis" and "10bis" → "10" (the data has no such suffix).
fn join_numbers(q: &mut Vec<String>) {
    let mut i = 0;
    while i < q.len() {
        let extra = |w: &str| w == "bis" || w == "ter";
        if let Some(n) = ["bis", "ter"].iter().find_map(|x| q[i].strip_suffix(x)).filter(|n| !n.is_empty() && n.bytes().all(|b| b.is_ascii_digit())) {
            q[i] = n.into();
        }
        if let Some((_, sfx)) = house_number(&q[i]) {
            if q.get(i + 1).is_some_and(|w| extra(w)) {
                q.remove(i + 1);
            } else if sfx == 0 && q.get(i + 1).is_some_and(|w| w.len() == 1 && w.bytes().all(|b| b.is_ascii_lowercase())) {
                let letter = q.remove(i + 1);
                q[i].push_str(&letter);
            }
        }
        i += 1;
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Entry {
    pub lat: i32,
    pub lon: i32,
    /// Offsets into `strings`, 0 = empty.
    pub name: u32,
    pub area: u32,
    /// Entry of the surrounding place, `NONE` = none.
    pub place: u32,
    /// Start in `points` and `houses`; the end is the start at the next entry.
    pub points: u32,
    pub houses: u32,
    pub kind: u8,
    /// Importance 0..=255.
    pub rank: u8,
    /// Number of words needed for a full match.
    pub words: u8,
    pub _pad: u8,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct House {
    pub lat: i32,
    pub lon: i32,
    pub num: u16,
    /// ASCII letter or 0.
    pub sfx: u8,
    pub _pad: u8,
}

/// Details of a place, ascending by `entry`. Texts are offsets into `strings`.
#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Debug, Default, PartialEq)]
pub struct Info {
    pub entry: u32,
    pub sub: u32,
    pub addr: u32,
    pub brand: u32,
    pub hours: u32,
    pub phone: u32,
    pub web: u32,
    /// 0 unknown, else index into `WHEELCHAIR`.
    pub wheelchair: u8,
    pub _pad: [u8; 3],
}
pub const WHEELCHAIR: [&str; 4] = ["", "yes", "limited", "no"];

const SECS: usize = 7;
const HEAD: usize = 8 + SECS * 16;

/// Content in memory, the way the packer writes it.
#[derive(Default)]
pub struct Raw {
    /// Without a closing entry; `points`/`houses` ascending.
    pub entries: Vec<Entry>,
    /// Points along the streets, at most about 30 m apart.
    pub points: Vec<Node>,
    /// Sorted by number per street.
    pub houses: Vec<House>,
    /// u16 length + UTF-8, offset 0 reserved (as `format::Raw::strings`).
    pub strings: Vec<u8>,
    pub words: BTreeMap<String, Vec<u32>>,
    pub infos: Vec<Info>,
}

impl Raw {
    pub fn to_bytes(&self) -> Vec<u8> {
        let mut entries = self.entries.clone();
        entries.push(Entry { points: self.points.len() as u32, houses: self.houses.len() as u32, ..Entry::default() });
        let mut words = self.words.clone();
        for (k, (_, names)) in KINDS.iter().enumerate() {
            for w in names.split_whitespace().filter(|w| !w.contains('_')).flat_map(self::words) {
                words.entry(w).or_default().push(k as u32 | KIND);
            }
        }
        let mut posts: Vec<u32> = vec![];
        let mut map = MapBuilder::memory();
        for (w, list) in &mut words {
            list.sort_unstable();
            list.dedup();
            map.insert(w, (posts.len() as u64) << 32 | list.len() as u64).expect("BTreeMap is sorted");
            posts.extend(&*list);
        }
        let map = map.into_inner().expect("writing to memory");
        let secs: [&[u8]; SECS] = [
            &map,
            bytemuck::cast_slice(&posts),
            bytemuck::cast_slice(&entries),
            bytemuck::cast_slice(&self.points),
            bytemuck::cast_slice(&self.houses),
            &self.strings,
            bytemuck::cast_slice(&self.infos),
        ];
        let mut out = MAGIC.to_vec();
        let mut at = HEAD;
        for s in secs {
            at = at.next_multiple_of(8);
            out.extend((at as u64).to_le_bytes());
            out.extend((s.len() as u64).to_le_bytes());
            at += s.len();
        }
        for s in secs {
            out.resize(out.len().next_multiple_of(8), 0);
            out.extend(s);
        }
        out
    }
}

pub struct Search {
    data: SearchBytes,
    secs: [(usize, usize); SECS],
}

enum SearchBytes {
    #[cfg(not(target_arch = "wasm32"))]
    Map(memmap2::Mmap),
    Mem(Vec<u64>, usize),
}
impl SearchBytes {
    fn get(&self) -> &[u8] {
        match self {
            #[cfg(not(target_arch = "wasm32"))]
            Self::Map(data) => data,
            Self::Mem(data, len) => &bytemuck::cast_slice(data)[..*len],
        }
    }
}

/// Points per query word.
struct Scores {
    name: Vec<f32>,
    kind: [f32; KINDS.len()],
    /// Entries whose OSM kind the word means; empty if it names none.
    trade: Vec<bool>,
    weight: f32,
    /// Need not occur (filler word, number).
    optional: bool,
}

impl Search {
    pub fn open(path: &Path) -> io::Result<Search> {
        #[cfg(not(target_arch = "wasm32"))]
        {
        // SAFETY: region files are only replaced as a whole (renamed), never changed while in use.
        let data = unsafe { memmap2::Mmap::map(&File::open(path)?)? };
        Self::from(SearchBytes::Map(data))
        }
        #[cfg(target_arch = "wasm32")]
        {
            let _ = path;
            Err(io::Error::new(io::ErrorKind::Unsupported, "file access is not available on wasm32"))
        }
    }

    /// Loads a search file from bytes and aligns the POD sections safely.
    pub fn from_bytes(bytes: &[u8]) -> io::Result<Search> {
        let mut data = vec![0u64; bytes.len().div_ceil(8)];
        bytemuck::cast_slice_mut(&mut data)[..bytes.len()].copy_from_slice(bytes);
        Self::from(SearchBytes::Mem(data, bytes.len()))
    }

    fn from(data: SearchBytes) -> io::Result<Search> {
        let bad = |m: &str| io::Error::new(io::ErrorKind::InvalidData, format!("Suchdatei: {m}"));
        let bytes = data.get();
        if bytes.len() < HEAD || bytes[..8] != MAGIC {
            return Err(bad("wrong header or other version"));
        }
        let mut secs = [(0, 0); SECS];
        let sizes = [1, 4, size_of::<Entry>(), 8, size_of::<House>(), 1, size_of::<Info>()];
        for (i, s) in secs.iter_mut().enumerate() {
            let num = |at: usize| u64::from_le_bytes(bytes[at..at + 8].try_into().expect("8 bytes")) as usize;
            let (off, len) = (num(8 + i * 16), num(16 + i * 16));
            let end = off.checked_add(len).ok_or_else(|| bad("section too large"))?;
            if off % 8 != 0 || end > bytes.len() || len % sizes[i] != 0 {
                return Err(bad("section outside the file"));
            }
            *s = (off, end);
        }
        let s = Search { data, secs };
        // The checksum protects against crashes while walking a damaged FST.
        s.map().and_then(|m| m.as_fst().verify()).map_err(|_| bad("word list"))?;
        let e = s.entries_raw();
        if e.is_empty()
            || !e.is_sorted_by_key(|e| e.points)
            || !e.is_sorted_by_key(|e| e.houses)
            || e[e.len() - 1].points as usize != s.points().len()
            || e[e.len() - 1].houses as usize != s.houses().len()
            || e.iter().any(|e| e.kind as usize >= KINDS.len())
        {
            return Err(bad("entries"));
        }
        let i = s.infos();
        if !i.is_sorted_by_key(|i| i.entry) || i.last().is_some_and(|i| i.entry as usize >= e.len() - 1) {
            return Err(bad("details"));
        }
        Ok(s)
    }

    fn sec<T: Pod>(&self, i: usize) -> &[T] {
        let (a, b) = self.secs[i];
        bytemuck::cast_slice(&self.data.get()[a..b])
    }
    fn map(&self) -> Result<Map<&[u8]>, fst::Error> {
        Map::new(self.sec::<u8>(0))
    }
    fn posts(&self) -> &[u32] {
        self.sec(1)
    }
    fn entries_raw(&self) -> &[Entry] {
        self.sec(2)
    }
    fn points(&self) -> &[Node] {
        self.sec(3)
    }
    fn houses(&self) -> &[House] {
        self.sec(4)
    }
    fn infos(&self) -> &[Info] {
        self.sec(6)
    }
    fn info(&self, entry: usize) -> Option<&Info> {
        let i = self.infos();
        i.binary_search_by_key(&(entry as u32), |i| i.entry).ok().map(|k| &i[k])
    }
    pub fn entries(&self) -> &[Entry] {
        let e = self.entries_raw();
        &e[..e.len() - 1]
    }
    pub fn entry(&self, i: usize) -> Hit {
        self.hit(&self.entries()[i], None)
    }
    fn string(&self, at: u32) -> &str {
        let (s, at) = (self.sec::<u8>(5), at as usize);
        let Some(len) = s.get(at..at + 2) else { return "" };
        let len = u16::from_le_bytes([len[0], len[1]]) as usize;
        s.get(at + 2..at + 2 + len).and_then(|b| std::str::from_utf8(b).ok()).unwrap_or("")
    }

    /// The entries of a word, ascending; `v` is its value in the map.
    fn list(&self, v: u64) -> &[u32] {
        let (at, n) = ((v >> 32) as usize, v as u32 as usize);
        self.posts().get(at..at + n).unwrap_or_default()
    }

    /// All words of the file that match `q`, with quality 0..=1.
    fn lookup(&self, q: &str, last: bool, fuzzy: bool, mut each: impl FnMut(&[u32], f32)) {
        let Ok(map) = self.map() else { return };
        let exact = map.get(q);
        if let Some(v) = exact {
            // A single letter is almost always a word just begun.
            each(self.list(v), if last && q.len() == 1 { 0.75 } else { 1.0 });
        }
        let mut s = map.search(fst::automaton::Str::new(q).starts_with()).into_stream();
        while let Some((k, v)) = s.next() {
            if k.len() > q.len() {
                let full = q.len() as f32 / k.len() as f32;
                each(self.list(v), if last { 0.72 + 0.2 * full } else { 0.55 + 0.3 * full });
            }
        }
        let max = match q.chars().count() {
            0..4 => 0,
            4..8 => 1,
            _ if exact.is_some() => 1,
            _ => 2,
        };
        // "Ohlsdorfer Friedhof" is called "Friedhof Ohlsdorf" in the data.
        if let Some(v) = q.strip_suffix("er").filter(|w| w.len() > 4).and_then(|w| map.get(w)) {
            each(self.list(v), 0.9);
        }
        // "McDonalds" is written "McDonald's". A word the map knows itself is no slip: "Carrer Pescadors" is not "Carrer Pescador".
        if let Some(v) = q.strip_suffix('s').filter(|w| w.len() > 4).and_then(|w| map.get(w)) {
            if exact.is_none() {
                each(self.list(v), 0.97);
            } else if let Some(s) = map.get("s") {
                let s = self.list(s);
                let named: Vec<u32> = self.list(v).iter().filter(|i| s.binary_search(i).is_ok()).copied().collect();
                each(&named, 0.97);
            }
        }
        if !fuzzy || max == 0 || q.bytes().any(|b| b.is_ascii_digit()) {
            return;
        }
        let mut s = map.search_with_state(Typo { q: q.as_bytes(), max, prefix: last }).into_stream();
        while let Some((k, v, state)) = s.next() {
            let d = state.dist(last, q.len().min(LEN - 1));
            if d > 0 && d <= max {
                let full = q.len().min(k.len()) as f32 / k.len().max(q.len()) as f32;
                each(self.list(v), 0.55 + 0.2 * full - 0.12 * d as f32);
            }
        }
    }

    fn begins(&self, w: &str) -> bool {
        self.map().is_ok_and(|m| m.search(fst::automaton::Str::new(w).starts_with()).into_stream().next().is_some())
    }

    pub fn find(&self, req: &SearchReq) -> Vec<Hit> {
        self.find_scored(req).into_iter().map(|h| h.1).collect()
    }

    /// Like `find`, with the points of each hit: several regions are merged by them.
    pub(crate) fn find_scored(&self, req: &SearchReq) -> Vec<(f32, Hit)> {
        let q = words(&drop_range(&req.q));
        // No name begins like "mcmutual": then "MC Mutual" is two words, and "mutual" alone would pass as a typo of it.
        let known = |w: &String| !w.starts_with("mc") || self.begins(w.strip_suffix('s').unwrap_or(w));
        if let Some((whole, initials)) = brand(&q).filter(|(whole, initials)| !initials.is_empty() || whole.iter().all(known)) {
            let meant = self.find_words(req, whole, &initials);
            if meant.first().is_some_and(|h| !h.1.partial) {
                return meant;
            }
        }
        let typed = self.find_words(req, q.clone(), "");
        if typed.first().is_some_and(|h| !h.1.partial) {
            return typed;
        }
        let mut thing: Vec<String> = q.iter().filter(|w| !ASK.contains(*w)).cloned().collect();
        if thing.len() == q.len() {
            return typed;
        }
        // The last word of the sentence may still be growing: "… suche".
        let growing = thing.len() > 1 && thing.last() == q.last() && thing.last().is_some_and(|w| w.len() > 2 && ASK.iter().any(|a| a.starts_with(w)));
        if thing.iter().all(|w| is_stop(w)) {
            return typed;
        }
        let mut meant = self.find_words(req, thing.clone(), "");
        if growing && meant.first().is_none_or(|h| h.1.partial) {
            thing.pop();
            meant = self.find_words(req, thing, "");
        }
        // Not a sentence after all, just a name with such a word in it.
        if meant.first().is_none_or(|h| h.1.partial) { typed } else { meant }
    }

    /// `initials` is the word of `q` that was typed as single letters.
    fn find_words(&self, req: &SearchReq, mut q: Vec<String>, initials: &str) -> Vec<(f32, Hit)> {
        q.truncate(10);
        join_numbers(&mut q);
        let only_numbers = q.iter().all(|w| house_number(w).is_some());
        // The house number stands after the street or (English) before it.
        let numbers: Vec<(u16, u8)> = if only_numbers { vec![] } else { q.iter().filter_map(|w| house_number(w)).collect() };
        let postcode = |w: &str| w.len() == 5 && w.bytes().all(|b| b.is_ascii_digit());
        if q.len() > 1 {
            q.retain(|w| !postcode(w));
        }
        if q.is_empty() {
            return vec![];
        }

        let entries = self.entries();
        let all_stop = q.iter().all(|w| is_stop(w));
        let mut scores: Vec<Scores> = vec![];
        let mut i = 0;
        while i < q.len() {
            let phrase = PHRASES.iter().find(|p| q[i..].starts_with(&p.0));
            let len = phrase.map_or(1, |p| p.0.len());
            let mut s = self.score(&q, i, only_numbers, all_stop);
            if let Some((p, _)) = phrase {
                // The term counts as a name only if each of its words matches.
                for j in i + 1..i + len {
                    let other = self.score(&q, j, only_numbers, all_stop);
                    s.name.iter_mut().zip(other.name).for_each(|(a, b)| *a = a.min(b));
                }
                s.kind = [0.0; KINDS.len()];
                s.trade = vec![];
                PHRASES.iter().filter(|o| o.0 == *p).for_each(|o| s.kind[o.1] = 1.0);
                (s.weight, s.optional) = (1.0, false);
            } else if q[i] == initials {
                s = Scores { name: self.spelled(initials), kind: [0.0; KINDS.len()], trade: vec![], weight: 1.0, optional: false };
            }
            scores.push(s);
            i += len;
        }
        // For an address, a generic word the name lacks ("Camí", "Calle") does not rule out the street.
        if !numbers.is_empty() && scores.iter().any(|s| !s.optional && s.weight == 1.0) {
            scores.iter_mut().filter(|s| s.weight == TYPE_WEIGHT).for_each(|s| s.optional = true);
        }

        let need = scores.iter().filter(|s| !s.optional).count();
        let mut best = self.collect(req, &scores, need);
        // Few full matches: what fits except for one word follows below.
        if best.len() < 3 && need > 1 {
            let full: Vec<usize> = best.iter().map(|b| b.1).collect();
            let more = self.collect(req, &scores, need - 1);
            best.extend(more.into_iter().filter(|m| !full.contains(&m.1)).map(|(score, i, partial)| (score - 2.0, i, partial)));
        }

        let ground = |k: u8| ["street", "square"].contains(&KINDS[k as usize].0);
        // The house number only lifts a street that otherwise fits almost as well as the best:
        // if the right one lacks the number, no other one with that number may come before it.
        let first = best.iter().filter(|b| ground(entries[b.1].kind)).max_by(|a, b| a.0.total_cmp(&b.0));
        let top = first.map_or(f32::MIN, |b| b.0);
        let any = best.iter().map(|b| b.0).fold(f32::MIN, f32::max);
        // If the number is in this street's name ("Carrer 24"), it is a house number nowhere.
        let taken = first.map_or_else(Vec::new, |b| words(self.string(entries[b.1].name)));
        let mut hits: Vec<(f32, Hit)> = vec![];
        for &(score, i, partial) in &best {
            let e = &entries[i];
            let mut hit = self.hit(e, req.near);
            hit.partial = partial;
            hit.id = self.info(i).map(|_| i.to_string());
            // Numbers from the name ("Carrer 9 d'Octubre") are not house numbers.
            let named = words(&hit.name);
            let free = |n: &&(u16, u8)| !named.contains(&n.0.to_string()) && !taken.contains(&n.0.to_string());
            let Some(&(num, sfx)) = numbers.iter().find(free) else {
                hits.push((score, hit));
                continue;
            };
            let list = self.houses_of(i);
            let near = list.iter().min_by_key(|h| {
                let parity = if h.num % 2 == num % 2 { 0 } else { 5 };
                // Same suffix, else none, else the next letter.
                let other = if h.sfx == sfx { 0 } else if h.sfx == 0 { 1 } else { 2 + u16::from(h.sfx.abs_diff(sfx)) };
                (h.num.abs_diff(num) as u32 * 2 + if h.num == num { 0 } else { parity }, other)
            });
            if let Some(h) = near {
                hit.at = deg(h.lat, h.lon);
                hit.dist_m = req.near.map(|n| dist(n, hit.at));
            }
            let strong = if score >= top - 0.1 { 1.0 } else { 0.0 };
            let address = |h: &House, hit: &Hit| Hit { id: None, kind: "address".into(), name: format!("{} {}", hit.name, label(h.num, h.sfx)), ..hit.clone() };
            match near.filter(|h| h.num == num) {
                Some(h) if h.sfx == sfx => hits.push((score + 0.5 * strong, address(h, &hit))),
                same => {
                    // First the same number with another suffix, then the street itself.
                    if let Some(h) = same {
                        hits.push((score + 0.4 * strong, Hit { missing: Some(label(num, sfx)), ..address(h, &hit) }));
                    }
                    if !list.is_empty() || ground(e.kind) {
                        hit.missing = Some(label(num, sfx));
                    }
                    // Whoever looks for an address means the street rather than the café of the same name next to it.
                    let lift = if same.is_some() { 0.39 * strong } else if ground(e.kind) && !list.is_empty() && score >= any - 0.1 { 0.2 } else { 0.0 };
                    hits.push((score + lift, hit));
                }
            }
        }
        hits.sort_by(|a, b| b.0.total_cmp(&a.0));
        unique(hits, if req.limit == 0 { 10 } else { req.limit.min(50) as usize })
    }

    /// Names with these initials: "ATU" as a word, "A.T.U" letter by letter, as it stands in the index too.
    fn spelled(&self, initials: &str) -> Vec<f32> {
        let mut name = vec![0.0; self.entries().len()];
        let Ok(map) = self.map() else { return name };
        let list = |w: &str| map.get(w).map_or(&[][..], |v| self.list(v));
        let letters: Vec<String> = initials.chars().map(String::from).collect();
        // The rarest letter is enough to look through: "c" also stands for every "Carrer".
        let rarest = letters.iter().map(|w| list(w)).min_by_key(|l| l.len()).unwrap_or_default();
        let whole = |i: &&u32| self.entries().get(**i as usize).is_some_and(|e| words(self.string(e.name)).windows(letters.len()).any(|w| w == letters));
        for &i in list(initials).iter().chain(rarest.iter().filter(whole)) {
            if let Some(slot) = name.get_mut(i as usize) {
                *slot = 1.0;
            }
        }
        name
    }

    /// Points of query word `q[i]` for every entry and every category.
    fn score(&self, q: &[String], i: usize, only_numbers: bool, all_stop: bool) -> Scores {
        let w = &q[i];
        let last = i + 1 == q.len();
        let number = house_number(w).is_some() && !only_numbers;
        let mut s = Scores {
            name: vec![0.0; self.entries().len()],
            kind: [0.0; KINDS.len()],
            trade: vec![],
            weight: if number || (is_stop(w) && !all_stop) { 0.15 } else if is_type(w) { TYPE_WEIGHT } else { 1.0 },
            optional: number || (is_stop(w) && !all_stop),
        };
        let mut add = |list: &[u32], v: f32| {
            for &p in list {
                let slot = if p & KIND != 0 { s.kind.get_mut((p ^ KIND) as usize) } else { s.name.get_mut(p as usize) };
                if let Some(slot) = slot {
                    *slot = slot.max(v);
                }
            }
        };
        self.lookup(w, last && !number, !s.optional, &mut add);
        // "Rathaus Markt" also finds "Rathausmarkt".
        for (j, last) in [(i.wrapping_sub(1), last), (i, i + 2 == q.len())] {
            if let Some([a, b]) = q.get(j..j.wrapping_add(2)) {
                self.lookup(&format!("{a}{b}"), last, false, |list, v| add(list, v * 0.95));
            }
        }
        if let Some(tags) = TRADE.get(w) {
            s.trade = vec![false; self.entries().len()];
            for i in self.infos().iter().filter(|i| tags.contains(&self.string(i.sub))) {
                if let Some(slot) = s.trade.get_mut(i.entry as usize) {
                    *slot = true;
                }
            }
        }
        s
    }

    /// Best entries where at least `need` required words match.
    fn collect(&self, req: &SearchReq, scores: &[Scores], need: usize) -> Vec<(f32, usize, bool)> {
        let entries = self.entries();
        let specific = scores.iter().any(|s| s.weight == 1.0);
        let total: f32 = scores.iter().map(|s| s.weight).sum();
        let mut out = vec![];
        for (i, e) in entries.iter().enumerate() {
            let k = e.kind as usize;
            let trade = |s: &Scores| s.trade.get(i) == Some(&true);
            if !scores.iter().any(|s| s.name[i] > 0.0 || s.kind[k] > 0.0 || trade(s)) {
                continue;
            }
            let (mut text, mut found, mut own, mut by_kind, mut partial) = (0.0, 0, 0.0f32, false, false);
            for s in scores {
                let mut v = s.name[i];
                if s.kind[k] * 0.95 > v {
                    v = s.kind[k] * 0.95;
                }
                if trade(s) {
                    v = v.max(0.95);
                }
                by_kind |= (s.kind[k] > 0.0 || trade(s)) && s.weight == 1.0;
                if s.name[i] > 0.0 && s.weight == 1.0 {
                    own += 1.0;
                }
                // Quarter before the borough of the same name.
                let mut p = e.place;
                for share in [0.85, 0.65, 0.6, 0.55] {
                    let Some(up) = entries.get(p as usize) else { break };
                    v = v.max(s.name[p as usize] * share);
                    p = up.place;
                }
                partial |= v == 0.0 && s.weight == 1.0 && !s.optional;
                text += v * s.weight;
                found += (v > 0.0 && !s.optional) as usize;
            }
            // Place and generic word alone are not enough, else "Calle Diana" would hit every street in the Diana quarter.
            if found < need || (own == 0.0 && !by_kind && specific) {
                continue;
            }
            text /= total;
            let cover = (own / e.words.max(1) as f32).min(1.0);
            let near = req.near.map_or(0.0, |n| 1.0 / (1.0 + dist(n, deg(e.lat, e.lon)) as f32 / 3000.0));
            let score = if by_kind {
                text * (0.95 + 0.05 * cover) + 0.12 * e.rank as f32 / 255.0 + 0.45 * near
            } else {
                text * (0.8 + 0.2 * cover) + 0.3 * e.rank as f32 / 255.0 + 0.2 * near
            };
            out.push((score, i, partial));
        }
        let keep = 200.min(out.len());
        if keep > 0 {
            out.select_nth_unstable_by(keep - 1, |a, b| b.0.total_cmp(&a.0));
            out.truncate(keep);
        }
        out
    }

    fn hit(&self, e: &Entry, near: Option<LatLon>) -> Hit {
        let at = deg(e.lat, e.lon);
        Hit {
            id: None,
            name: self.string(e.name).into(),
            area: self.string(e.area).into(),
            kind: KINDS[e.kind as usize].0.into(),
            at,
            dist_m: near.map(|n| dist(n, at)),
            missing: None,
            partial: false,
        }
    }

    /// Places by distance from `req.at`, at most `req.limit`. The id is the entry alone;
    /// the engine puts the region in front.
    pub fn places(&self, req: &PlacesReq, country: &str) -> Vec<Place> {
        let limit = if req.limit == 0 { 50 } else { req.limit.min(200) as usize };
        let entries = self.entries();
        // A category name means only the category: `shop=fuel` is not a filling station.
        let category = KINDS.iter().position(|k| k.0 == req.cat);
        let mut found: Vec<(f64, &Info)> = self
            .infos()
            .iter()
            .filter_map(|i| {
                let e = entries.get(i.entry as usize)?;
                let at = deg(e.lat, e.lon);
                let inside = req.bbox.is_none_or(|[s, w, n, o]| at[0] >= s && at[0] <= n && at[1] >= w && at[1] <= o);
                let sub = self.string(i.sub);
                let fits = match category {
                    Some(k) => e.kind as usize == k,
                    None => req.cat.is_empty() || req.cat == sub || sub.split_once('=').is_some_and(|(_, v)| v == req.cat),
                };
                (inside && fits).then(|| (dist(req.at, at), i))
            })
            .collect();
        found.sort_by(|a, b| a.0.total_cmp(&b.0));
        let time = req.time.or(req.open_at);
        found
            .into_iter()
            .filter(|(_, i)| {
                let e = &entries[i.entry as usize];
                req.open_at.is_none_or(|t| hours::status(self.string(i.hours), t, req.tz_s, country, deg(e.lat, e.lon)).0 == Open::Open)
            })
            .take(limit)
            .map(|(d, i)| Place { dist_m: Some(d), ..self.detail(i, time, req.tz_s, country) })
            .collect()
    }

    pub fn place(&self, entry: usize, time: Option<i64>, tz_s: i32, country: &str) -> Option<Place> {
        self.info(entry).map(|i| self.detail(i, time, tz_s, country))
    }

    fn detail(&self, i: &Info, time: Option<i64>, tz_s: i32, country: &str) -> Place {
        let e = &self.entries()[i.entry as usize];
        let spec = self.string(i.hours);
        let (open, next) = time.map(|t| hours::status(spec, t, tz_s, country, deg(e.lat, e.lon))).map_or((None, None), |(o, n)| (Some(o), n));
        // The file comes from the network; the app opens what stands here.
        let web = Some(self.string(i.web)).filter(|w| w.starts_with("https://") || w.starts_with("http://"));
        Place {
            id: i.entry.to_string(),
            name: self.string(e.name).into(),
            kind: KINDS[e.kind as usize].0.into(),
            sub: self.string(i.sub).into(),
            area: self.string(e.area).into(),
            at: deg(e.lat, e.lon),
            dist_m: None,
            addr: self.string(i.addr).into(),
            brand: self.string(i.brand).into(),
            opening_hours: spec.into(),
            phone: self.string(i.phone).into(),
            website: web.unwrap_or("").into(),
            wheelchair: WHEELCHAIR.get(i.wheelchair as usize).copied().unwrap_or("").into(),
            open,
            next,
        }
    }

    fn houses_of(&self, i: usize) -> &[House] {
        let e = self.entries_raw();
        &self.houses()[e[i].houses as usize..e[i + 1].houses as usize]
    }

    /// Nearest address (within 50 m), else nearest street (within 300 m). `at` is the point of the
    /// hit, `dist_m` its distance to `at`.
    pub fn reverse(&self, at: LatLon) -> Option<Hit> {
        // Linear over all points: a few milliseconds, only happens on a long press.
        let (lat, lon, k) = (at[0] * 1e7, at[1] * 1e7, at[0].to_radians().cos());
        let d2 = |a: i32, o: i32| {
            let (y, x) = (a as f64 - lat, (o as f64 - lon) * k);
            y * y + x * x
        };
        let nearest = |n: usize, d: &dyn Fn(usize) -> f64| (0..n).map(|i| (d(i), i)).min_by(|a, b| a.0.total_cmp(&b.0));
        let (h, p) = (self.houses(), self.points());
        let e = self.entries();
        if let Some((_, i)) = nearest(h.len(), &|i| d2(h[i].lat, h[i].lon)) {
            let pos = deg(h[i].lat, h[i].lon);
            if dist(at, pos) <= 50.0 {
                let owner = e.partition_point(|e| e.houses as usize <= i).checked_sub(1)?;
                let mut hit = self.hit(&e[owner], None);
                hit.name = format!("{} {}", hit.name, label(h[i].num, h[i].sfx));
                hit.kind = "address".into();
                hit.at = pos;
                hit.dist_m = Some(dist(at, pos));
                return Some(hit);
            }
        }
        let (_, i) = nearest(p.len(), &|i| d2(p[i].lat, p[i].lon))?;
        let pos = deg(p[i].lat, p[i].lon);
        let owner = e.partition_point(|e| e.points as usize <= i).checked_sub(1)?;
        (dist(at, pos) <= 300.0)
            .then(|| Hit { at: pos, dist_m: Some(dist(at, pos)), ..self.hit(&e[owner], None) })
    }
}

/// Best first in, without doubles: of two the first stays.
pub(crate) fn unique(hits: Vec<(f32, Hit)>, limit: usize) -> Vec<(f32, Hit)> {
    let mut out: Vec<(f32, Hit)> = vec![];
    for (score, h) in hits {
        let ground = |h: &Hit| ["street", "square", "place"].contains(&h.kind.as_str());
        let same = |o: &Hit| o.name == h.name && !h.name.is_empty() && dist(o.at, h.at) < 400.0
            && (o.kind == h.kind || ground(o) && ground(&h));
        // Another piece of the same street has the number: then it is not missing.
        let found = |o: &Hit| h.missing.as_ref().is_some_and(|n| o.name == format!("{} {n}", h.name) && dist(o.at, h.at) < 400.0);
        if !out.iter().any(|(_, o)| same(o) || found(o)) {
            out.push((score, h));
            if out.len() == limit {
                break;
            }
        }
    }
    out
}

fn label(num: u16, sfx: u8) -> String {
    let sfx = if sfx.is_ascii_lowercase() { (sfx as char).to_string() } else { String::new() };
    format!("{num}{sfx}")
}
fn deg(lat: i32, lon: i32) -> LatLon {
    [lat as f64 / 1e7, lon as f64 / 1e7]
}
/// Meters, flat approximation; accurate enough within one region.
fn dist(a: LatLon, b: LatLon) -> f64 {
    let k = 111_195.0;
    let x = (a[1] - b[1]) * k * ((a[0] + b[0]) / 2.0).to_radians().cos();
    x.hypot((a[0] - b[0]) * k)
}

/// Typo automaton with rows of the distance matrix as state. Unlike `fst::Levenshtein`,
/// swapped neighbors count as one error, and there is no costly DFA build per keystroke.
struct Typo<'a> {
    q: &'a [u8],
    max: u8,
    /// Also words that only begin with something similar.
    prefix: bool,
}
const LEN: usize = 32;
#[derive(Clone, Copy)]
struct Row {
    row: [u8; LEN],
    before: [u8; LEN],
    last: u8,
    /// Smallest distance to a prefix of the word so far.
    best: u8,
}
impl Row {
    fn dist(&self, prefix: bool, n: usize) -> u8 {
        if prefix { self.best } else { self.row[n] }
    }
}
impl Automaton for Typo<'_> {
    type State = Row;
    fn start(&self) -> Row {
        Row { row: std::array::from_fn(|i| i as u8), before: [u8::MAX / 2; LEN], last: 0, best: u8::MAX }
    }
    fn is_match(&self, s: &Row) -> bool {
        s.dist(self.prefix, self.q.len().min(LEN - 1)) <= self.max
    }
    fn can_match(&self, s: &Row) -> bool {
        (self.prefix && s.best <= self.max) || s.row[..=self.q.len().min(LEN - 1)].iter().any(|d| *d <= self.max)
    }
    fn accept(&self, s: &Row, byte: u8) -> Row {
        let mut row = [0u8; LEN];
        row[0] = s.row[0].saturating_add(1);
        for (i, &c) in self.q.iter().take(LEN - 1).enumerate() {
            let mut d = (s.row[i] + (c != byte) as u8).min(row[i] + 1).min(s.row[i + 1] + 1);
            if i > 0 && c == s.last && self.q[i - 1] == byte {
                d = d.min(s.before[i - 1] + 1);
            }
            row[i + 1] = d.min(u8::MAX / 2);
        }
        let best = s.best.min(row[self.q.len().min(LEN - 1)]);
        Row { row, before: s.row, last: byte, best }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Small town: place, street with house numbers, beach and café.
    fn raw() -> Raw {
        let mut f = crate::format::Raw::default();
        let mut raw = Raw::default();
        let mut push = |name: &str, area: &str, k: &str, lat: i32, place: u32, houses: &[(u16, u8)]| {
            let id = raw.entries.len() as u32;
            raw.entries.push(Entry {
                lat, name: f.add_string(name), area: f.add_string(area), place, kind: kind(k), rank: 100,
                words: words(name).iter().filter(|w| is_core(w)).count() as u8,
                points: raw.points.len() as u32, houses: raw.houses.len() as u32, ..Entry::default()
            });
            for w in index_words(name) {
                raw.words.entry(w).or_default().push(id);
            }
            if k == "street" {
                raw.points.extend([Node { lat, lon: 0 }, Node { lat, lon: 3000 }]);
            }
            raw.houses.extend(houses.iter().map(|(n, s)| House { lat: lat + *n as i32 * 100, lon: 0, num: *n, sfx: *s, _pad: 0 }));
        };
        push("Dénia", "", "place", 388_400_000, NONE, &[]);
        push("Carrer del Marqués de Campo", "Dénia", "street", 388_410_000, 0, &[(7, 0), (7, b'a'), (12, 0)]);
        push("Mönckebergstraße", "Dénia", "street", 388_500_000, 0, &[]);
        push("Platja de les Marines", "Dénia", "beach", 388_600_000, 0, &[]);
        push("Café Müller", "Dénia", "cafe", 388_410_000, 0, &[]);
        let mut info = |entry: u32, sub: &str, hours: &str, web: &str| {
            raw.infos.push(Info {
                entry, sub: f.add_string(sub), hours: f.add_string(hours), web: f.add_string(web), wheelchair: 1, ..Info::default()
            });
        };
        info(3, "natural=beach", "", "");
        info(4, "amenity=cafe", "Mo-Su 09:00-18:00", "javascript:alert(1)");
        raw.strings = f.strings;
        raw
    }

    /// Streets without a place around them: (name, length in 1e-7°, house numbers).
    fn streets(list: &[(&str, i32, &[(u16, u8)])]) -> Search {
        let mut f = crate::format::Raw::default();
        let mut raw = Raw::default();
        for &(name, lon, houses) in list {
            let id = raw.entries.len() as u32;
            raw.entries.push(Entry {
                lat: 388_400_000, lon, name: f.add_string(name), place: NONE, kind: kind("street"), rank: 100,
                words: words(name).iter().filter(|w| is_core(w)).count() as u8,
                points: 0, houses: raw.houses.len() as u32, ..Entry::default()
            });
            for w in index_words(name) {
                raw.words.entry(w).or_default().push(id);
            }
            raw.houses.extend(houses.iter().map(|(n, s)| House { lat: 388_400_000, lon, num: *n, sfx: *s, _pad: 0 }));
        }
        raw.strings = f.strings;
        Search::from_bytes(&raw.to_bytes()).unwrap()
    }

    /// Name, kind, missing house number.
    type Row = (String, String, Option<String>);

    fn all(s: &Search, q: &str) -> Vec<Row> {
        let h = s.find(&SearchReq { q: q.into(), near: Some([38.84, 0.0]), limit: 5 });
        h.into_iter().map(|h| (h.name, h.kind, h.missing)).collect()
    }

    #[test]
    fn whole_sentences_find_the_thing_asked_for() {
        let s = Search::from_bytes(&raw().to_bytes()).unwrap();
        let first = |q: &str| s.find(&SearchReq { q: q.into(), limit: 5, ..SearchReq::default() }).into_iter().next().map(|h| (h.name, h.partial));
        let cafe = Some(("Café Müller".to_string(), false));
        for q in ["Ich möchte ein Café in Denia suchen", "ich möchte ein Café in Denia suche", "where can I find a coffee shop in Dénia", "quiero buscar una cafetería en Dénia"] {
            assert_eq!(first(q), cafe, "{q}");
        }
        assert_eq!(first("Bring mich nach Dénia").map(|h| h.0).as_deref(), Some("Dénia"));
        assert!(first("ich suche").is_none_or(|h| h.0 != "Café Müller"));
    }

    #[test]
    fn coordinates() {
        let here = [38.8408, 0.1057];
        for q in [
            "38.8408, 0.1057", "38.8408 0.1057", "38.8408,0.1057", "38,8408 0,1057", "38,8408; 0,1057", "38,8408, 0,1057",
            "38.8408N 0.1057E", "N 38.8408 E 0.1057", "38.8408 N, 0.1057 O", "E 0.1057 N 38.8408", "0,1057° O; 38,8408° N",
            "38.8408° 0.1057°", " 38.8408, 0.1057. ",
        ] {
            let at = coordinate(q).unwrap_or_else(|| panic!("{q}"));
            assert!(dist(at, here) < 1.0, "{q}: {at:?}");
        }
        for q in ["38°50'27\"N 0°6'20\"E", "38° 50′ 27″ N, 0° 6′ 20″ E", "N38°50'27'' E0°6'20''", "38°50.45'N 0°6.333'E"] {
            let at = coordinate(q).unwrap_or_else(|| panic!("{q}"));
            assert!(dist(at, [38.84083, 0.10556]) < 3.0, "{q}: {at:?}");
        }
        assert_eq!(coordinate("-33.5, -70.25"), Some([-33.5, -70.25]));
        assert_eq!(coordinate("33.5 S 70.25 W"), Some([-33.5, -70.25]));
        for q in ["(38.8408, 0.1057)", "[38.8408 0.1057]", "38.8408 / 0.1057", "lat 38.8408 lon 0.1057", "Lat: 38.8408, Lng: 0.1057", "longitude=0.1057 latitude=38.8408",
            "Longitude: 0.1057 E, Latitude: 38.8408 N", "(lon 0,1057; lat 38,8408)", "0.1057 lon, 38.8408 lat"] {
            let at = coordinate(q).unwrap_or_else(|| panic!("{q}"));
            assert!(dist(at, here) < 1.0, "{q}: {at:?}");
        }
        for (q, at) in [("lon -120.5 lat 35.5", [35.5, -120.5]), ("lon=151.2 lat=-33.8", [-33.8, 151.2]), ("Lng: 151.2 E / Lat: 33.8 S", [-33.8, 151.2])] {
            assert_eq!(coordinate(q), Some(at), "{q}");
        }
        assert_eq!(coordinate("lon 35.5 lat -120.5"), None);
        for q in ["N 38° 50.45 E 000° 6.333", "38° 50.45 N, 0° 6.333 E", "N 38° 50.45' E 0° 6.333"] {
            let at = coordinate(q).unwrap_or_else(|| panic!("{q}"));
            assert!(dist(at, [38.84083, 0.10556]) < 3.0, "{q}: {at:?}");
        }
        // The examples of the open location code itself.
        for (q, at) in [("7FG49QCJ+2V", [20.3700625, 2.7821875]), ("7fg49q00+", [0.0, 0.0]), ("8FVC2222+22", [47.0000625, 8.0000625]), ("7FG49QCJ+2VX", [20.3701125, 2.782234375])] {
            let found = coordinate(q);
            assert!(if at[0] == 0.0 { found.is_none() } else { found.is_some_and(|f| dist(f, at) < 0.1) }, "{q}: {found:?}");
        }
        for q in [
            "lat 38.8408", "(Dénia)", "WMFX+2V Fulda", "WMFX+2V", "8FVC2222+2A", "8FVC2222+2", "38° 0.5 0.1",
            "Calle 5 10", "5 10", "38 0", "38.8408", "38,8408", "10 D", "12-14", "91.0, 0.0", "0.0, 181.0", "38.8 N 0.1 S", "-38.8 S 0.1 E",
            "38°61'N 0°E", "38.8408, 0.1057 Dénia", "Jungfernstieg 7", "", "°", "N E", "38..8 0..1", &"1.0 ".repeat(100),
        ] {
            assert_eq!(coordinate(q), None, "{q}");
        }
    }

    /// Cases of the reference: test_data/shortCodeTests.csv of google/open-location-code.
    #[test]
    fn short_plus_codes() {
        for (full, lat, lon, short) in [
            ("9C3W9QCJ+2VX", 51.3852125, -1.217765625, "9QCJ+2VX"),
            ("9C3W9QCJ+2VX", 51.3550125, -1.217765625, "9QCJ+2VX"),
            ("9C3W9QCJ+2VX", 51.3701125, -1.232865625, "9QCJ+2VX"),
            ("9C3W9QCJ+2VX", 51.3701125, -1.202665625, "9QCJ+2VX"),
            ("8FVC2GGG+GG", 46.976, 8.526, "2GGG+GG"),
            ("8FRCXGGG+GG", 47.026, 8.526, "XGGG+GG"),
            ("8FR9GXGG+GG", 46.526, 8.026, "GXGG+GG"),
            ("8FRCG2GG+GG", 46.526, 7.976, "G2GG+GG"),
            ("CFX22222+22", 89.6, 0.0, "2222+22"),
            ("2CXXXXXX+XX", -81.0, 0.0, "XXXXXX+XX"),
        ] {
            let (got, want) = (recover(short, [lat, lon]).unwrap(), coordinate(full).unwrap());
            assert!((got[0] - want[0]).abs() < 1e-7 && (got[1] - want[1]).abs() < 1e-7, "{short}: {got:?} {want:?}");
        }
        assert_eq!(short_code("RJRP+QP Dénia, Spain"), Some(("RJRP+QP", "Dénia")));
        assert_eq!(short_code(" rjrp+qp, Dénia "), Some(("rjrp+qp", "Dénia")));
        assert_eq!(short_code("RJRP+QP"), Some(("RJRP+QP", "")));
        for q in ["C+A", "H2O+ Bar", "8FWH4HX8+QR", "RJRP+Q", "Calle Mayor 5", "AAAA+AA"] {
            assert_eq!(short_code(q), None, "{q}");
        }
    }

    #[test]
    fn house_numbers() {
        let s = streets(&[
            ("Sender Exemple", 0, &[(2, 0), (10, 0), (10, b'a'), (12, 0), (14, 0)]),
            ("Carrer 9 d'Octubre", 5_000_000, &[(5, 0), (9, 0)]),
        ]);
        let hit = |name: &str, missing: Option<&str>| {
            let kind = if name.ends_with(|c: char| c.is_ascii_digit() || c == 'a') { "address" } else { "street" };
            (name.to_string(), kind.to_string(), missing.map(String::from))
        };
        for q in ["sender exemple 10a", "Sender Exemple 10 A", "sender exemple 10-A", "sender exemple 10/a"] {
            assert_eq!(all(&s, q)[0], hit("Sender Exemple 10a", None), "{q}");
        }
        for q in ["sender exemple 10", "sender exemple 10 bis", "sender exemple 10bis", "sender exemple 10-12", "10 sender exemple"] {
            assert_eq!(all(&s, q), [hit("Sender Exemple 10", None)], "{q}");
        }
        // Suffix missing: first without suffix, then the street asking for the number.
        for q in ["sender exemple 10d", "Cami Sender Exemple 10 D"] {
            assert_eq!(all(&s, q), [hit("Sender Exemple 10", Some("10d")), hit("Sender Exemple", Some("10d"))], "{q}");
        }
        assert_eq!(all(&s, "sender exemple 99"), [hit("Sender Exemple", Some("99"))]);
        assert_eq!(all(&s, "Camí sender exemple"), [hit("Sender Exemple", None)]);
        // A number in the name is not a house number.
        assert_eq!(all(&s, "carrer 9 d'octubre")[0], ("Carrer 9 d'Octubre".into(), "street".into(), None));
        assert_eq!(all(&s, "carrer 9 d'octubre 5")[0].0, "Carrer 9 d'Octubre 5");
        let s = streets(&[("Sector Carrer 24", 0, &[]), ("Sector Carrer 4", 10_000, &[(24, 0)])]);
        assert_eq!(all(&s, "sector carrer 24")[0], ("Sector Carrer 24".into(), "street".into(), None));
    }

    #[test]
    fn spelled_brands() {
        let s = streets(&[("Carrer d'Alacant", 0, &[]), ("C&A", 100, &[]), ("Calle A", 50, &[]), ("A.T.U", 300, &[]), ("Atunara", 400, &[]), ("McDonald's", 500, &[]), ("Parkhaus Mc", 600, &[]), ("ATU Teile", 700, &[]), ("Mc Cafe", 800, &[])]);
        for (q, name) in [("C&A", "C&A"), ("c & a", "C&A"), ("A.T.U", "A.T.U"), ("a t u", "A.T.U"), ("A.T.U Teile", "ATU Teile"), ("Mc Donalds", "McDonald's"), ("Mc Donald's", "McDonald's"), ("Mc Cafe", "Mc Cafe"), ("Calle A", "Calle A")] {
            assert_eq!(all(&s, q).first().map(|h| h.0.as_str()), Some(name), "{q}");
        }
    }

    /// The last letter makes another name of it, and what is written like typed wins over what lies nearer.
    #[test]
    fn a_plural_is_not_the_singular() {
        let s = streets(&[("Carrer Pescador", 0, &[]), ("Carrer Pescadors", 500_000, &[]), ("Mutual de Conductors", 0, &[]), ("MC Mutual", 500_000, &[]), ("McDonald's", 0, &[]), ("McDonalds", 500_000, &[]), ("Mercadona", 100, &[])]);
        for (q, name) in [("Carrer Pescadors", "Carrer Pescadors"), ("Carrer Pescador", "Carrer Pescador"), ("MC Mutual", "MC Mutual"), ("McDonalds", "McDonald's"), ("Mc Donalds", "McDonald's"), ("Mercadonas", "Mercadona")] {
            assert_eq!(all(&s, q).first().map(|h| h.0.as_str()), Some(name), "{q}");
        }
    }

    #[test]
    fn partial_hits() {
        let s = streets(&[("Sender Exemple", 0, &[(2, 0)])]);
        let partial = |q: &str| s.find(&SearchReq { q: q.into(), near: None, limit: 5 }).first().map(|h| h.partial);
        // A typo, a generic word the name lacks and a missing house number are not partial.
        for q in ["sender exemple", "sendr exmple", "calle sender exemple", "sender exemple 7"] {
            assert_eq!(partial(q), Some(false), "{q}");
        }
        for q in ["sender exemple hamburg", "madrid exemple"] {
            assert_eq!(partial(q), Some(true), "{q}");
        }
    }

    #[test]
    fn right_street_beats_wrong_number() {
        let s = streets(&[
            ("Sender del Exemple", 100_000, &[(2, 0)]),
            ("Avinguda del Exemple Nou", 0, &[(10, 0)]),
            ("Camí del Port", 0, &[(10, 0)]),
            // Same name and far away, with the number.
            ("Sender del Exemple", 5_000_000, &[(10, 0)]),
        ]);
        let got = all(&s, "Cami Sender del Exemple 10");
        assert_eq!(got[0], ("Sender del Exemple".into(), "street".into(), Some("10".into())), "{got:?}");
        assert_eq!(got[1].0, "Sender del Exemple 10", "{got:?}");
    }

    fn open(bytes: &[u8], tag: &str) -> io::Result<Search> {
        let path = std::env::temp_dir().join(format!("longcut-search-{}-{tag}", std::process::id()));
        std::fs::write(&path, bytes)?;
        let s = Search::open(&path);
        std::fs::remove_file(&path)?;
        s
    }

    fn first(s: &Search, q: &str) -> (String, String) {
        let h = s.find(&SearchReq { q: q.into(), near: Some([38.84, 0.0]), limit: 5 });
        h.first().map(|h| (h.name.clone(), h.kind.clone())).unwrap_or_default()
    }

    #[test]
    fn normal_forms() {
        assert_eq!(words("Mönckeberg-Straße"), ["monckeberg", "str"]);
        for q in ["moenckebergstr.", "MÖNCKEBERGSTRASSE", "monckebergstra", "Mo\u{308}nckebergstrase"] {
            assert_eq!(words(q), ["monckebergstr"], "{q}");
        }
        assert_eq!(words("C/ d'en Col·legi"), ["c", "d", "en", "collegi"]);
        // While typing, every prefix stays a prefix.
        let full = "Übergroße Schlüsselstraße Puerto";
        for (i, _) in full.char_indices() {
            let (a, b) = (words(&full[..i]), words(full));
            assert!(a.iter().zip(&b).all(|(a, b)| b.starts_with(a.as_str())), "{:?}", a);
        }
        assert_eq!(house_number("7a"), Some((7, b'a')));
        assert_eq!((house_number("a7"), house_number("03700"), house_number("7ab")), (None, None, None));
    }

    #[test]
    fn category_words() {
        let s = Search::from_bytes(&raw().to_bytes()).unwrap();
        // Shop type without a category of its own.
        let mut shop = raw();
        let mut f = crate::format::Raw { strings: std::mem::take(&mut shop.strings), ..Default::default() };
        shop.infos[1].sub = f.add_string("shop=books");
        shop.strings = f.strings;
        let shop = Search::from_bytes(&shop.to_bytes()).unwrap();
        assert_eq!(first(&shop, "buchhandlung denia").0, "Café Müller");
        assert_eq!(first(&shop, "libreria").0, "Café Müller");

        let cafe = ["cafe", "coffee", "kaffee", "cafeteria", "caffe", "koffie", "kawiarnia", "kahve", "salon de the"];
        let beach = ["strand", "beach", "playa", "platja", "plage", "spiaggia", "praia", "plaza", "plaj"];
        for (words, kind) in [(&cafe[..], "cafe"), (&beach[..], "beach")] {
            for q in words {
                assert_eq!(first(&s, q).1, kind, "{q}");
            }
        }
        // A part of a term alone is not a category.
        assert!(PHRASES.iter().any(|p| p.0 == ["gare", "routiere"]));
        for q in ["salon", "point", "de vue"] {
            assert!(s.find(&SearchReq { q: q.into(), near: None, limit: 5 }).is_empty(), "{q}");
        }
    }

    #[test]
    fn finds() {
        let s = open(&raw().to_bytes(), "finds").unwrap();
        let ok = [
            ("calle marques de campo", "Carrer del Marqués de Campo", "street"),
            ("marqes campo", "Carrer del Marqués de Campo", "street"),
            ("C/ Marqués de Campo 12", "Carrer del Marqués de Campo 12", "address"),
            ("marques campo 7 A", "Carrer del Marqués de Campo 7a", "address"),
            ("marques campo 99", "Carrer del Marqués de Campo", "street"),
            ("monkeberg", "Mönckebergstraße", "street"),
            ("Mönckeberg Straße Denia", "Mönckebergstraße", "street"),
            ("strand", "Platja de les Marines", "beach"),
            ("playa denia", "Platja de les Marines", "beach"),
            ("kaffee", "Café Müller", "cafe"),
            ("cafe mueller", "Café Müller", "cafe"),
            ("Dneia", "Dénia", "place"),
        ];
        for (q, name, kind) in ok {
            assert_eq!(first(&s, q), (name.into(), kind.into()), "{q}");
        }
        for q in ["", " ", "/", "xyzzy", "💥", &"ä".repeat(5000), &"a ".repeat(5000)] {
            s.find(&SearchReq { q: q.into(), near: Some([f64::NAN, 1e300]), limit: u32::MAX });
        }
    }

    #[test]
    fn loads_unaligned_bytes() {
        let mut unaligned = vec![0];
        unaligned.extend(raw().to_bytes());
        let s = Search::from_bytes(&unaligned[1..]).unwrap();
        assert_eq!(first(&s, "cafe mueller"), ("Café Müller".into(), "cafe".into()));
        assert!(Search::from_bytes(&unaligned[1..100]).is_err());
    }

    #[test]
    fn places_filter_and_detail() {
        let s = Search::from_bytes(&raw().to_bytes()).unwrap();
        let req = |cat: &str, open_at| PlacesReq { at: [38.84, 0.0], cat: cat.into(), open_at, ..PlacesReq::default() };
        let names = |r: PlacesReq| s.places(&r, "ES").into_iter().map(|p| p.name).collect::<Vec<_>>();
        assert_eq!(names(req("", None)), ["Café Müller", "Platja de les Marines"]);
        assert_eq!(names(req("cafe", None)), ["Café Müller"]);
        assert_eq!(names(req("amenity=cafe", None)), ["Café Müller"]);
        // 2026-12-14 12:00 and 20:00 UTC; without hours it is never "certainly open".
        assert_eq!(names(req("", Some(1_797_249_600))), ["Café Müller"]);
        assert!(names(req("", Some(1_797_278_400))).is_empty());
        let mut r = req("", None);
        r.bbox = Some([38.85, -1.0, 39.0, 1.0]);
        assert_eq!(names(r), ["Platja de les Marines"]);
        let cafe = s.place(4, Some(1_797_249_600), 0, "ES").unwrap();
        assert_eq!((cafe.open, cafe.next.as_deref()), (Some(Open::Open), Some("2026-12-14T18:00")));
        assert_eq!((cafe.website.as_str(), cafe.wheelchair.as_str()), ("", "yes"));
        assert_eq!(s.place(3, Some(1_797_249_600), 0, "ES").unwrap().open, Some(Open::Unknown));
        assert!(s.place(0, None, 0, "ES").is_none() && s.place(usize::MAX, None, 0, "ES").is_none());
        let hit = s.find(&SearchReq { q: "cafe mueller".into(), near: None, limit: 1 }).remove(0);
        assert_eq!(hit.id.as_deref(), Some("4"));
    }

    #[test]
    fn reverse_prefers_address() {
        let s = open(&raw().to_bytes(), "reverse").unwrap();
        assert_eq!(s.reverse([38.84112, 0.0]).unwrap().name, "Carrer del Marqués de Campo 12");
        assert_eq!(s.reverse([38.8501, 0.0]).unwrap().name, "Mönckebergstraße");
        assert_eq!(s.reverse([40.0, 0.0]), None);
        assert_eq!(s.reverse([f64::NAN, 0.0]), None);
    }

    #[test]
    fn damaged_files_never_panic() {
        let good = raw().to_bytes();
        let near = Some([38.84, 0.0]);
        for cut in 0..good.len() {
            assert!(Search::from_bytes(&good[..cut]).is_err(), "{cut}");
        }
        for i in (0..good.len()).step_by(3) {
            let mut b = good.clone();
            b[i] ^= 0xff;
            if let Ok(s) = open(&b, "flip") {
                for q in ["calle marques campo 12", "strand denia", "mo"] {
                    s.find(&SearchReq { q: q.into(), near, limit: 5 });
                }
                s.reverse([38.841, 0.0]);
                s.places(&PlacesReq { at: [38.84, 0.0], open_at: Some(1_797_249_600), ..PlacesReq::default() }, "ES");
                for i in 0..6 {
                    s.place(i, Some(1_797_249_600), 0, "ES");
                }
            }
        }
    }
}
