// What the app is made of, the data part of ui/settings/SourcesPage.kt.
import Foundation

/// A licence text in the app bundle.
enum License: CaseIterable {
    case odbl, ccBy, dlDe, oflPark, oflNoto, apache, bsdMapLibre, mitFst, agpl, openRail, mitSupertonic, mitOnnx, brouter

    var title: String {
        switch self {
        case .odbl: "Open Database License 1.0"
        case .ccBy: "Creative Commons BY 4.0"
        case .dlDe: "Datenlizenz Deutschland – Namensnennung 2.0"
        case .oflPark: "SIL Open Font License 1.1, National Park"
        case .oflNoto: "SIL Open Font License 1.1, Noto Sans"
        case .apache: "Apache License 2.0"
        case .bsdMapLibre: "BSD 2-Clause, MapLibre"
        case .mitFst: "MIT License, fst"
        case .agpl: "AGPL-3.0"
        case .openRail: "BigScience Open RAIL-M License"
        case .mitSupertonic: "MIT License, Supertonic"
        case .brouter: "MIT License, BRouter"
        case .mitOnnx: "MIT License, ONNX Runtime"
        }
    }

    /// The shared licence file bundled by project.yml.
    var asset: String {
        switch self {
        case .odbl: "licenses/ODbL-1.0.txt"
        case .ccBy: "licenses/CC-BY-4.0.txt"
        case .dlDe: "licenses/DL-DE-BY-2.0.txt"
        case .oflPark: "fonts/OFL-NationalPark.txt"
        case .oflNoto: "fonts/OFL-NotoSans.txt"
        case .apache: "licenses/Apache-2.0.txt"
        case .bsdMapLibre: "licenses/BSD-2-MapLibre.txt"
        case .mitFst: "licenses/MIT-fst.txt"
        case .agpl: "licenses/AGPL-3.0.txt"
        case .openRail: "licenses/OpenRAIL-M-Supertonic.txt"
        case .mitSupertonic: "licenses/MIT-Supertonic.txt"
        case .brouter: "licenses/BRouter-MIT.txt"
        case .mitOnnx: "licenses/MIT-onnxruntime.txt"
        }
    }

    /// The fonts are bundled as a folder, the other texts lie flat.
    var url: URL? {
        let file = (asset as NSString).lastPathComponent as NSString
        return Bundle.main.url(forResource: file.deletingPathExtension, withExtension: file.pathExtension,
                               subdirectory: asset.hasPrefix("fonts/") ? "fonts" : nil)
    }
}

/// Names and required credits stay as they are, only the explanation (a string key) is translated.
struct AboutSource {
    let name: String
    let what: String
    var credit = ""
    var url = ""
    var license: License? = nil
}

/// The credit stands with the pictures themselves, so that map and sources page never drift apart.
private func imagery(_ id: String, _ name: String, _ url: String) -> AboutSource {
    AboutSource(name: name, what: "sources_aerial", credit: IMAGERY.first { $0.id == id }?.credit ?? "", url: url)
}

let SOURCE_GROUPS: [(title: String, sources: [AboutSource])] = [
    ("sources_map", [
        AboutSource(name: "OpenStreetMap", what: "sources_osm", credit: "© OpenStreetMap contributors, ODbL 1.0",
               url: "https://www.openstreetmap.org/copyright", license: .odbl),
        AboutSource(name: "Protomaps Basemap", what: "sources_protomaps", credit: "Protomaps, © OpenStreetMap, Natural Earth, ESA WorldCover",
               url: "https://protomaps.com"),
        AboutSource(name: "BRouter", what: "live_map", credit: "© BRouter contributors, © OpenStreetMap contributors, ODbL 1.0",
               url: "https://brouter.de", license: .brouter),
        AboutSource(name: "OpenFreeMap", what: "sources_openfreemap", credit: "OpenFreeMap © OpenMapTiles Data from OpenStreetMap",
               url: "https://openfreemap.org"),
        AboutSource(name: "ESA WorldCover 2021", what: "sources_worldcover",
               credit: "© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium",
               url: "https://esa-worldcover.org", license: .ccBy),
        AboutSource(name: "Meta and WRI Canopy Height Maps v2", what: "sources_canopy",
               credit: "Meta and World Resources Institute (WRI) - 2026. Version 2 High Resolution Canopy Height Maps (CHMv2). Source imagery for CHM © 2016 Vantor.",
               url: "https://ai.meta.com/blog/world-resources-institute-dino-canopy-height-maps-v2/", license: .ccBy),
        AboutSource(name: "ScenicOrNot", what: "sources_scenic",
               credit: "Contains information from ScenicOrNot, which is made available here under the Open Database License (ODbL).",
               url: "https://scenicornot.datasciencelab.co.uk", license: .odbl),
    ]),
    ("sources_relief", [
        AboutSource(name: "Mapterhorn", what: "sources_mapterhorn",
               credit: "U.S. Geological Survey, 3DEP, public domain. AHN.nl, AHN5, CC BY 4.0. Direção-Geral do Território, CC BY 4.0. ČÚZK, DMR 4G, CC BY 4.0. "
                   + "GUGiK, Numeryczny Model Terenu. IGN, RGE ALTI and LiDAR HD, Licence Ouverte 2.0. Scottish Government, LiDAR for Scotland, OGL v3.0.",
               url: "https://mapterhorn.com/attribution"),
        AboutSource(name: "Copernicus DEM GLO-30", what: "sources_copernicus",
               credit: "produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. "
                   + "The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30.",
               url: "https://dataspace.copernicus.eu/explore-data/data-collections/copernicus-contributing-missions/collections-description/COP-DEM"),
        AboutSource(name: "DGM 1 Hamburg", what: "sources_dem_hh",
               credit: "Freie und Hansestadt Hamburg, Landesbetrieb Geoinformation und Vermessung (LGV), dl-de/by-2-0",
               url: "https://metaver.de/trefferanzeige?docuuid=A39B4E86-15E2-4BF7-BA82-66F9913D5640", license: .dlDe),
        AboutSource(name: "DGM 1 Schleswig-Holstein", what: "sources_dem_sh", credit: "© GeoBasis-DE/LVermGeo SH/CC BY 4.0",
               url: "https://geodaten.schleswig-holstein.de", license: .ccBy),
        AboutSource(name: "DGM1 Niedersachsen", what: "sources_dem_ni",
               credit: "Landesamt für Geoinformation und Landesvermessung Niedersachsen (LGLN), CC BY 4.0",
               url: "https://www.lgln.niedersachsen.de", license: .ccBy),
        AboutSource(name: "MDT02 / MDT05, Instituto Geográfico Nacional", what: "sources_dem_es", credit: "CC-BY 4.0 scne.es",
               url: "https://centrodedescargas.cnig.es", license: .ccBy),
    ]),
    ("sources_imagery", [
        imagery("s2", "Sentinel-2 cloudless", "https://s2maps.eu"),
        imagery("es", "PNOA", "https://pnoa.ign.es"),
        imagery("fr", "BD ORTHO", "https://geoservices.ign.fr/bdortho"),
        imagery("nl", "PDOK Luchtfoto", "https://www.pdok.nl"),
        imagery("us", "USGS Imagery", "https://basemap.nationalmap.gov"),
        imagery("pl", "Geoportal Ortofotomapa", "https://www.geoportal.gov.pl"),
        imagery("cz", "ČÚZK Ortofoto", "https://geoportal.cuzk.gov.cz"),
        imagery("hh", "DOP Hamburg", "https://metaver.de"),
    ]),
    ("sources_online_search", [
        AboutSource(name: "Photon", what: "sources_online_search", credit: "komoot. © OpenStreetMap contributors, ODbL 1.0",
               url: "https://photon.komoot.io", license: .odbl),
        AboutSource(name: "CartoCiudad", what: "sources_online_search", credit: "CartoCiudad, CC BY 4.0 scne.es",
               url: "https://www.cartociudad.es", license: .ccBy),
        AboutSource(name: "Wikimedia Commons", what: "sources_commons", credit: "Wikimedia Commons", url: "https://commons.wikimedia.org"),
        AboutSource(name: "Mangrove", what: "sources_mangrove", credit: "Mangrove Reviews, CC BY 4.0", url: "https://mangrove.reviews", license: .ccBy),
    ]),
    ("sources_software", [
        AboutSource(name: "National Park", what: "sources_font_ui", credit: "Copyright 2025 The National Park Project Authors",
               url: "https://github.com/benhoepner/National-Park", license: .oflPark),
        AboutSource(name: "Noto Sans", what: "sources_font_map", credit: "Copyright 2022 The Noto Project Authors", license: .oflNoto),
        AboutSource(name: "Material Symbols", what: "sources_symbols", credit: "Google, Apache 2.0", url: "https://fonts.google.com/icons",
               license: .apache),
        AboutSource(name: "MapLibre Native", what: "sources_maplibre", credit: "© MapLibre contributors, MapTiler.com, Mapbox. BSD 2-Clause",
               url: "https://maplibre.org", license: .bsdMapLibre),
        AboutSource(name: "serde, memmap2, bytemuck", what: "sources_rust", credit: "Apache 2.0", license: .apache),
        AboutSource(name: "fst", what: "sources_fst", credit: "© 2015 Andrew Gallant, MIT", license: .mitFst),
        AboutSource(name: "Supertonic 3, model", what: "sources_voice_model", credit: "Copyright (c) 2026 Supertone Inc., BigScience Open RAIL-M",
               url: "https://huggingface.co/Supertone/supertonic-3", license: .openRail),
        AboutSource(name: "Supertonic, code", what: "sources_voice_code", credit: "Copyright (c) 2025 Supertone Inc., MIT",
               url: "https://github.com/supertone-inc/supertonic", license: .mitSupertonic),
        AboutSource(name: "sherpa-onnx", what: "sources_sherpa", credit: "k2-fsa, Apache 2.0", url: "https://github.com/k2-fsa/sherpa-onnx",
               license: .apache),
        AboutSource(name: "ONNX Runtime", what: "sources_onnx", credit: "Copyright (c) Microsoft Corporation, MIT",
               url: "https://github.com/microsoft/onnxruntime", license: .mitOnnx),
    ]),
    ("sources_own", [AboutSource(name: "Longcut", what: "sources_longcut", credit: "Copyright (c) 2026 norobb, AGPL-3.0", license: .agpl)]),
]

/// The fixed line breaks of the licence files would break in the middle of a sentence on a phone.
func paragraphs(_ text: String) -> [String] {
    var all: [String] = []
    var open: [String] = []
    for line in text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") + [""] {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        if trimmed.isEmpty {
            let joined = open.joined(separator: " ").trimmingCharacters(in: .whitespaces)
            if !joined.isEmpty { all.append(joined) }
            open = []
        } else {
            open.append(String(trimmed.drop { $0 == "#" }).trimmingCharacters(in: .whitespaces))
        }
    }
    return all
}

/// The credit of a photo of the taste pairs (photos.json).
struct PhotoCredit: Decodable {
    /// Name of the picture file, and what it shows (names of `Feat`).
    let image: String
    let features: [String]
    let author: String
    let license: String
    let source: String
    let description: [String: String]

    enum CodingKeys: String, CodingKey {
        case image, features, author, license, description
        case source = "source_url"
    }

    func text(_ language: String) -> String { description[language] ?? description["en"] ?? "" }
}

/// Left and right of every pair, in order.
func photoCredits(_ data: Data) -> [PhotoCredit] {
    struct Pair: Decodable {
        let left: PhotoCredit
        let right: PhotoCredit
    }
    struct File: Decodable { let pairs: [Pair] }
    return (try? JSONDecoder().decode(File.self, from: data))?.pairs.flatMap { [$0.left, $0.right] } ?? []
}
