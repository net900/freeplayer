import Foundation
import JavaScriptCore

/// Public JavaScriptCore has no interrupt or heap-quota API. This executor is
/// for explicitly trusted pilot code only. A running timeout releases the
/// caller, then quarantines the process-wide V2 lane until process restart.
/// At most one JavaScript evaluation can remain stuck; legacy JS is separate.
final class LocalJsV2Runtime: @unchecked Sendable {
    static let shared = LocalJsV2Runtime()
    static let maxScriptBytes = 128 * 1024
    private static let maxResultBytes = 256 * 1024
    private static let maxInputBytes = 4 * 1024 * 1024

    private let queue = DispatchQueue(label: "fp.v2.js", qos: .userInitiated)
    private let watchdog = DispatchQueue(label: "fp.v2.watchdog", qos: .userInitiated)
    private let lock = NSLock()
    private var quarantined = false
    private var outstanding = 0

    private init() {}

    func evaluate(_ script: String, action: String, input: JSONObject = [:],
                  by operationDeadline: DispatchTime) async throws -> JSONObject {
        try Task.checkCancellation()
        guard script.utf8.count <= Self.maxScriptBytes, let text = jsonStringify(input),
              text.utf8.count <= Self.maxInputBytes else {
            throw SourceError("V2 脚本或输入无效", kind: .js)
        }
        let deadline = min(operationDeadline, .now() + .seconds(2))
        guard DispatchTime.now() < deadline else { throw Self.timeout }
        try reserve()
        let result: JSONObject = try await withCheckedThrowingContinuation { continuation in
            let job = Job(continuation, deadline: deadline, quarantine: { self.quarantine() })
            let timer = DispatchWorkItem { job.finish(.failure(Self.timeout), timeout: true) }
            watchdog.asyncAfter(deadline: deadline, execute: timer)
            queue.async {
                defer {
                    timer.cancel()
                    self.release()
                }
                guard job.begin() else {
                    job.finish(.failure(Self.timeout), timeout: true)
                    return
                }
                let result = Result {
                    guard !self.isQuarantined else {
                        throw SourceError("V2 试点运行时已停用，需重启进程", kind: .js)
                    }
                    return try Self.run(script, action: action, input: text)
                }
                job.finish(result)
            }
        }
        try Task.checkCancellation()
        return result
    }

    private var isQuarantined: Bool {
        lock.lock()
        defer { lock.unlock() }
        return quarantined
    }

    private func reserve() throws {
        lock.lock()
        defer { lock.unlock() }
        guard !quarantined else { throw SourceError("V2 试点运行时已停用，需重启进程", kind: .js) }
        guard outstanding < 8 else { throw SourceError("V2 试点运行时繁忙", kind: .js) }
        outstanding += 1
    }

    private func release() {
        lock.lock()
        outstanding -= 1
        lock.unlock()
    }

    private func quarantine() {
        lock.lock()
        quarantined = true
        lock.unlock()
    }

    private static var timeout: SourceError { SourceError("V2 JS 执行超时", kind: .timeout) }

    private final class Job: @unchecked Sendable {
        private let lock = NSLock()
        private var continuation: CheckedContinuation<JSONObject, Error>?
        private var running = false
        private let deadline: DispatchTime
        private let quarantine: () -> Void

        init(_ continuation: CheckedContinuation<JSONObject, Error>, deadline: DispatchTime,
             quarantine: @escaping () -> Void) {
            self.continuation = continuation
            self.deadline = deadline
            self.quarantine = quarantine
        }

        func begin() -> Bool {
            lock.lock()
            defer { lock.unlock() }
            guard continuation != nil, DispatchTime.now() < deadline else { return false }
            running = true
            return true
        }

        func finish(_ result: Result<JSONObject, Error>, timeout: Bool = false) {
            lock.lock()
            guard let continuation else { lock.unlock(); return }
            self.continuation = nil
            let expired = timeout || DispatchTime.now() >= deadline
            if expired && running { quarantine() }
            lock.unlock()
            continuation.resume(with: expired ? .failure(LocalJsV2Runtime.timeout) : result)
        }
    }

    private static func run(_ script: String, action: String, input: String) throws -> JSONObject {
        // Only strings cross the bridge. Every step gets a fresh context; explicit
        // JSON continuation state is the only bridge between steps. No host APIs.
        guard let ctx = JSContext(virtualMachine: JSVirtualMachine()),
              let dispatch = ctx.evaluateScript("""
                (function (parse, stringify) {
                  return function (action, input) {
                    'use strict';
                    if (typeof __FP_SOURCE_V2 !== 'object' || !__FP_SOURCE_V2) throw Error('source');
                    var s = __FP_SOURCE_V2;
                    if (typeof s.start !== 'function' || typeof s.resume !== 'function') throw Error('entry points');
                    var args = parse(input), result;
                    if (action === 'manifest') result = s.manifest;
                    else if (action === 'start') result = s.start(args.operation, args.args);
                    else if (action === 'resume') result = s.resume(args.state, args.response);
                    else throw Error('action');
                    var wire = stringify(result);
                    if (typeof wire !== 'string' || wire.length > \(maxResultBytes)) throw Error('output');
                    return wire;
                  };
                })(JSON.parse, JSON.stringify)
                """) else {
            throw SourceError("无法创建 V2 JS 运行时", kind: .js)
        }
        guard ctx.evaluateScript(script + "\n;void 0;") != nil, ctx.exception == nil,
              let value = dispatch.call(withArguments: [action, input]), ctx.exception == nil,
              value.isString, let wire = value.toString() else {
            throw SourceError("V2 JS 执行失败", kind: .js)
        }
        guard wire.utf8.count <= maxResultBytes, let object = parseJSONObject(wire) else {
            throw SourceError("V2 JS 结果无效或过大", kind: .parse)
        }
        return object
    }
}
