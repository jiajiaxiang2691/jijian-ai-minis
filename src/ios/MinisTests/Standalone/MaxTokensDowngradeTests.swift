#!/usr/bin/env swift
// MaxTokensDowngrade: a provider refusing the 128K default max_tokens gets a
// stepped-down re-send (the limit its message states, else half), never a
// hard failure; anything that is not that rejection — a 429, an auth error,
// the parameter-NAME complaint — is left to its own path.
//
// Run: swift MaxTokensDowngradeTests.swift   (needs swiftc)
import Foundation

var failures = 0
func check(_ label: String, _ cond: Bool) {
    print(cond ? "  ✅ \(label)" : "  ❌ \(label)")
    if !cond { failures += 1 }
}
let iosRoot = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
func source(_ rel: String) -> String {
    (try? String(contentsOf: iosRoot.appendingPathComponent(rel), encoding: .utf8)) ?? ""
}
func between(_ s: String, _ a: String, _ b: String) -> String? {
    guard let r0 = s.range(of: a), let r1 = s.range(of: b, range: r0.upperBound..<s.endIndex) else { return nil }
    return String(s[r0.upperBound..<r1.lowerBound])
}
func run(_ exe: String, _ args: [String]) -> (Int32, String) {
    let p = Process(); p.executableURL = URL(fileURLWithPath: exe); p.arguments = args
    let pipe = Pipe(); p.standardOutput = pipe; p.standardError = pipe
    do { try p.run() } catch { return (-1, "\(error)") }
    let d = pipe.fileHandleForReading.readDataToEndOfFile(); p.waitUntilExit()
    return (p.terminationStatus, String(decoding: d, as: UTF8.self))
}

let llmError = source("Providers/LLMError.swift")
guard let block = between(llmError, "// BEGIN MaxTokensDowngrade", "// END MaxTokensDowngrade") else {
    print("❌ the MaxTokensDowngrade block was not found"); exit(1)
}

let harness = #"""
import Foundation
var out: [String] = []
func R(_ k: String, _ v: Any) { out.append("R \(k)=\(v)") }
func n(_ msg: String, _ cur: Int, _ status: Int? = nil) -> String {
    MaxTokensDowngrade.nextTokens(message: msg, current: cur, statusCode: status).map(String.init) ?? "nil"
}
R("caps", "\(MaxTokensDowngrade.maxSteps)/\(MaxTokensDowngrade.minTokens)")
// Stated limits, one per provider spelling.
R("atMost", n("max_tokens is too large: 128000. This model supports at most 16384 completion tokens.", 128_000, 400))
R("anthropic", n("max_tokens: 128000 > 64000, which is the maximum allowed number of output tokens", 128_000))
R("gemini", n("maxOutputTokens must be less than or equal to 8192", 128_000, 400))
R("range", n("Invalid max_tokens value, valid range of max_tokens is [1, 8192]", 128_000, 400))
R("grouped", n("max_tokens exceeds the maximum allowed value of 16,384", 128_000, 400))
// No stated limit: halve, floored at 256, nil at the floor.
R("halve", n("max_completion_tokens is invalid for this model", 128_000, 400))
R("floor", n("max_tokens too large", 512, 400))
R("atFloor", n("max_tokens too large", 256, 400))
// A stated limit above what was sent is not usable: halve instead.
R("statedAbove", n("max_tokens must be less than or equal to 200000", 128_000, 400))
// Not this rejection.
R("paramName", n("Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.", 128_000, 400))
R("marked401", n("[401] max_tokens invalid", 128_000))
R("status429", n("max_tokens invalid", 128_000, 429))
R("rateLimit", n("rate limit exceeded, retry later", 128_000, 429))
R("context", n("context length exceeded: prompt too large", 128_000, 400))
print(out.joined(separator: "\n"))
"""#

let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("maxtok-\(UUID().uuidString)")
try FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: tmp) }
let files = [("block.swift", "import Foundation\n" + block), ("main.swift", harness)]
for (name, text) in files { try text.write(to: tmp.appendingPathComponent(name), atomically: true, encoding: .utf8) }
let bin = tmp.appendingPathComponent("t")
let (cc, ccOut) = run("/usr/bin/xcrun", ["swiftc"] + files.map { tmp.appendingPathComponent($0.0).path } + ["-o", bin.path])
print("0. Compile")
check("the shipping MaxTokensDowngrade block compiles on its own", cc == 0)
if cc != 0 { print(ccOut); exit(1) }
let (rc, out) = run(bin.path, [])
check("runner exited", rc == 0)
if rc != 0 { print(out) }
var r: [String: String] = [:]
for line in out.split(separator: "\n") where line.hasPrefix("R ") {
    let kv = line.dropFirst(2).split(separator: "=", maxSplits: 1).map(String.init)
    if kv.count == 2 { r[kv[0]] = kv[1] }
}

print("\n1. Stated limits win")
check("at most 16384", r["atMost"] == "16384")
check("Anthropic '128000 > 64000' with no status code", r["anthropic"] == "64000")
check("Gemini less-than-or-equal 8192", r["gemini"] == "8192")
check("valid range [1, 8192]", r["range"] == "8192")
check("grouped digits 16,384", r["grouped"] == "16384")

print("\n2. Halving and the floor")
check("no stated limit halves 128K to 64K", r["halve"] == "64000")
check("512 steps to the 256 floor", r["floor"] == "256")
check("at the floor there is no next step", r["atFloor"] == "nil")
check("a stated limit above the sent value is ignored, halving applies", r["statedAbove"] == "64000")
check("at most 4 steps, floor 256", r["caps"] == "4/256")

print("\n3. Not this rejection")
check("the parameter-name complaint is not stepped down", r["paramName"] == "nil")
check("a [401] marker rules it out", r["marked401"] == "nil")
check("a known 429 status rules it out", r["status429"] == "nil")
check("a plain rate limit is untouched", r["rateLimit"] == "nil")
check("a context overflow is untouched", r["context"] == "nil")

print("\n4. Wiring")
let fb = source("Agent/Chat/AIChatViewModel+Fallback.swift")
let misc = source("Agent/Chat/AIChatViewModel+Misc.swift")
check("the fallback ladder applies the downgrade and re-sends the same member",
      fb.contains("applyMaxTokensDowngrade") && misc.contains("func applyMaxTokensDowngrade"))
check("the override feeds the next request's budget",
      misc.contains("maxTokensDowngradeOverrides"))

print(failures == 0 ? "\nALL PASSED" : "\n\(failures) FAILED")
exit(failures == 0 ? 0 : 1)
