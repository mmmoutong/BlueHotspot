import assert from 'node:assert/strict';
import { test } from 'node:test';
import { encodeFrame, FrameDecoder, message } from '../src/protocol.ts';

const requestId = '00112233-4455-6677-8899-aabbccddeeff';

test('an empty command matches the v1 wire format and fits the default ATT payload', () => {
  const frame = { type: message.start, requestId, payload: '' };
  assert.deepEqual(Buffer.from(encodeFrame(frame)), Buffer.from('0012010500112233445566778899aabbccddeeff', 'hex'));
});

test('the decoder handles split headers, split UTF-8 and multiple messages in a notification', () => {
  const hello = { type: message.helloAck, requestId, payload: 'v1' };
  const status = { type: message.status, requestId, payload: '状态' };
  const frames = Buffer.concat([encodeFrame(hello), encodeFrame(status)]);
  const decoder = new FrameDecoder();
  assert.deepEqual(decoder.append(frames.subarray(0, 1)), []);
  assert.deepEqual(decoder.append(frames.subarray(1, 20)), []);
  assert.deepEqual(decoder.append(frames.subarray(20)), [hello, status]);
  const encoded = encodeFrame(status);
  assert.deepEqual(decoder.append(encoded.subarray(0, 21)), []);
  assert.deepEqual(decoder.append(encoded.subarray(21)), [status]);
});

test('malformed input clears a frame stream without contaminating the next message', () => {
  const frame = { type: message.ready, requestId, payload: 'ACTIVE' };
  const decoder = new FrameDecoder();
  assert.throws(() => decoder.append(Uint8Array.of(0x02, 0x13)), /frame length/);
  const invalid = encodeFrame(frame);
  invalid[20] = 0xff;
  assert.throws(() => decoder.append(invalid), TypeError);
  assert.deepEqual(decoder.append(encodeFrame(frame)), [frame]);
  assert.throws(() => encodeFrame({ ...frame, payload: 'a'.repeat(513) }), /too large/);
});

test('battery messages keep the v1 wire format', () => {
  const request = encodeFrame({ type: message.getBattery, requestId, payload: '' });
  assert.deepEqual(Buffer.from(request), Buffer.from('0012010e00112233445566778899aabbccddeeff', 'hex'));
  const reply = { type: message.battery, requestId, payload: '87' };
  assert.deepEqual(new FrameDecoder().append(encodeFrame(reply)), [reply]);
});
