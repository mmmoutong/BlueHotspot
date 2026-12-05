export const uuid = {
  service: '8b5f0001-7d3e-4e4a-9f1c-4b20f4e9a001',
  deviceInfo: '8b5f0002-7d3e-4e4a-9f1c-4b20f4e9a001',
  command: '8b5f0003-7d3e-4e4a-9f1c-4b20f4e9a001',
  event: '8b5f0004-7d3e-4e4a-9f1c-4b20f4e9a001',
};

export const message = {
  hello: 1,
  helloAck: 2,
  getStatus: 3,
  status: 4,
  start: 5,
  starting: 6,
  ready: 7,
  failed: 8,
  stop: 9,
  stopped: 10,
  ping: 11,
  pong: 12,
  error: 13,
  getVpnShare: 14,
  enableVpnShare: 15,
  disableVpnShare: 16,
  vpnShareStatus: 17,
} as const;

type MessageType = (typeof message)[keyof typeof message];

export interface Frame {
  type: MessageType;
  requestId: string;
  payload: string;
}

const version = 1;
const headerSize = 18;
const maxPayloadSize = 512;
const maxBodySize = headerSize + maxPayloadSize;
const utf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

export function encodeFrame(frame: Frame): Uint8Array<ArrayBuffer> {
  const payload = new TextEncoder().encode(frame.payload);
  if (payload.length > maxPayloadSize) throw new Error('BLE payload is too large.');
  if (!/^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i.test(frame.requestId)) {
    throw new Error('Invalid BLE request ID.');
  }

  const bytes = new Uint8Array(2 + headerSize + payload.length);
  new DataView(bytes.buffer).setUint16(0, headerSize + payload.length);
  bytes[2] = version;
  bytes[3] = frame.type;
  const hex = frame.requestId.replaceAll('-', '');
  for (let index = 0; index < 16; index += 1) {
    bytes[index + 4] = Number.parseInt(hex.slice(index * 2, index * 2 + 2), 16);
  }
  bytes.set(payload, 2 + headerSize);
  return bytes;
}

export class FrameDecoder {
  private buffer = new Uint8Array(0);

  append(fragment: Uint8Array): Frame[] {
    try {
      const bytes = new Uint8Array(this.buffer.length + fragment.length);
      if (bytes.length > maxBodySize * 4) throw new Error('BLE frame stream is too large.');
      bytes.set(this.buffer);
      bytes.set(fragment, this.buffer.length);

      const frames: Frame[] = [];
      const view = new DataView(bytes.buffer);
      let offset = 0;
      while (offset + 2 <= bytes.length) {
        const length = view.getUint16(offset);
        if (length < headerSize || length > maxBodySize) throw new Error('Invalid BLE frame length.');
        const end = offset + 2 + length;
        if (end > bytes.length) break;

        if (bytes[offset + 2] !== version) throw new Error('Unsupported BlueHotspot protocol version.');
        const type = Object.values(message).find(code => code === bytes[offset + 3]);
        if (type === undefined) throw new Error('Unknown BLE message type.');

        const hex = Array.from(bytes.subarray(offset + 4, offset + 20), byte =>
          byte.toString(16).padStart(2, '0')).join('');
        const requestId = [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16),
          hex.slice(16, 20), hex.slice(20)].join('-');
        frames.push({ type, requestId, payload: utf8.decode(bytes.subarray(offset + 20, end)) });
        offset = end;
      }
      this.buffer = bytes.slice(offset);
      return frames;
    } catch (error) {
      this.buffer = new Uint8Array(0);
      throw error;
    }
  }
}
