// The twin of SourcesTest.kt and of the licence case of SettingsTest.kt.
import Foundation
import XCTest
@testable import Longcut

final class SourcesTests: XCTestCase {
    /// A missing file would only show when somebody taps the source.
    func testEveryLicenseTextIsBundled() throws {
        for license in License.allCases {
            #if os(Linux)
            let base = license == .brouter ? "web" : "app/src/main/assets"
            XCTAssertFalse(try repoFile("\(base)/\(license.asset)").isEmpty, license.asset)
            #else
            let url = try XCTUnwrap(license.url, license.asset)
            XCTAssertFalse(try Data(contentsOf: url).isEmpty, license.asset)
            #endif
        }
    }

    /// The app ships a copy of the licence; it must not go stale.
    func testBundledLicenseMatchesRepository() throws {
        XCTAssertEqual(try repoFile("app/src/main/assets/licenses/AGPL-3.0.txt"), try repoFile("LICENSE"))
    }

    func testNamesAreUniqueAndEveryTextExists() {
        let all = SOURCE_GROUPS.flatMap(\.sources)
        XCTAssertEqual(Set(all.map(\.name)).count, all.count)
        for key in all.map(\.what) + SOURCE_GROUPS.map(\.title) { XCTAssertNotEqual(text(key), key) }
        for source in all where source.what == "sources_aerial" { XCTAssertFalse(source.credit.isEmpty, source.name) }
    }

    func testLicenceTextsBecomeParagraphs() {
        XCTAssertEqual(paragraphs("# Title\r\n\r\nOne line\r\n  and the next.\n \n\nLast"), ["Title", "One line and the next.", "Last"])
    }

    func testEveryPhotoIsCredited() throws {
        let photos = photoCredits(Data(try repoFile("app/src/main/assets/photos.json").utf8))
        XCTAssertFalse(photos.isEmpty)
        for p in photos { XCTAssertFalse(p.author.isEmpty || p.license.isEmpty || p.text("xx").isEmpty, p.source) }
    }
}
