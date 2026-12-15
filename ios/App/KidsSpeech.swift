import Foundation

enum KidsSpeech {
  static let maxAudioBytes = 8 * 1024 * 1024
  private static let config = #"{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"#

  enum Failure: Error {
    case invalidRequest
    case invalidAudio
  }

  struct Input: Decodable {
    let text: String
    let voice: String
    let rate: Int
    let pitch: Int
    let edge: [String: String]

    func ssml() throws -> String {
      guard !text.isEmpty, text.count <= 1000, (-50...50).contains(rate), (-50...50).contains(pitch),
            voice.range(of: #"\A[a-z]{2}-[A-Z]{2}-[a-zA-Z]+Neural\z"#, options: .regularExpression) != nil
      else { throw Failure.invalidRequest }
      let content = text.replacingOccurrences(of: #"[\x00-\x08\x0b\x0c\x0e-\x1f]"#, with: " ", options: .regularExpression)
        .replacingOccurrences(of: "&", with: "&amp;")
        .replacingOccurrences(of: "<", with: "&lt;")
        .replacingOccurrences(of: ">", with: "&gt;")
      func signed(_ value: Int) -> String { value < 0 ? String(value) : "+\(value)" }
      return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
        "<voice name='Microsoft Server Speech Text to Speech Voice (\(voice.prefix(5)), \(voice.dropFirst(6)))'>" +
        "<prosody pitch='\(signed(pitch))Hz' rate='\(signed(rate))%' volume='+0%'>\(content)</prosody></voice></speak>"
    }

    func parameter(_ name: String) throws -> String {
      guard let value = edge[name], !value.isEmpty, value.utf8.count <= 1024,
            value.rangeOfCharacter(from: .controlCharacters) == nil else { throw Failure.invalidRequest }
      return value
    }
  }

  private static func id() -> String {
    UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
  }

  // 只向固定的合成服务发送题目原文，不附加题库的设备凭证。
  static func synthesize(_ input: Input, session: URLSession) async throws -> Data {
    let payload = try input.ssml()
    let timestamp = try input.parameter("timestamp")
    var url = URLComponents()
    url.scheme = "wss"
    url.host = "speech.platform.bing.com"
    url.path = "/consumer/speech/synthesize/readaloud/edge/v1"
    url.queryItems = [
      URLQueryItem(name: "TrustedClientToken", value: try input.parameter("client")),
      URLQueryItem(name: "ConnectionId", value: id()),
      URLQueryItem(name: "Sec-MS-GEC", value: try input.parameter("gec")),
      URLQueryItem(name: "Sec-MS-GEC-Version", value: try input.parameter("version")),
    ]
    guard let target = url.url else { throw Failure.invalidRequest }
    var request = URLRequest(url: target, timeoutInterval: 8)
    request.setValue(try input.parameter("origin"), forHTTPHeaderField: "Origin")
    request.setValue(try input.parameter("agent"), forHTTPHeaderField: "User-Agent")
    request.setValue("en-US,en;q=0.9", forHTTPHeaderField: "Accept-Language")
    request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
    request.setValue("no-cache", forHTTPHeaderField: "Pragma")
    let socket = session.webSocketTask(with: request)
    let timeout = DispatchWorkItem { socket.cancel() }
    DispatchQueue.global().asyncAfter(deadline: .now() + 25, execute: timeout)
    defer {
      timeout.cancel()
      socket.cancel()
    }
    socket.resume()
    try await socket.send(.string("X-Timestamp:\(timestamp)\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n\(config)\r\n"))
    try await socket.send(.string("X-RequestId:\(id())\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:\(timestamp)Z\r\nPath:ssml\r\n\r\n\(payload)"))
    var audio = Data()
    while true {
      switch try await socket.receive() {
      case let .data(frame):
        try append(frame, to: &audio)
      case let .string(text):
        if text.components(separatedBy: "\r\n\r\n").first?.components(separatedBy: "\r\n").contains("Path:turn.end") == true {
          guard !audio.isEmpty else { throw Failure.invalidAudio }
          return audio
        }
      @unknown default:
        throw Failure.invalidAudio
      }
    }
  }

  static func append(_ frame: Data, to audio: inout Data) throws {
    guard frame.count >= 2 else { throw Failure.invalidAudio }
    let length = frame.prefix(2).reduce(0) { $0 * 256 + Int($1) }
    let body = frame.dropFirst(2)
    guard body.count >= length, body.count - length <= maxAudioBytes - audio.count,
          let headers = String(data: body.prefix(length), encoding: .utf8)?.components(separatedBy: "\r\n"),
          headers.contains("Path:audio") else { throw Failure.invalidAudio }
    guard body.count > length else { return }
    guard headers.contains("Content-Type:audio/mpeg") else { throw Failure.invalidAudio }
    audio.append(body.dropFirst(length))
  }

  static func uploadRequest(headers: [String: String], audio: Data) throws -> URLRequest {
    guard !audio.isEmpty, audio.count <= maxAudioBytes,
          let address = headers["x-kids-url"], let url = URL(string: address),
          ["http", "https"].contains(url.scheme?.lowercased()), url.host != nil,
          url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
          url.path.range(of: #"/api/device/tasks/[a-zA-Z0-9_-]+/speech\z"#, options: .regularExpression) != nil,
          let token = headers["x-kids-token"], let issue = headers["x-kids-issue"], let lease = headers["x-kids-lease"],
          issue.count <= 80, lease.count <= 128, token.count <= 512,
          [issue, token, lease].allSatisfy({ $0.range(of: #"\A[A-Za-z0-9_.-]+\z"#, options: .regularExpression) != nil })
    else { throw Failure.invalidRequest }
    var request = URLRequest(url: url, timeoutInterval: 20)
    request.httpMethod = "POST"
    request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
    let boundary = UUID().uuidString
    request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
    var data = Data()
    for (field, value) in [("issue_id", issue), ("lease", lease)] {
      data.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"\(field)\"\r\n\r\n\(value)\r\n".utf8)
    }
    data.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.mp3\"\r\nContent-Type: audio/mpeg\r\n\r\n".utf8)
    data.append(audio)
    data.append(contentsOf: "\r\n--\(boundary)--\r\n".utf8)
    request.httpBody = data
    return request
  }
}
