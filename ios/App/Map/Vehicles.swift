// The own position as a dot or as the chosen vehicle, the twin of map/Vehicles.kt.
import UIKit

func vehicleTone(_ v: VehicleColour) -> Tone {
    switch v {
    case .blue: Sign.water
    case .yellow: Sign.blaze
    case .green: Sign.moss
    case .red: Sign.rowan
    // The day ink in both modes.
    case .dark: Tone(light: Sign.ink.light, dark: Sign.ink.light)
    case .grey: Sign.post
    }
}

/// A soft shadow under whatever `draw` paints.
func shadowed(_ cg: CGContext, blur: CGFloat, alpha: CGFloat, _ draw: () -> Void) {
    cg.saveGState()
    cg.setShadow(offset: CGSize(width: 0, height: 1.5), blur: blur, color: UIColor(hex: 0x15181A).withAlphaComponent(alpha).cgColor)
    draw()
    cg.restoreGState()
}

private func picture(_ size: CGFloat, _ draw: (CGContext) -> Void) -> UIImage {
    UIGraphicsImageRenderer(size: CGSize(width: size, height: size)).image { draw($0.cgContext) }
}

private func polygon(_ points: [(CGFloat, CGFloat)]) -> UIBezierPath {
    let path = UIBezierPath()
    for (i, p) in points.enumerated() {
        if i == 0 { path.move(to: CGPoint(x: p.0, y: p.1)) } else { path.addLine(to: CGPoint(x: p.0, y: p.1)) }
    }
    path.close()
    path.lineJoinStyle = .round
    return path
}

private func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> UIBezierPath {
    UIBezierPath(ovalIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r))
}

private func fill(_ path: UIBezierPath, _ color: UIColor) {
    color.setFill()
    path.fill()
}

private func stroke(_ path: UIBezierPath, _ color: UIColor, _ width: CGFloat) {
    color.setStroke()
    path.lineWidth = width
    path.lineCapStyle = .round
    path.lineJoinStyle = .round
    path.stroke()
}

/// The own position as a dot; `direction` adds the chevron that points the way.
func meDot(direction: Bool, body: UIColor, dark: Bool) -> UIImage {
    picture(56) { cg in
        if direction {
            let tip = polygon([(28, 2), (40, 19), (28, 13), (16, 19)])
            fill(tip, body)
            stroke(tip, body, 2)
        }
        shadowed(cg, blur: 3, alpha: 0.25) { fill(circle(28, 28, 13), UIColor(hex: Sign.sheet.hex(dark))) }
        fill(circle(28, 28, 9.5), body)
    }
}

/// A block of a vehicle: its outline in a square of 60 seen from above, nose up, at `base`, and that of its `lid` at `top`.
private struct Part {
    var outline: [(Double, Double)]
    var lid: [(Double, Double)]
    var base: Double
    var top: Double
    var colour: UInt32
}

/// The first part is the light rim under the vehicle: it stays readable on light and on dark maps.
private func vehicleParts(_ vehicle: Vehicle, body: UInt32) -> [Part] {
    let rim = Sign.sheet.light
    let dark = Sign.ink.light
    let glass = blend(Sign.water.light, Sign.sheet.light, 0.7)
    let shade = blend(body, Sign.ink.light, 0.3)
    var out: [Part] = []
    func prism(_ base: Double, _ top: Double, _ colour: UInt32, _ outline: [(Double, Double)]) {
        out.append(Part(outline: outline, lid: outline, base: base, top: top, colour: colour))
    }
    /// A rectangle with its corners cut off by `cut`.
    func ring(_ l: Double, _ t: Double, _ r: Double, _ b: Double, _ cut: Double) -> [(Double, Double)] {
        [(l + cut, t), (r - cut, t), (r, t + cut), (r, b - cut), (r - cut, b), (l + cut, b), (l, b - cut), (l, t + cut)]
    }
    /// A block whose top is narrower by `side` and starts `front` further back and ends `back` sooner: sloped glass.
    func box(_ l: Double, _ t: Double, _ r: Double, _ b: Double, _ cut: Double, _ base: Double, _ top: Double, _ colour: UInt32,
             side: Double = 0, front: Double = 0, back: Double = 0) {
        out.append(Part(outline: ring(l, t, r, b, cut), lid: ring(l + side, t + front, r - side, b - back, cut), base: base, top: top,
                        colour: colour))
    }
    func wheels(_ front: Double, _ back: Double, _ x: Double = 15) {
        for y in [front, back] {
            for l in [x, 60 - x - 4] { box(l, y, l + 4, y + 9, 1, 0, 7, dark) }
        }
    }
    switch vehicle {
    case .arrow:
        prism(0, 1, rim, [(30, 2), (53, 54), (30, 45), (7, 54)])
        prism(1, 7, body, [(30, 9), (47, 48), (30, 40), (13, 48)])
    case .city:
        box(15, 6, 45, 55, 9, 0, 1, rim)
        wheels(13, 39)
        box(18, 9, 42, 52, 5, 3, 10, body, side: 0.5, front: 1)
        box(19.5, 22, 40.5, 50, 3, 10, 16, glass, side: 2.5, front: 7, back: 2)
        box(22, 29, 38, 48, 3, 16, 17.5, body)
    case .estate:
        box(15, 1, 45, 59, 8, 0, 1, rim)
        wheels(9, 42)
        box(18, 4, 42, 56, 4, 3, 10, body, side: 0.5, front: 1)
        box(19.5, 18, 40.5, 55, 2, 10, 16, glass, side: 2.5, front: 7, back: 2)
        box(22, 25, 38, 53, 2, 16, 17.5, body)
        for x in [23.0, 35] { box(x, 28, x + 2, 50, 0, 17.5, 19, rim) }
    case .sport:
        box(13, 2, 47, 57, 8, 0, 1, rim)
        wheels(12, 38, 14)
        prism(2, 8, body, [(25, 4), (35, 4), (40, 11), (41, 25), (39, 32), (44, 40), (43, 54), (17, 54), (16, 40), (21, 32), (19, 25), (20, 11)])
        box(22, 23, 38, 44, 3, 8, 13, glass, side: 3, front: 8, back: 6)
        box(25, 31, 35, 38, 2, 13, 14, shade)
        for x in [20.0, 38] { box(x, 50, x + 2, 52, 0, 8, 11, dark) }
        box(17, 49, 43, 54, 1, 11, 12.5, dark)
    case .van:
        box(14, 2, 46, 58, 7, 0, 1, rim)
        wheels(9, 41, 14)
        box(17, 5, 43, 55, 4, 3, 12, body)
        box(18, 9, 42, 54, 3, 12, 18, glass, side: 1.5, front: 7)
        box(19.5, 16, 40.5, 54, 3, 18, 21, body)
        // The pop-up roof and its hatch are what make it a camper.
        box(21, 24, 39, 46, 3, 21, 24, rim)
        box(24, 27, 36, 35, 1, 24, 25, dark)
    case .snail:
        /// Twelve corners pass for round at this size.
        func disc(_ r: Double, _ base: Double, _ top: Double, _ colour: UInt32) {
            prism(base, top, colour, (0..<12).map { i -> (Double, Double) in
                let a = Double(i) * .pi / 6
                return (30 + r * cos(a), 36 + r * sin(a))
            })
        }
        box(21, 8, 39, 58, 8, 0, 1, rim)
        box(23, 10, 37, 56, 6, 1, 6, blend(Sign.blaze.light, Sign.sheet.light, 0.55))
        disc(14, 6, 14, body)
        disc(10.5, 14, 17, rim)
        disc(8, 17, 19.5, body)
        disc(3.5, 19.5, 21, rim)
        for x in [24.0, 33] {
            box(x + 1, 12, x + 2.5, 13.5, 0, 6, 13, dark)
            box(x, 11, x + 3.5, 14.5, 1, 13, 16, dark)
        }
    }
    return out
}

/// The square of 60 in the picture of 66: a body seen from the side stays inside it at every angle.
private let FIT = 0.85

/// The marker of a driver in three dimensions, its nose `yaw` degrees clockwise from the top of the screen, looked at
/// `tilt` degrees from straight above. Drawn here and not as a body of the map: that one would vanish behind houses.
/// The same pictures stand in the picker. All shapes are this project's own, no maker's design.
func vehicleImage(_ vehicle: Vehicle, _ colour: VehicleColour, dark isDark: Bool, yaw: Double = 0, tilt: Double = 45) -> UIImage {
    let sy = sin(yaw * .pi / 180), cy = cos(yaw * .pi / 180)
    let st = sin(tilt * .pi / 180), ct = cos(tilt * .pi / 180)
    /// On the ground: to the right of the screen and away from the viewer.
    func ground(_ p: (Double, Double)) -> (Double, Double) {
        let x = (p.0 - 30) * FIT, f = (30 - p.1) * FIT
        return (x * cy + f * sy, f * cy - x * sy)
    }
    return picture(66) { cg in
        func face(_ colour: UInt32, _ corners: [((Double, Double), Double)]) {
            fill(polygon(corners.map { p, z in (CGFloat(33 + p.0), CGFloat(33 - p.1 * ct - z * FIT * st)) }), UIColor(hex: colour))
        }
        let parts = vehicleParts(vehicle, body: vehicleTone(colour).hex(isDark)).map {
            (part: $0, ring: $0.outline.map(ground), lid: $0.lid.map(ground))
        }
        func away(_ ring: [(Double, Double)]) -> Double { ring.reduce(0) { $0 + $1.1 } / Double(ring.count) }
        // The rim first, then from the ground up, and of what stands side by side the farther one first.
        let order = parts.prefix(1) + parts.dropFirst().sorted { ($0.part.base, -away($0.ring)) < ($1.part.base, -away($1.ring)) }
        for (n, entry) in order.enumerated() {
            let (part, ring, lid) = (entry.part, entry.ring, entry.lid)
            // The farther walls first: the nearer ones and the lid paint over what is not seen.
            let walls = ring.indices.map { ($0, ($0 + 1) % ring.count) }.sorted { ring[$0.0].1 + ring[$0.1].1 > ring[$1.0].1 + ring[$1.1].1 }
            for (i, j) in walls {
                // Flanks in more shade than front and back.
                let side = abs(ring[j].1 - ring[i].1) / max(hypot(ring[j].0 - ring[i].0, ring[j].1 - ring[i].1), 0.01)
                face(blend(part.colour, Sign.ink.light, 0.1 + 0.25 * side),
                     [(ring[i], part.base), (ring[j], part.base), (lid[j], part.top), (lid[i], part.top)])
            }
            let roof = { face(part.colour, lid.map { ($0, part.top) }) }
            if n == 0 { shadowed(cg, blur: 3, alpha: 0.45, roof) } else { roof() }
        }
    }
}
