import Foundation

/// Names in other alphabets as DNS has them (RFC 3492): пример.рф is xn--e1afmkfd.xn--p1ai.
/// Android has java.net.IDN for this, iOS has nothing before version 17.
enum Punycode {
    static func host(_ name: String) -> String {
        name.precomposedStringWithCompatibilityMapping.lowercased().components(separatedBy: ".").map { label in
            label.utf8.allSatisfy { $0 < 128 } ? label : "xn--" + encode(label)
        }.joined(separator: ".")
    }

    private static func encode(_ label: String) -> String {
        let input = label.unicodeScalars.map { Int($0.value) }
        var output = input.filter { $0 < 128 }.map { Character(UnicodeScalar(UInt8($0))) }
        let basic = output.count
        var handled = basic, n = 128, delta = 0, bias = 72
        if basic > 0 { output.append("-") }
        while handled < input.count {
            let next = input.filter { $0 >= n }.min() ?? n
            delta += (next - n) * (handled + 1)
            n = next
            for code in input {
                if code < n { delta += 1 }
                guard code == n else { continue }
                var q = delta, k = 36
                while true {
                    let t = k <= bias ? 1 : min(k - bias, 26)
                    if q < t { break }
                    output.append(digit(t + (q - t) % (36 - t)))
                    q = (q - t) / (36 - t)
                    k += 36
                }
                output.append(digit(q))
                bias = adapt(delta, points: handled + 1, first: handled == basic)
                delta = 0
                handled += 1
            }
            delta += 1
            n += 1
        }
        return String(output)
    }

    private static func digit(_ value: Int) -> Character {
        Character(UnicodeScalar(UInt8(value < 26 ? value + 97 : value + 22)))
    }

    private static func adapt(_ delta: Int, points: Int, first: Bool) -> Int {
        var delta = first ? delta / 700 : delta / 2, k = 0
        delta += delta / points
        while delta > 455 {
            delta /= 35
            k += 36
        }
        return k + 36 * delta / (delta + 38)
    }
}
