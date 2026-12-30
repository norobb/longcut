// The twin of HoursTest.kt.
import XCTest
@testable import Longcut

final class HoursTests: XCTestCase {
    private let park = Hit(name: "Planten un Blomen", kind: "park", at: [53.5612, 9.9823])
    private let answer = Data("""
    {"elements":[
      {"type":"node","lat":53.5613,"lon":9.9824,"tags":{"name":"Park Café Planten un Blomen","opening_hours":"10:00-18:00"}},
      {"type":"way","center":{"lat":53.5625,"lon":9.9835},"tags":{"name":"Planten un Blomen","opening_hours":"07:00-20:00"}}]}
    """.utf8)

    func testOnlyTheSameNameGivesHours() {
        XCTAssertEqual(matching(park, answer)?.spec, "07:00-20:00")
        var other = park
        other.name = "Blomen"
        XCTAssertNil(matching(other, answer))
        other = park
        other.kind = "street"
        XCTAssertNil(matching(other, answer))
        XCTAssertNil(matching(park, Data("not json".utf8)))
    }

    func testAWebsiteWithOneSetOfHours() {
        func page(_ json: String) -> String { "<html><script type=\"application/ld+json\">\(json)</script></html>" }
        XCTAssertEqual(schemaHours(page(#"{"@graph":[{"@type":"Store","openingHours":["Mo-Fr 09:00-18:00","Sa 10:00-14:00"]}]}"#)), "Mo-Fr 09:00-18:00; Sa 10:00-14:00")
        XCTAssertEqual(schemaHours(page(#"{"openingHoursSpecification":[{"dayOfWeek":"https://schema.org/Monday","opens":"09:00","closes":"12:00"},{"dayOfWeek":["Monday"],"opens":"14:00:00","closes":"00:00"},{"dayOfWeek":"Sunday","opens":"00:00","closes":"00:00"}]}"#)),
                       "Mo 09:00-12:00,14:00-24:00; Su off")
        XCTAssertNil(schemaHours(page(#"[{"openingHours":"Mo 09:00-18:00"},{"openingHours":"Mo 10:00-19:00"}]"#)))
        XCTAssertNil(schemaHours(page(#"{"openingHoursSpecification":{"dayOfWeek":"Monday","opens":"09:00","closes":"18:00","validFrom":"2027-01-01"}}"#)))
        XCTAssertNil(schemaHours("<html>Mo-Fr 9-18</html>"))
        XCTAssertEqual(pageOf("http://example.org/a;https://b.org"), "https://example.org/a")
        XCTAssertNil(pageOf("https://192.168.1.1/"))
    }

    func testTomtomsSevenDays() {
        func range(_ a: String, _ h: Int, _ b: String, _ k: Int) -> String {
            #"{"startTime":{"date":"\#(a)","hour":\#(h),"minute":0},"endTime":{"date":"\#(b)","hour":\#(k),"minute":0}}"#
        }
        let shop = Hit(name: "Laden", at: [53.55, 9.99])
        let answer = Data(#"{"results":[{"poi":{"name":"Laden","openingHours":{"timeRanges":[\#(range("2027-01-04", 9, "2027-01-04", 18)),\#(range("2027-01-05", 20, "2027-01-06", 2))]}},"position":{"lat":53.5501,"lon":9.9901}}]}"#.utf8)
        XCTAssertEqual(tomtomHours(shop, answer), "Jan 04 09:00-18:00; Jan 05 20:00-26:00; Jan 06 off; Jan 07 off; Jan 08 off; Jan 09 off; Jan 10 off")
        var other = shop
        other.name = "Anderer Laden"
        XCTAssertNil(tomtomHours(other, answer))
        let always = Data(#"{"results":[{"poi":{"name":"Laden","openingHours":{"timeRanges":[\#(range("2027-01-04", 0, "2027-01-11", 0))]}},"position":{"lat":53.55,"lon":9.99}}]}"#.utf8)
        XCTAssertTrue(tomtomHours(shop, always)?.hasPrefix("Jan 04 00:00-48:00; Jan 05 00:00-24:00") == true)
    }

    func testShutOrClosingSoon() throws {
        let at = try XCTUnwrap(localTime("2027-01-04T17:45"))
        XCTAssertEqual(closing(.open, "2027-01-04T18:00", wallArrival: at), Closing(shut: false, next: "2027-01-04T18:00"))
        XCTAssertNil(closing(.open, "2027-01-04T19:00", wallArrival: at))
        XCTAssertNil(closing(.open, nil, wallArrival: at))
        XCTAssertNil(closing(.unknown, nil, wallArrival: at))
        XCTAssertEqual(closing(.closed, "2027-01-05T07:00", wallArrival: at), Closing(shut: true, next: "2027-01-05T07:00"))
    }

    func testOnlyBoxesAreAskedFor() throws {
        let asked = placesQuery(park.at)
        XCTAssertFalse(asked.contains("53.5612") || asked.contains("Blomen"))
        let here = try RoadCell.containing(park.at)
        let far = (0..<100).map { RoadCell(x: here.x + $0 * 16, y: here.y) }
        XCTAssertEqual(closableQuery(far, near: [here]), closableQuery([here], near: [here]))
        XCTAssertNil(closableQuery([], near: []))
    }
}
