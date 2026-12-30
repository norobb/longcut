import Foundation
import XCTest
@testable import Longcut

/// The synthetic residential links from tools/online-test.mjs, including RD5 checksums.
/// The first link ends in a different cell. Neither record alone spans the trip.
private actor RoadFixture {
    enum Fault { case wholeFile, changed, wrongRange, corrupt }
    private var fault: Fault?
    private(set) var requests = 0

    init(_ fault: Fault? = nil) { self.fault = fault }

    func read(_ url: String, _ headers: [String: String], _ size: Int) throws -> HttpReply {
        requests += 1
        XCTAssertEqual(url, "https://brouter.de/brouter/segments4/E0_N0.rd5")
        XCTAssertEqual(headers["Accept-Encoding"], "identity")
        let span = try XCTUnwrap(headers["Range"]).dropFirst(6)
        var data = Data()
        switch span {
        case "0-199":
            XCTAssertNil(headers["If-Match"])
            data = Data(repeating: 0, count: 200)
            data[1] = 11
            data[6] = 0x10
            data[7] = 0xE8 // 200 header + 4096 index + two 16-byte cells
        case "200-4295":
            XCTAssertEqual(headers["If-Match"], "v1")
            data = Data([0, 0, 16, 16])
            for _ in 1..<1024 { data.append(contentsOf: [0, 0, 16, 32]) }
        case "4296-4311":
            data = Data([180, 63, 244, 35, 147, 6, 80, 248, 1, 96, 238, 12, 101, 190, 221, 25])
        case "4312-4327":
            data = Data([180, 63, 164, 98, 214, 86, 80, 248, 1, 96, 238, 12, 87, 235, 105, 43])
        case "4296-4327": // both records in one request
            data = Data([180, 63, 244, 35, 147, 6, 80, 248, 1, 96, 238, 12, 101, 190, 221, 25,
                         180, 63, 164, 98, 214, 86, 80, 248, 1, 96, 238, 12, 87, 235, 105, 43])
        default: throw HttpError()
        }
        XCTAssertEqual(data.count, size)
        if size <= 32 {
            XCTAssertEqual(headers["If-Match"], "v1")
            defer { fault = nil }
            switch fault {
            case .wholeFile: return HttpReply(status: 200, body: data)
            case .changed: return HttpReply(status: 206, headers: ["etag": "v2", "content-range": "bytes \(span)/4328"], body: data)
            case .wrongRange: return HttpReply(status: 206, headers: ["etag": "v1", "content-range": "bytes 0-15/4328"], body: data)
            case .corrupt: data[2] ^= 1
            case nil: break
            }
        }
        return HttpReply(status: 206, headers: ["etag": "v1", "content-range": "bytes \(span)/4328"], body: data)
    }
}

final class RoadCellsTests: XCTestCase {
    private let from = [0.015, 0.0292], to = [0.015, 0.0348]

    func testCoverageAcrossFilesAndStops() throws {
        let cells = try RoadCell.corridor([[51.5, -0.003], [51.505, 0.003]])
        XCTAssertEqual(cells.count, 4)
        XCTAssertEqual(Set(cells.map(\.file)), ["W5_N50.rd5", "E0_N50.rd5"])
        let via = [0.1, 0.032]
        XCTAssertTrue(try RoadCell.corridor([from, via, to]).contains(RoadCell.containing(via)))
        XCTAssertGreaterThan(try RoadCell.corridor([from], loopRadius: 4000).count, 2)
        XCTAssertThrowsError(try RoadCell.corridor([from, [45, 60]]))
        XCTAssertThrowsError(try RoadCell.corridor([[.nan, 0], to]))
        XCTAssertThrowsError(try RoadCell.corridor([[]]))
    }

    func testAKnownWayTakesOnlyTheSectionsBesideIt() throws {
        let way = [[0.0, 0.0], [0.5, 0.0], [0.5, 0.5]]
        let cells = try RoadCell.beside(way, radius: 2000)
        XCTAssertTrue(try way.allSatisfy { cells.contains(try RoadCell.containing($0)) })
        XCTAssertEqual(cells, Set(cells).sorted { ($0.y, $0.x) < ($1.y, $1.x) })
        // The straight line between the ends is not the way.
        XCTAssertFalse(cells.contains(try RoadCell.containing([0.25, 0.25])))
        XCTAssertLessThan(cells.count, 100)
    }

    func testGoesRoundTheWaterAndWidensOnlyWhereTheRoadsBreak() async throws {
        let a = [0.0, 0.0], b = [0.0, 2.0]
        let sea = try RoadCell.containing([0, 1])
        // A bay across the straight line, open towards the north.
        let way = try await RoadCell.overland(a, b) { $0.x == sea.x && $0.y <= sea.y + 20 ? 0 : 50_000 }
        XCTAssertEqual(way.first, try RoadCell.containing(a))
        XCTAssertEqual(way.last, try RoadCell.containing(b))
        XCTAssertTrue(way.contains { $0.y > sea.y + 20 })
        XCTAssertTrue(zip(way, way.dropFirst()).allSatisfy { abs($0.x - $1.x) <= 1 && abs($0.y - $1.y) <= 1 })
        do {
            _ = try await RoadCell.overland(a, b) { _ in 0 }
            XCTFail("Crossed water")
        } catch let e as CoreError { XCTAssertEqual(e.err, .noRoute) }

        var wide = [Int](repeating: 2, count: 100)
        XCTAssertFalse(RoadCell.widen(&wide, from: 99, to: 0))
        XCTAssertTrue(RoadCell.widen(&wide, from: 20, to: 70))
        XCTAssertEqual([4, 5, 35, 36, 55, 86].map { wide[$0] }, [2, 5, 5, 2, 5, 2])
        while RoadCell.widen(&wide, from: 20, to: 70) {}
        XCTAssertEqual(wide[20], 11)
        XCTAssertTrue(Set(try RoadCell.around([way], [[Int](repeating: 2, count: way.count)])).isSuperset(of: way))
    }

    func testJoinRouteAndReuseWithoutARegion() async throws {
        let fixture = RoadFixture()
        let planner = RoadPlanner(store: RoadStore { try await fixture.read($0, $1, $2) }, hours: { _ in nil })
        let request = RouteReq(from: from, to: to, profile: .foot, taste: Array(repeating: 0, count: Feat.count), time: 1782040000)
        for _ in 0..<2 {
            let answer = try await planner.plan(points: [from, to], profile: .foot, country: "DE") { core in
                try await core.route(request)
            }
            XCTAssertEqual(answer.region, "corridor")
            XCTAssertEqual(try XCTUnwrap(answer.routes.first).lenM, 623, accuracy: 10)
        }
        let count = await fixture.requests
        XCTAssertEqual(count, 3, "one shared header, one shared index and both records at once")
    }

    func testDetoursAreMeasuredOnTheRoadsOfTheTrip() async throws {
        let fixture = RoadFixture()
        let planner = RoadPlanner(store: RoadStore { try await fixture.read($0, $1, $2) }, hours: { _ in nil })
        let request = RouteReq(from: from, to: to, profile: .foot, taste: Array(repeating: 0, count: Feat.count), time: 1782040000)
        let trip = try await planner.plan(points: [from, to], profile: .foot, country: "DE") { try await $0.route(request) }
        let line = try XCTUnwrap(trip.routes.first).line
        let ask = DetoursReq(profile: .foot, time: 1782040000, line: line, at: [line[line.count / 2]])
        let before = await fixture.requests
        // As at the start of guidance.
        await planner.release()
        let extra = try await planner.detours(ask, online: true, country: "DE")
        XCTAssertEqual(try XCTUnwrap(extra.first ?? nil), 0, accuracy: 30)
        let after = await fixture.requests
        XCTAssertEqual(after, before, "the trip's roads are there")

        // Another planner knows no roads: none may be loaded, or none come.
        let empty = RoadPlanner(store: RoadStore { _, _, _ in throw HttpError() }, hours: { _ in nil })
        for (online, err) in [(false, Err.outsideRegion), (true, .roads)] {
            do {
                _ = try await empty.detours(ask, online: online, country: "DE")
                XCTFail("no roads")
            } catch let e as CoreError { XCTAssertEqual(e.err, err) }
        }

        // The app asks through its core. The roads of a trip elsewhere do not know the line: that is the answer, and no
        // question back to the planner.
        let core = Core(root: URL.temporaryDirectory.appending(path: UUID().uuidString), planner: planner)
        let same = try await core.detours(ask)
        XCTAssertEqual(same, extra)
        let elsewhere = DetoursReq(profile: .foot, time: 1782040000, line: [[10, 10], [10.01, 10]], at: [[10, 10]])
        do {
            _ = try await core.detours(elsewhere)
            XCTFail("no roads")
        } catch let e as CoreError { XCTAssertEqual(e.err, .outsideRegion) }
    }

    func testNeighboursTravelInOneRequest() async throws {
        let fixture = RoadFixture()
        let store = RoadStore { try await fixture.read($0, $1, $2) }
        let ids = try RoadCell.corridor([from, to])
        let parts = try await store.sections(ids)
        XCTAssertEqual(ids.map { parts[$0]?.count }, ids.map { _ in 12 })
        // Both were kept under their own names.
        let last = try await store.cell(ids[ids.count - 1])
        XCTAssertEqual(last, parts[ids[ids.count - 1]])
        let count = await fixture.requests
        XCTAssertEqual(count, 3)
    }

    func testARunThatFailsIsReadSectionBySection() async throws {
        let fixture = RoadFixture(.changed)
        let store = RoadStore { try await fixture.read($0, $1, $2) }
        let ids = try RoadCell.corridor([from, to])
        let parts = try await store.sections(ids)
        XCTAssertEqual(ids.map { parts[$0]?.count }, ids.map { _ in 12 })
    }

    func testRejectsUnusableResponsesAndCanRetry() async throws {
        for fault in [RoadFixture.Fault.wholeFile, .changed, .wrongRange, .corrupt] {
            let fixture = RoadFixture(fault)
            let store = RoadStore { try await fixture.read($0, $1, $2) }
            let id = try RoadCell.containing(from)
            do {
                _ = try await store.cell(id)
                XCTFail("Accepted \(fault)")
            } catch is HttpError {}
            let retry = try await store.cell(id)
            XCTAssertEqual(retry.count, 12)
        }
    }

    func testLivePlanningTime() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["LONGCUT_LIVE_TEST"] == "1", "Requires public data services")
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        let core = Core(root: root)
        let start = ContinuousClock.now
        func address(_ query: String, near: LatLon?) async throws -> Hit {
            let hits = try await online(query, near, "en")
            return try XCTUnwrap(enterTarget(query, [], hits))
        }
        let a = try await address("Pariser Platz 1 Berlin", near: nil)
        async let warm: Void = RoadPlanner.shared.warm(a.at)
        let b = try await address("Alexanderplatz 1 Berlin", near: a.at)
        let request = RouteReq(from: a.at, to: b.at, profile: .foot, taste: Array(repeating: 0, count: Feat.count), time: 1782040000)
        let first = try await core.route(request, online: true, country: "DE")
        let again = ContinuousClock.now
        let repeatTrip = try await core.route(request, online: true, country: "DE")
        print("Addresses and first routes \(start.duration(to: again)), repeat \(again.duration(to: .now))")
        _ = await warm
        XCTAssertFalse(first.routes.isEmpty)
        XCTAssertEqual(first.routes, repeatTrip.routes)
        XCTAssertTrue(try core.regions().isEmpty)
    }
}
