import Foundation
import XCTest
@testable import Minis

final class MinisPathContainmentTests: XCTestCase {

    func testRejectsTraversalOutsideRootAndAllowsNormalizedPathInsideRoot() throws {
        let sandbox = FileManager.default.temporaryDirectory
            .appendingPathComponent("minis-path-containment-\(UUID().uuidString)", isDirectory: true)
        let root = sandbox.appendingPathComponent("root", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: sandbox) }

        XCTAssertFalse(MinisPathContainment.isContained(
            root.appendingPathComponent("a/../../outside.txt"),
            within: root
        ))
        XCTAssertTrue(MinisPathContainment.isContained(
            root.appendingPathComponent("a/../inside.txt"),
            within: root
        ))
    }

    func testRejectsSymlinkEscapesButAllowsLinksStayingInsideRoot() throws {
        let fm = FileManager.default
        let sandbox = fm.temporaryDirectory
            .appendingPathComponent("minis-symlink-containment-\(UUID().uuidString)", isDirectory: true)
        let root = sandbox.appendingPathComponent("root", isDirectory: true)
        let outside = sandbox.appendingPathComponent("outside", isDirectory: true)
        let inside = root.appendingPathComponent("inside", isDirectory: true)
        try fm.createDirectory(at: inside, withIntermediateDirectories: true)
        try fm.createDirectory(at: outside, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: sandbox) }

        let victim = outside.appendingPathComponent("victim.txt")
        try Data("private".utf8).write(to: victim)
        let escape = root.appendingPathComponent("escape", isDirectory: true)
        try fm.createSymbolicLink(at: escape, withDestinationURL: outside)
        let innerLink = root.appendingPathComponent("inner-link", isDirectory: true)
        try fm.createSymbolicLink(at: innerLink, withDestinationURL: inside)

        XCTAssertFalse(MinisPathContainment.isContained(
            escape.appendingPathComponent("victim.txt"),
            within: root
        ))
        XCTAssertTrue(MinisPathContainment.isContained(
            innerLink.appendingPathComponent("not-created-yet.txt"),
            within: root
        ))
    }

    func testRejectsPercentDecodedTraversal() throws {
        let sandbox = FileManager.default.temporaryDirectory
            .appendingPathComponent("minis-uri-containment-\(UUID().uuidString)", isDirectory: true)
        let root = sandbox.appendingPathComponent("attachments", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: sandbox) }

        let encoded = "%2e%2e/%2e%2e/outside.txt"
        let decoded = try XCTUnwrap(encoded.removingPercentEncoding)
        XCTAssertFalse(MinisPathContainment.isContained(
            root.appendingPathComponent(decoded),
            within: root
        ))
    }

    func testAttachmentXMLSerializerEscapesEveryAttributeValue() {
        let xml = AttachmentXMLSerializer.element("file", attributes: [
            ("name", "A & B < \"quoted\"> 'x'\nnext\t\r"),
            ("path", "/var/minis/attachments/safe.txt"),
        ])
        XCTAssertEqual(
            xml,
            "<file name=\"A &amp; B &lt; &quot;quoted&quot;&gt; &apos;x&apos;&#xA;next&#x9;&#xD;\" path=\"/var/minis/attachments/safe.txt\" />"
        )
    }
}
