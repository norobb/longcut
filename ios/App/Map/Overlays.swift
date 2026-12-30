// What lies on the map besides routes and places, the twin of map/Overlays.kt.
import Foundation

enum TrafficKind: String, CaseIterable { case jam = "JAM", roadworks = "ROADWORKS", closed = "CLOSED" }

/// A traffic message along a piece of road.
struct Traffic: Equatable {
    let line: [LatLon]
    let kind: TrafficKind
}

struct SpeedCamera: Equatable {
    let at: LatLon
}

func trafficJson(_ list: [Traffic]) -> Data {
    collection(list.filter { $0.line.count >= 2 }.map { t in
        geoFeature("LineString", t.line.map { [$0[1], $0[0]] }, ["kind": t.kind.rawValue])
    })
}

func camerasJson(_ list: [SpeedCamera]) -> Data {
    collection(list.map { geoFeature("Point", [$0.at[1], $0.at[0]], [:]) })
}

/// The kinds with a diamond of their own, lit once passed.
let POI_KINDS = ["viewpoint", "beach", "park", "historic", "attraction", "water", "church", "art", "peak", "square", "cafe",
                 "drinking_water", "toilets", "lighthouse", "bench"]

/// Every picture the style can name; the view draws exactly these.
let mapImageNames: [String] = POI_KINDS.flatMap { ["poi-\($0)", "poi-\($0)-done"] }
    + SHOP_ICONS.map { "shop-\($0)" }
    + TrafficKind.allCases.map { "traffic-\($0.rawValue)" }
    + ["camera", "me", "me-dir", vehicleImageName, "start", "stop", "pin"]

/// The marks of a route's highlights; those behind the metre `passed` light up, nil = not under way.
func routeMarks(_ pois: [RoutePoi], passed: Double?) -> [Mark] {
    pois.map { p in
        let lit = passed.map { p.m <= $0 } ?? false
        return Mark(at: p.at, icon: "poi-\(p.kind)" + (lit ? "-done" : ""), name: p.name)
    }
}
