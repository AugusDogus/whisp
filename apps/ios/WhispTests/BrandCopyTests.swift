import Foundation
import Testing

/// The brand is lowercase "whisp" in every user-facing string, including at
/// the start of a sentence (AGENTS.md, Branding).
@Suite struct BrandCopyTests {
  @Test func stringLiteralsNeverCapitalizeTheBrand() throws {
    let sources = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
      .appending(path: "Whisp", directoryHint: .isDirectory)
    let files = try #require(FileManager.default.enumerator(at: sources, includingPropertiesForKeys: nil))
      .compactMap { $0 as? URL }
      .filter { $0.pathExtension == "swift" }
    #expect(!files.isEmpty, "found no sources under \(sources.path)")

    // A string literal's body, then the brand as a whole word ("WhispCore"
    // and "openWhisps" are identifiers, not copy).
    let literal = /"(?:[^"\\\n]|\\.)*"/
    let brand = /\bWhisps?\b/
    var offenders: [String] = []
    for file in files {
      let lines = try String(contentsOf: file, encoding: .utf8).split(separator: "\n", omittingEmptySubsequences: false)
      for (index, line) in lines.enumerated() where !line.trimmingCharacters(in: .whitespaces).hasPrefix("//") {
        for match in line.matches(of: literal) where match.output.contains(brand) {
          offenders.append("\(file.lastPathComponent):\(index + 1) \(match.output)")
        }
      }
    }
    #expect(offenders.isEmpty, "Use lowercase \"whisp\" in copy:\n\(offenders.joined(separator: "\n"))")
  }
}
