import { encodeFrame, FrameDecoder, message, uuid, type Frame } from './protocol.ts';

export type HotspotStatus = 'IDLE' | 'STARTING' | 'ACTIVE' | 'STOPPING' | 'FAILED' | 'UNSUPPORTED';

const statuses: readonly HotspotStatus[] = [
  'IDLE', 'STARTING', 'ACTIVE', 'STOPPING', 'FAILED', 'UNSUPPORTED',
];

const protocolErrors: Record<string, string> = {
  BUSY: 'The Android server is busy. Wait a moment and refresh the status.',
  INVALID_MESSAGE: 'The Android server could not read the command.',
  NOT_AUTHENTICATED: 'The Android server requires Bluetooth pairing. Reconnect and accept the system prompt.',
  PAIRING_REQUIRED: 'Reconnect and accept the Bluetooth pairing prompt on both devices.',
  PAIRING_REJECTED: 'Pairing was rejected. Reconnect to try again.',
  PRIVILEGED_INSTALL_REQUIRED: 'Check the privilege method in the Android server settings.',
  TETHERING_PERMISSION_DENIED: 'The Android server lacks permission to control the hotspot.',
  TETHERING_START_FAILED: 'Android could not start the hotspot. Check the server app for details.',
  TETHERING_STOP_FAILED: 'Android could not stop the hotspot. Check the server app for details.',
  TETHERING_UNSUPPORTED: 'The Android server reports that hotspot control is unavailable.',
  UNSUPPORTED_VERSION: 'This Android server uses a different BlueHotspot protocol version.',
};

interface SessionEvents {
  status: (status: HotspotStatus) => void;
  battery: (level: number) => void;
  warning: (message: string) => void;
  disconnected: (message: string) => void;
}

const requestTimeoutMs = 8_000;

interface PendingRequest {
  id: string;
  receive: (frame: Frame) => void;
  reject: (error: Error) => void;
}

export function chooseDevice(): Promise<BluetoothDevice> {
  return navigator.bluetooth.requestDevice({ filters: [{ services: [uuid.service] }] });
}

export class BluetoothSession {
  private readonly decoder = new FrameDecoder();
  private command?: BluetoothRemoteGATTCharacteristic;
  private notifications?: BluetoothRemoteGATTCharacteristic;
  private pending?: PendingRequest;
  private batteryRequest?: { id: string; legacyErrorDeadline: number };
  private writeQueue = Promise.resolve();
  private closed = false;
  readonly device: BluetoothDevice;
  private readonly events: SessionEvents;

  constructor(device: BluetoothDevice, events: SessionEvents) {
    this.device = device;
    this.events = events;
  }

  async open(): Promise<void> {
    this.device.addEventListener('gattserverdisconnected', this.onDisconnected);
    if (!this.device.gatt) throw new Error('The selected device does not provide a Bluetooth GATT connection.');
    const gatt = await this.device.gatt.connect();
    this.ensureOpen();
    const service = await gatt.getPrimaryService(uuid.service);
    this.command = await service.getCharacteristic(uuid.command);
    const info = await service.getCharacteristic(uuid.deviceInfo);
    // Reading the encrypted characteristic gives the OS an opportunity to pair.
    await info.readValue();
    this.ensureOpen();
    this.notifications = await service.getCharacteristic(uuid.event);
    this.ensureOpen();
    this.notifications.addEventListener('characteristicvaluechanged', this.onNotification);
    await this.notifications.startNotifications();

    const hello = await this.request(message.hello, message.helloAck);
    if (hello.payload !== 'v1') throw new Error('This Android server uses a different BlueHotspot protocol version.');
    await this.readStatus();
    const id = crypto.randomUUID();
    this.batteryRequest = { id, legacyErrorDeadline: performance.now() + requestTimeoutMs };
    void this.write({ type: message.getBattery, requestId: id, payload: '' }).catch(() => {
      this.batteryRequest = undefined;
    });
  }

  async readStatus(): Promise<HotspotStatus> {
    const frame = await this.request(message.getStatus, message.status);
    const status = this.statusFrom(frame);
    if (!status) throw new Error('The Android server returned an unrecognized hotspot status.');
    return status;
  }

  async setHotspot(enabled: boolean): Promise<void> {
    await this.write({ type: enabled ? message.start : message.stop, requestId: crypto.randomUUID(), payload: '' });
    const desired = enabled ? 'ACTIVE' : 'IDLE';
    const deadline = Date.now() + 20_000;
    // Terminal Android events are broadcast with new IDs. Confirm the result with GET_STATUS.
    while (Date.now() < deadline) {
      await new Promise(resolve => setTimeout(resolve, 1_000));
      const status = await this.readStatus();
      if (status === desired) return;
      if (status === 'UNSUPPORTED') throw new Error(protocolErrors.TETHERING_UNSUPPORTED);
      if (status === 'FAILED') {
        throw new Error(enabled ? protocolErrors.TETHERING_START_FAILED : protocolErrors.TETHERING_STOP_FAILED);
      }
    }
    throw new Error('Android did not confirm the requested hotspot state. Refresh the status before trying again.');
  }

  disconnect(): void {
    if (this.closed) return;
    this.closed = true;
    this.batteryRequest = undefined;
    this.notifications?.removeEventListener('characteristicvaluechanged', this.onNotification);
    this.device.removeEventListener('gattserverdisconnected', this.onDisconnected);
    this.pending?.reject(new Error('The Bluetooth connection closed.'));
    this.device.gatt?.disconnect();
  }

  private ensureOpen(): void {
    if (this.closed) throw new Error('The Bluetooth connection closed.');
  }

  private write(frame: Frame): Promise<void> {
    // Serialize GATT writes without holding up later writes until a reply arrives.
    const queued = this.writeQueue.then(async () => {
      this.ensureOpen();
      const characteristic = this.command;
      if (!characteristic) throw new Error('The Bluetooth command channel is unavailable.');
      const bytes = encodeFrame(frame);
      // All v1 commands here have empty payloads and fit in the default 20-byte ATT value.
      if (typeof characteristic.writeValueWithResponse === 'function') {
        await characteristic.writeValueWithResponse(bytes);
      } else {
        await characteristic.writeValue(bytes);
      }
    });
    this.writeQueue = queued.catch(() => undefined);
    return queued;
  }

  private async request(type: Frame['type'], responseType: Frame['type']): Promise<Frame> {
    this.ensureOpen();
    if (this.pending) throw new Error('Another Bluetooth request is already in progress.');
    const id = crypto.randomUUID();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const response = new Promise<Frame>((resolve, reject) => {
      timer = setTimeout(() => reject(new Error('The Android server did not respond over Bluetooth.')), requestTimeoutMs);
      this.pending = {
        id,
        receive: (frame) => {
          if (frame.type === message.error) {
            reject(new Error(protocolErrors[frame.payload] ?? `Android server error (${frame.payload}).`));
          } else if (frame.type === responseType) {
            resolve(frame);
          }
        },
        reject,
      };
    });
    try {
      const [frame] = await Promise.all([response, this.write({ type, requestId: id, payload: '' })]);
      return frame;
    } finally {
      clearTimeout(timer);
      this.pending = undefined;
    }
  }

  private handleBatteryReply(frame: Frame): boolean {
    const request = this.batteryRequest;
    if (!request) return false;
    if (frame.requestId === request.id && (frame.type === message.battery || frame.type === message.error)) {
      this.batteryRequest = undefined;
      if (frame.type === message.battery && /^\d{1,3}$/.test(frame.payload)) {
        const level = Number(frame.payload);
        if (level <= 100) this.events.battery(level);
      }
      return true;
    }
    // Older servers reject an unknown message type before decoding its request ID.
    if (frame.type === message.error && frame.payload === 'INVALID_MESSAGE'
      && frame.requestId !== this.pending?.id && performance.now() <= request.legacyErrorDeadline) {
      this.batteryRequest = undefined;
      return true;
    }
    return false;
  }

  private statusFrom(frame: Frame): HotspotStatus | undefined {
    switch (frame.type) {
      case message.starting: return 'STARTING';
      case message.ready: return 'ACTIVE';
      case message.failed: return 'FAILED';
      case message.stopped: return 'IDLE';
      case message.status: return statuses.find(status => status === frame.payload);
      case message.error: return frame.payload === 'TETHERING_UNSUPPORTED' ? 'UNSUPPORTED' : undefined;
    }
  }

  private onNotification = (): void => {
    const value = this.notifications?.value;
    if (!value || this.closed) return;
    try {
      for (const frame of this.decoder.append(new Uint8Array(value.buffer, value.byteOffset, value.byteLength))) {
        if (this.handleBatteryReply(frame)) continue;
        const status = this.statusFrom(frame);
        if (status) this.events.status(status);
        if (this.pending?.id === frame.requestId) {
          this.pending.receive(frame);
        } else if (frame.type === message.error) {
          this.events.warning(protocolErrors[frame.payload] ?? `Android server error (${frame.payload}).`);
        }
      }
    } catch {
      this.disconnect();
      this.events.disconnected('The Bluetooth message was incomplete or invalid. Reconnect to the Android server.');
    }
  };

  private onDisconnected = (): void => {
    this.disconnect();
    this.events.disconnected('The Android server disconnected. Keep the devices nearby and reconnect.');
  };
}
