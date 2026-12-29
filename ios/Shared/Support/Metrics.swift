import Darwin
import Foundation

/// Load of this process for the developer diagnostics: CPU, memory and storage. Used by the app and,
/// through TunnelStatus, by the extension, whose memory iOS limits to about 50 MB.
final class Metrics {
    private var lastCPU: Double?
    private var lastWall: Date?

    /// Memory the system charges to the process (what Xcode's gauge and the jetsam limit use).
    static func memory() -> Int64 {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
        let result = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
            }
        }
        return result == KERN_SUCCESS ? Int64(info.phys_footprint) : -1
    }

    /// Number of threads, a hint at cgo threads that Go keeps.
    static func threads() -> Int {
        var list: thread_act_array_t?
        var count: mach_msg_type_number_t = 0
        guard task_threads(mach_task_self_, &list, &count) == KERN_SUCCESS, let list else { return -1 }
        for i in 0..<Int(count) { mach_port_deallocate(mach_task_self_, list[i]) }
        vm_deallocate(mach_task_self_, vm_address_t(UInt(bitPattern: list)), vm_size_t(Int(count) * MemoryLayout<thread_t>.stride))
        return Int(count)
    }

    /// CPU time of the whole process in seconds, all threads together.
    private static func cpuTime() -> Double {
        var usage = rusage()
        guard getrusage(RUSAGE_SELF, &usage) == 0 else { return 0 }
        func seconds(_ t: timeval) -> Double { Double(t.tv_sec) + Double(t.tv_usec) / 1_000_000 }
        return seconds(usage.ru_utime) + seconds(usage.ru_stime)
    }

    /// CPU load since the previous call, in percent of one core (200 % = two cores busy).
    func cpu() -> Double {
        let now = Date(), time = Self.cpuTime()
        defer { lastCPU = time; lastWall = now }
        guard let lastCPU, let lastWall, now.timeIntervalSince(lastWall) > 0.2 else { return 0 }
        return max(0, (time - lastCPU) / now.timeIntervalSince(lastWall) * 100)
    }

    /// Bytes the app keeps on the device: its own container and the group shared with the extension.
    static func storage() -> Int64 {
        let manager = FileManager.default
        var roots = [URL(fileURLWithPath: NSHomeDirectory())]
        if let group = manager.containerURL(forSecurityApplicationGroupIdentifier: Shared.appGroup) { roots.append(group) }
        var total: Int64 = 0
        for root in roots {
            guard let items = manager.enumerator(at: root, includingPropertiesForKeys: [.totalFileAllocatedSizeKey, .isRegularFileKey]) else { continue }
            for case let url as URL in items {
                guard let values = try? url.resourceValues(forKeys: [.totalFileAllocatedSizeKey, .isRegularFileKey]),
                      values.isRegularFile == true else { continue }
                total += Int64(values.totalFileAllocatedSize ?? 0)
            }
        }
        return total
    }

    /// Free space on the device that the system would give to an app.
    static func freeSpace() -> Int64 {
        let home = URL(fileURLWithPath: NSHomeDirectory())
        if let values = try? home.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]),
           let free = values.volumeAvailableCapacityForImportantUsage { return free }
        return -1
    }
}
