import { encodeFrame, FrameDecoder, message, uuid, type Frame } from './protocol.ts';

export const vpnShareLabels = {
  UNSUPPORTED: 'Update the Android server to use VPN sharing.',
  ROOT_REQUIRED: 'Select and authorize Root on the Android server.',
  HOTSPOT_REQUIRED: 'Start the Wi-Fi hotspot first.',
  OFFLOAD_ACTIVE: 'Tethering offload must be disabled on the Android server.',
  NO_VPN: 'Connect a VPN with an IPv4 default route and DNS.',
  WAITING_FOR_VPN: 'VPN unavailable. Hotspot internet is blocked.',
  FAILED: 'Android could not set up VPN sharing.',
  CLEANUP_FAILED: 'VPN rule cleanup failed. Try turning sharing off again.',
  OFF: 'Off',
  ON: 'On',
} as const;
export type VpnShareStatus = keyof typeof vpnShareLabels;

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
  vpnStatus?: (status: VpnShareStatus) => void;
  warning: (message: string) => void;
  disconnected: (message: string) => void;
}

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
  private closed = false;
  private supportsVpnSharing = false;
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

    const hello = await this.request(message.hello, message.helloAck, 'VPN_SHARE');
    this.supportsVpnSharing = hello.payload === 'v1+vpn-share';
    if (!this.supportsVpnSharing && hello.payload !== 'v1') {
      throw new Error('This Android server uses a different BlueHotspot protocol version.');
    }
    await this.refresh();
  }

  async refresh(): Promise<void> {
    await this.readStatus();
    if (this.supportsVpnSharing) {
      await this.request(message.getVpnShare, message.vpnShareStatus);
    } else {
      this.events.vpnStatus?.('UNSUPPORTED');
    }
  }

  async setVpnSharing(enabled: boolean): Promise<void> {
    if (!this.supportsVpnSharing) throw new Error(vpnShareLabels.UNSUPPORTED);
    try {
      await this.request(
        enabled ? message.enableVpnShare : message.disableVpnShare,
        message.vpnShareStatus, '', 45_000,
      );
    } catch (error) {
      if (!this.closed) {
        await this.request(message.getVpnShare, message.vpnShareStatus).catch(() => undefined);
      }
      throw error;
    }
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
    this.notifications?.removeEventListener('characteristicvaluechanged', this.onNotification);
    this.device.removeEventListener('gattserverdisconnected', this.onDisconnected);
    this.pending?.reject(new Error('The Bluetooth connection closed.'));
    this.device.gatt?.disconnect();
  }

  private ensureOpen(): void {
    if (this.closed) throw new Error('The Bluetooth connection closed.');
  }

  private async write(frame: Frame): Promise<void> {
    this.ensureOpen();
    const characteristic = this.command;
    if (!characteristic) throw new Error('The Bluetooth command channel is unavailable.');
    const bytes = encodeFrame(frame);
    for (let offset = 0; offset < bytes.length; offset += 20) {
      this.ensureOpen();
      const chunk = bytes.slice(offset, offset + 20);
      if (typeof characteristic.writeValueWithResponse === 'function') {
        await characteristic.writeValueWithResponse(chunk);
      } else {
        await characteristic.writeValue(chunk);
      }
    }
  }

  private async request(
    type: Frame['type'], responseType: Frame['type'], payload = '', timeout = 8_000,
  ): Promise<Frame> {
    this.ensureOpen();
    if (this.pending) throw new Error('Another Bluetooth request is already in progress.');
    const id = crypto.randomUUID();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const response = new Promise<Frame>((resolve, reject) => {
      timer = setTimeout(() => reject(new Error('The Android server did not respond over Bluetooth.')), timeout);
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
      const [frame] = await Promise.all([response, this.write({ type, requestId: id, payload })]);
      return frame;
    } finally {
      clearTimeout(timer);
      this.pending = undefined;
    }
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
        const status = this.statusFrom(frame);
        if (status) this.events.status(status);
        if (frame.type === message.vpnShareStatus && Object.hasOwn(vpnShareLabels, frame.payload)) {
          this.events.vpnStatus?.(frame.payload as VpnShareStatus);
        }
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
