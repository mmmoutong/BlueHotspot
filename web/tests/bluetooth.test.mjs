import assert from 'node:assert/strict';
import { test } from 'node:test';
import { BluetoothSession } from '../src/bluetooth.ts';
import { encodeFrame, FrameDecoder, message, uuid } from '../src/protocol.ts';

function mockPeripheral({ legacyWrite = false, vpnSharing = false } = {}) {
  const device = new EventTarget();
  const notifications = new EventTarget();
  const operations = [];
  let hotspot = 'IDLE';
  let vpn = 'OFF';
  const decoder = new FrameDecoder();

  function notify(type, payload, requestId = crypto.randomUUID()) {
    const bytes = encodeFrame({ type, payload, requestId });
    for (let offset = 0; offset < bytes.length; offset += 20) {
      const chunk = bytes.subarray(offset, offset + 20);
      notifications.value = new DataView(chunk.buffer, chunk.byteOffset, chunk.byteLength);
      notifications.dispatchEvent(new Event('characteristicvaluechanged'));
    }
  }

  notifications.startNotifications = async () => operations.push('subscribe');
  const command = {
    [legacyWrite ? 'writeValue' : 'writeValueWithResponse']: async (bytes) => {
      assert.ok(bytes.length <= 20);
      const [frame] = decoder.append(bytes);
      if (!frame) return;
      operations.push(frame.type);
      if (frame.type === message.hello) {
        assert.equal(frame.payload, 'VPN_SHARE');
        notify(message.helloAck, vpnSharing ? 'v1+vpn-share' : 'v1', frame.requestId);
      }
      if (vpnSharing && frame.type === message.getVpnShare) {
        notify(message.vpnShareStatus, vpn, frame.requestId);
      }
      if (vpnSharing && frame.type === message.enableVpnShare) {
        vpn = 'ON';
        notify(message.vpnShareStatus, vpn, frame.requestId);
      }
      if (vpnSharing && frame.type === message.disableVpnShare) {
        vpn = 'OFF';
        notify(message.vpnShareStatus, vpn, frame.requestId);
      }
      if (frame.type === message.getStatus) {
        notify(message.status, hotspot, frame.requestId);
      }
      if (frame.type === message.start) {
        hotspot = 'ACTIVE';
        notify(message.ready, hotspot);
      }
      if (frame.type === message.stop) {
        hotspot = 'IDLE';
        notify(message.stopped, hotspot);
      }
    },
  };
  device.gatt = {
    connect: async () => device.gatt,
    disconnect: () => {},
    getPrimaryService: async (id) => {
      assert.equal(id, uuid.service);
      return {
        getCharacteristic: async (id) => ({
          [uuid.deviceInfo]: { readValue: async () => operations.push('encrypted read') },
          [uuid.command]: command,
          [uuid.event]: notifications,
        })[id],
      };
    },
  };
  return { device, operations, notify };
}

test('the session pairs through an encrypted read, subscribes, and confirms start and stop', async () => {
  const { device, operations } = mockPeripheral();
  const statuses = [];
  const vpnStatuses = [];
  const session = new BluetoothSession(device, {
    status: value => statuses.push(value),
    vpnStatus: value => vpnStatuses.push(value),
  });
  try {
    await session.open();
    await session.setHotspot(true);
    await session.setHotspot(false);
    assert.deepEqual(operations, ['encrypted read', 'subscribe', message.hello, message.getStatus,
      message.start, message.getStatus, message.stop, message.getStatus]);
    assert.deepEqual(statuses, ['IDLE', 'ACTIVE', 'ACTIVE', 'IDLE', 'IDLE']);
    assert.deepEqual(vpnStatuses, ['UNSUPPORTED']);
  } finally {
    session.disconnect();
  }
});

test('older Web Bluetooth write APIs work and disconnect removes notification listeners', async () => {
  const { device, notify } = mockPeripheral({ legacyWrite: true });
  const statuses = [];
  const disconnects = [];
  const session = new BluetoothSession(device, {
    status: (value) => statuses.push(value),
    disconnected: (text) => disconnects.push(text),
  });
  await session.open();
  device.dispatchEvent(new Event('gattserverdisconnected'));
  notify(message.ready, 'ACTIVE');
  assert.deepEqual(statuses, ['IDLE']);
  assert.equal(disconnects.length, 1);
  await assert.rejects(session.readStatus(), /connection closed/);
});

test('a negotiated VPN switch tracks responses and changes from other controllers', async () => {
  const { device, operations, notify } = mockPeripheral({ vpnSharing: true });
  const statuses = [];
  const session = new BluetoothSession(device, {
    status: () => {},
    vpnStatus: value => statuses.push(value),
  });
  try {
    await session.open();
    await session.setVpnSharing(true);
    notify(message.vpnShareStatus, 'WAITING_FOR_VPN');
    await session.setVpnSharing(false);
    assert.deepEqual(operations, ['encrypted read', 'subscribe', message.hello, message.getStatus,
      message.getVpnShare, message.enableVpnShare, message.disableVpnShare]);
    assert.deepEqual(statuses, ['OFF', 'ON', 'WAITING_FOR_VPN', 'OFF']);
  } finally {
    session.disconnect();
  }
});
