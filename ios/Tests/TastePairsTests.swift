// The twin of TastePairsTest.kt, and what the button of the welcome says.
import Foundation
import XCTest
@testable import Longcut

final class TastePairsTests: XCTestCase {
    private let names = [
        "sea": Feat.sea, "water": Feat.water, "green": Feat.green, "forest": Feat.forest,
        "historic": Feat.historic, "view": Feat.view, "quiet": Feat.quiet, "tree_shade": Feat.treeShade,
        "lively": Feat.lively, "remote": Feat.remote,
    ]

    private func photos() throws -> [PhotoCredit] { photoCredits(Data(try repoFile("app/src/main/assets/photos.json").utf8)) }

    private func pairs() throws -> [TastePair] {
        let all = try photos()
        for p in all { for f in p.features { XCTAssertNotNil(names[f], f) } }
        return stride(from: 0, to: all.count, by: 2).map { TastePair(left: featSet(all[$0].features), right: featSet(all[$0 + 1].features)) }
    }

    func testSevenPairsSeparateTwoOrThreeFeaturesAndShipTheirImages() throws {
        let all = try pairs()
        XCTAssertEqual(Set(all).count, 7)
        for p in all { XCTAssertTrue((2...3).contains(p.left.symmetricDifference(p.right).count), "\(p)") }
        #if os(Linux)
        let root = URL(fileURLWithPath: "/r")
        #else
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        #endif
        for p in try photos() {
            let size = try Data(contentsOf: root.appendingPathComponent("app/src/main/res/drawable-nodpi/\(p.image).webp")).count
            XCTAssertTrue((1...70 * 1024).contains(size), p.image)
        }
    }

    /// Who taps by their liking in every fitting pair gets the full weight, also into the negative.
    func testEveryTasteIsReachable() throws {
        let all = try pairs()
        for (name, f) in names {
            func answers(_ like: Bool) -> [TastePair: Answer] {
                Dictionary(uniqueKeysWithValues: all.map { p -> (TastePair, Answer) in
                    if p.left.contains(f) == p.right.contains(f) { return (p, .either) }
                    return (p, p.left.contains(f) == like ? .left : .right)
                })
            }
            XCTAssertEqual(tasteWeights(answers(true))[f], 1, name)
            XCTAssertEqual(tasteWeights(answers(false))[f], -1, name)
        }
    }

    func testNeutralAnswersGiveNeutralWeights() throws {
        let zero = [Float](repeating: 0, count: Feat.count)
        XCTAssertEqual(tasteWeights(Dictionary(uniqueKeysWithValues: try pairs().map { ($0, Answer.either) })), zero)
        XCTAssertEqual(tasteWeights([:]), zero)
    }

    func testOrderDoesNotMatter() throws {
        let all = Array(try pairs().enumerated())
        let answers = Dictionary(uniqueKeysWithValues: all.map { ($0.element, Answer.allCases[$0.offset % 3]) })
        let reversed = Dictionary(uniqueKeysWithValues: all.reversed().map { ($0.element, Answer.allCases[$0.offset % 3]) })
        XCTAssertEqual(tasteWeights(answers), tasteWeights(reversed))
        XCTAssertTrue(tasteWeights(answers).allSatisfy { (-1...1).contains($0) })
    }

    func testTheButtonSaysWhatIsSkipped() {
        XCTAssertEqual(welcomeNext(1, noTaste: true, noRegion: true, hasKey: false), "welcome_skip_likes")
        XCTAssertEqual(welcomeNext(5, noTaste: false, noRegion: true, hasKey: false), "welcome_skip_region")
        XCTAssertEqual(welcomeNext(6, noTaste: false, noRegion: false, hasKey: false), "welcome_skip_keys")
        XCTAssertEqual(welcomeNext(6, noTaste: false, noRegion: false, hasKey: true), "welcome_next")
        XCTAssertEqual(welcomeNext(WELCOME_STEPS - 1, noTaste: true, noRegion: true, hasKey: false), "welcome_done")
    }
}
