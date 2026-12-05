import CoreBluetooth
import Combine
import Foundation

struct DiscoveredBluetoothDevice: Identifiable, Equatable {
    let id: UUID
    let name: String
    let rssi: Int
}

enum VpnShareStatus: String {
    case unsupported = "UNSUPPORTED"
    case rootRequired = "ROOT_REQUIRED"
    case hotspotRequired = "HOTSPOT_REQUIRED"
    case offloadActive = "OFFLOAD_ACTIVE"
    case noVpn = "NO_VPN"
    case waitingForVpn = "WAITING_FOR_VPN"
    case failed = "FAILED"
    case cleanupFailed = "CLEANUP_FAILED"
    case off = "OFF"
    case on = "ON"

    var label: String {
        switch self {
        case .unsupported: "Update the Android server to use VPN sharing."
        case .rootRequired: "Select and authorize Root on the Android server."
        case .hotspotRequired: "Start the Wi-Fi hotspot first."
        case .offloadActive: "Tethering offload must be disabled on the Android server."
        case .noVpn: "Connect a VPN with an IPv4 default route and DNS."
        case .waitingForVpn: "VPN unavailable. Hotspot internet is blocked."
        case .failed: "Android could not set up VPN sharing."
        case .cleanupFailed: "VPN rule cleanup failed. Try turning sharing off again."
        case .off: "Off"
        case .on: "On"
        }
    }

    var enabled: Bool { self == .on || self == .waitingForVpn || self == .cleanupFailed }
    var canChange: Bool { self != .unsupported && self != .rootRequired && self != .hotspotRequired }
}

final class BluetoothCentral: NSObject, ObservableObject {
    @Published private(set) var state: CBManagerState = .unknown
    @Published private(set) var isConnected = false
    @Published private(set) var hotspotState = "Unknown"
    @Published private(set) var vpnShareStatus: VpnShareStatus?
    @Published private(set) var vpnSharePending = false
    private var vpnRequestId: UUID?
    private var vpnRequestTimer: Timer?
    @Published private(set) var lastError: String?
    @Published private(set) var deviceName: String?
    @Published private(set) var discoveredDevices: [DiscoveredBluetoothDevice] = []
    @Published private(set) var connectingDeviceID: UUID?
    @Published var autoConnectEnabled: Bool {
        didSet {
            UserDefaults.standard.set(autoConnectEnabled, forKey: Self.autoConnectEnabledKey)
            if autoConnectEnabled {
                attemptAutomaticConnection()
            }
        }
    }

    private var manager: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var discoveredPeripherals: [UUID: CBPeripheral] = [:]
    private var commandCharacteristic: CBCharacteristic?
    private var eventCharacteristic: CBCharacteristic?
    private var decoder = BleFrameDecoder()
    private var writeQueue: [Data] = []
    private var writeInProgress = false
    private var helloSent = false
    private var automaticConnectionAttempted = false
    private var rssiTimer: Timer?

    private static let preferredDeviceIDKey = "preferredBluetoothDeviceID"
    private static let autoConnectEnabledKey = "autoConnectEnabled"

    override init() {
        autoConnectEnabled = UserDefaults.standard.object(forKey: Self.autoConnectEnabledKey) as? Bool ?? true
        super.init()
        manager = CBCentralManager(delegate: self, queue: .main)
    }

    func startScanning() {
        guard manager.state == .poweredOn else {
            lastError = "Bluetooth is unavailable"
            return
        }
        lastError = nil
        manager.stopScan()
        discoveredDevices.removeAll()
        discoveredPeripherals.removeAll()
        automaticConnectionAttempted = false
        manager.scanForPeripherals(
            withServices: [BleUuids.service],
            options: [CBCentralManagerScanOptionAllowDuplicatesKey: false],
        )
    }

    func connect(to device: DiscoveredBluetoothDevice) {
        guard manager.state == .poweredOn else {
            lastError = "Bluetooth is unavailable"
            return
        }
        guard let peripheral = discoveredPeripherals[device.id] else {
            lastError = "Device is no longer available"
            return
        }

        manager.stopScan()
        lastError = nil
        connectingDeviceID = device.id
        deviceName = device.name
        UserDefaults.standard.set(device.id.uuidString, forKey: Self.preferredDeviceIDKey)
        automaticConnectionAttempted = true

        if let current = self.peripheral, current.identifier != device.id, current.state != .disconnected {
            manager.cancelPeripheralConnection(current)
        }

        self.peripheral = peripheral
        if peripheral.state == .connected {
            isConnected = true
            connectingDeviceID = nil
            startRSSIUpdates(for: peripheral)
            sendHelloIfReady()
            return
        }
        manager.connect(peripheral, options: nil)
    }

    func disconnect() {
        stopRSSIUpdates()
        connectingDeviceID = nil
        if let peripheral { manager.cancelPeripheralConnection(peripheral) }
    }

    func setVpnSharing(_ enabled: Bool) {
        guard isConnected, vpnShareStatus?.canChange == true, vpnRequestId == nil else { return }
        let id = UUID()
        vpnRequestId = id
        vpnSharePending = true
        lastError = nil
        send(BleFrame(type: enabled ? .enableVpnShare : .disableVpnShare, requestId: id, payload: ""))
        vpnRequestTimer = Timer.scheduledTimer(
            timeInterval: 45,
            target: self,
            selector: #selector(vpnRequestTimedOut(_:)),
            userInfo: nil,
            repeats: false
        )
    }

    @objc private func vpnRequestTimedOut(_ timer: Timer) {
        guard timer === vpnRequestTimer else { return }
        finishVpnRequest()
        lastError = "Android did not confirm the VPN sharing change."
        send(BleFrame(type: .getVpnShare, requestId: UUID(), payload: ""))
    }

    private func finishVpnRequest() {
        vpnRequestTimer?.invalidate()
        vpnRequestTimer = nil
        vpnRequestId = nil
        vpnSharePending = false
    }

    func startHotspot() {
        send(BleFrame(type: .startHotspot, requestId: UUID(), payload: ""))
    }

    func stopHotspot() {
        send(BleFrame(type: .stopHotspot, requestId: UUID(), payload: ""))
    }

    private func send(_ frame: BleFrame) {
        guard commandCharacteristic != nil else {
            lastError = "Not connected to an Android device"
            return
        }
        do {
            let encoded = try BleFrameCodec.encode(frame)
            var offset = 0
            while offset < encoded.count {
                let end = min(offset + 180, encoded.count)
                writeQueue.append(encoded.subdata(in: offset..<end))
                offset = end
            }
            pumpWrites()
        } catch {
            lastError = "Unable to encode BLE message"
        }
    }

    private func pumpWrites() {
        guard !writeInProgress, let peripheral, let characteristic = commandCharacteristic, !writeQueue.isEmpty else { return }
        writeInProgress = true
        peripheral.writeValue(writeQueue.removeFirst(), for: characteristic, type: .withResponse)
    }

    private func sendHelloIfReady() {
        guard !helloSent, commandCharacteristic != nil, eventCharacteristic?.isNotifying == true else { return }
        helloSent = true
        send(BleFrame(type: .hello, requestId: UUID(), payload: "VPN_SHARE"))
        send(BleFrame(type: .getStatus, requestId: UUID(), payload: ""))
    }

    private func attemptAutomaticConnection() {
        guard autoConnectEnabled,
              !automaticConnectionAttempted,
              manager.state == .poweredOn,
              let preferredDeviceIDString = UserDefaults.standard.string(forKey: Self.preferredDeviceIDKey),
              let device = discoveredDevices.first(where: { $0.id.uuidString == preferredDeviceIDString }),
              discoveredPeripherals[device.id] != nil else { return }

        connect(to: device)
    }

    private func startRSSIUpdates(for peripheral: CBPeripheral) {
        stopRSSIUpdates()
        peripheral.readRSSI()
        rssiTimer = Timer.scheduledTimer(withTimeInterval: 2.0, repeats: true) { [weak self, weak peripheral] _ in
            guard let self, let peripheral, self.isConnected else { return }
            peripheral.readRSSI()
        }
    }

    private func stopRSSIUpdates() {
        rssiTimer?.invalidate()
        rssiTimer = nil
    }

    private func updateRSSI(_ rssi: NSNumber, for peripheral: CBPeripheral) {
        guard let index = discoveredDevices.firstIndex(where: { $0.id == peripheral.identifier }) else { return }
        let current = discoveredDevices[index]
        discoveredDevices[index] = DiscoveredBluetoothDevice(
            id: current.id,
            name: current.name,
            rssi: rssi.intValue,
        )
    }

    private func apply(_ frame: BleFrame) {
        switch frame.type {
        case .helloAck:
            if frame.payload == "v1+vpn-share" {
                send(BleFrame(type: .getVpnShare, requestId: UUID(), payload: ""))
            } else {
                vpnShareStatus = .unsupported
            }
        case .vpnShareStatus:
            vpnShareStatus = VpnShareStatus(rawValue: frame.payload)
            if frame.requestId == vpnRequestId { finishVpnRequest() }
        case .pong:
            break
        case .status:
            hotspotState = frame.payload
        case .hotspotStarting:
            hotspotState = "STARTING"
        case .hotspotReady:
            hotspotState = "ACTIVE"
        case .hotspotStopped:
            hotspotState = "IDLE"
        case .hotspotFailed:
            hotspotState = "FAILED"
            lastError = frame.payload.isEmpty ? "Hotspot operation failed" : frame.payload
        case .error:
            if frame.requestId == vpnRequestId { finishVpnRequest() }
            lastError = frame.payload
        default:
            break
        }
    }

    private func updateDiscoveredDevice(_ device: DiscoveredBluetoothDevice) {
        if let index = discoveredDevices.firstIndex(where: { $0.id == device.id }) {
            discoveredDevices[index] = device
        } else {
            discoveredDevices.append(device)
        }
        discoveredDevices.sort {
            $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending
        }
    }
}

extension BluetoothCentral: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        state = central.state
        if central.state == .poweredOn {
            startScanning()
        } else {
            stopRSSIUpdates()
            isConnected = false
            hotspotState = "Unknown"
            vpnShareStatus = nil
            finishVpnRequest()
            connectingDeviceID = nil
            discoveredDevices.removeAll()
            discoveredPeripherals.removeAll()
        }
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber,
    ) {
        discoveredPeripherals[peripheral.identifier] = peripheral
        let name = peripheral.name
            ?? (advertisementData[CBAdvertisementDataLocalNameKey] as? String)
            ?? "Android device"
        let device = DiscoveredBluetoothDevice(id: peripheral.identifier, name: name, rssi: RSSI.intValue)
        updateDiscoveredDevice(device)
        if autoConnectEnabled,
           let preferredDeviceIDString = UserDefaults.standard.string(forKey: Self.preferredDeviceIDKey),
           peripheral.identifier.uuidString == preferredDeviceIDString,
           !isConnected,
           connectingDeviceID == nil {
            connect(to: device)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        isConnected = true
        connectingDeviceID = nil
        lastError = nil
        deviceName = peripheral.name ?? deviceName ?? "Android device"
        helloSent = false
        vpnShareStatus = nil
        finishVpnRequest()
        decoder = BleFrameDecoder()
        writeQueue.removeAll()
        writeInProgress = false
        peripheral.delegate = self
        startRSSIUpdates(for: peripheral)
        peripheral.discoverServices([BleUuids.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        if self.peripheral?.identifier == peripheral.identifier {
            stopRSSIUpdates()
            isConnected = false
            connectingDeviceID = nil
        }
        lastError = error?.localizedDescription ?? "Unable to connect"
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if self.peripheral?.identifier == peripheral.identifier {
            stopRSSIUpdates()
            isConnected = false
            vpnShareStatus = nil
            finishVpnRequest()
            commandCharacteristic = nil
            eventCharacteristic = nil
            helloSent = false
            connectingDeviceID = nil
            self.peripheral = nil
        }
        if let error { lastError = error.localizedDescription }
    }
}

extension BluetoothCentral: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        if let error { lastError = error.localizedDescription; return }
        guard let service = peripheral.services?.first(where: { $0.uuid == BleUuids.service }) else {
            lastError = "BlueHotspot service not found"
            return
        }
        peripheral.discoverCharacteristics([BleUuids.command, BleUuids.event], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        if let error { lastError = error.localizedDescription; return }
        for characteristic in service.characteristics ?? [] {
            if characteristic.uuid == BleUuids.command { commandCharacteristic = characteristic }
            if characteristic.uuid == BleUuids.event {
                eventCharacteristic = characteristic
                peripheral.setNotifyValue(true, for: characteristic)
            }
        }
        sendHelloIfReady()
    }

    func peripheral(_ peripheral: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?) {
        guard error == nil else { return }
        updateRSSI(RSSI, for: peripheral)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        if let error { lastError = error.localizedDescription; return }
        sendHelloIfReady()
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        if let error { lastError = error.localizedDescription; return }
        guard self.peripheral === peripheral, characteristic.uuid == BleUuids.event,
              let value = characteristic.value else { return }
        do {
            for frame in try decoder.append(value) { apply(frame) }
        } catch {
            lastError = "Invalid message received from Android"
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        writeInProgress = false
        if let error { lastError = error.localizedDescription }
        pumpWrites()
    }
}
