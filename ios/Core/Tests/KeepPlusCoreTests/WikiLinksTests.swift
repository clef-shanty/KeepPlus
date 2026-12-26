import XCTest
@testable import KeepPlusCore

final class WikiLinksTests: XCTestCase {
    private func offset(_ part: String, in text: String) -> Int { (text as NSString).range(of: part).location }

    func testFindsPlainAndAliasedLinks() {
        let links = WikiLinks.find("See [[Trip plan]] and [[Budget|the numbers]].")
        XCTAssertEqual(links.map(\.target), ["Trip plan", "Budget"])
        XCTAssertEqual(links.map(\.label), ["Trip plan", "the numbers"])
    }

    func testIgnoresThingsThatAreNotLinks() {
        for text in ["[[]]", "[[ ]]", "[a]", "[[open", "[[a\nb]]", "[[a]", "![[a.png]]"] { XCTAssertEqual(WikiLinks.find(text), [], text) }
    }

    func testKeysIgnoreCaseSpacingAndReservedCharacters() {
        XCTAssertEqual(WikiLinks.key("Trip  plan "), WikiLinks.key("trip plan"))
        XCTAssertEqual(WikiLinks.key("A [b] | C"), "a b c")
    }

    func testRenameKeepsAliasesAndOtherLinks() {
        XCTAssertEqual(WikiLinks.rename("[[old]] [[Old|x]] [[Older]]", from: "Old", to: "New"), "[[New]] [[New|x]] [[Older]]")
        XCTAssertEqual(WikiLinks.rename("😀 [[Old]]!", from: "Old", to: "$1 off"), "😀 [[$1 off]]!")
        XCTAssertEqual(WikiLinks.rename("[[Old]]", from: "Old", to: "  "), "[[Old]]")
    }

    func testQueryOnlyInsideAnUnfinishedLink() {
        XCTAssertEqual(WikiLinks.query(in: "go [[Tri", at: 8)?.text, "Tri")
        XCTAssertEqual(WikiLinks.query(in: "[[", at: 2)?.text, "")
        XCTAssertEqual(WikiLinks.query(in: "[[ca and [[Foo]]", at: 4)?.text, "ca")
        XCTAssertNil(WikiLinks.query(in: "[[Trip]]", at: 4))
        XCTAssertNil(WikiLinks.query(in: "[[Trip]] x", at: 10))
        XCTAssertNil(WikiLinks.query(in: "[[a\nb", at: 5))
        XCTAssertNil(WikiLinks.query(in: "[", at: 1))
    }

    func testRenderHidesBracketsAndMapsBack() {
        for source in ["a [[B|see b]] c [[D]]", "😀 [[B|see b]] c [[D]]"] {
            let r = WikiLinks.render(source)
            XCTAssertEqual(r.text, source.replacingOccurrences(of: "[[B|see b]]", with: "see b").replacingOccurrences(of: "[[D]]", with: "D"))
            for part in ["see b", " c ", "D"] { XCTAssertEqual(r.toSource(offset(part, in: r.text)), offset(part, in: source), part) }
            XCTAssertEqual(r.links.map { (r.text as NSString).substring(with: $0.range) }, ["see b", "D"])
        }
        XCTAssertEqual(WikiLinks.render("[[a|a]]").toSource(0), 4)
    }

    func testSnippetIsTheLineWithTheLink() {
        XCTAssertEqual(WikiLinks.snippet("one\n  see [[trip|the plan]]\nthree", title: "Trip"), "see the plan")
    }

    func testChecklistRoundTrips() {
        let items: [Checklist.Item] = [.init(false, "[[Milk]]"), .init(true, ""), .init(false, "[x] odd"), .init(true, "\u{301}accent")]
        XCTAssertEqual(Checklist.decode(Checklist.encode(items)), items)
        XCTAssertEqual(Checklist.toText(Checklist.fromText("one\n\ntwo")), "one\ntwo")
    }
}
