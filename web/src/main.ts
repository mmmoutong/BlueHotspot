import './style.css';
import { BluetoothSession, chooseDevice, type HotspotStatus } from './bluetooth.ts';

function element<T extends Element = HTMLElement>(id: string): T {
  const node = document.querySelector<T>(`#${id}`);
  if (!node) throw new Error(`Missing page element: ${id}`);
  return node;
}

const connect = element<HTMLButtonElement>('connect');
const refresh = element<HTMLButtonElement>('refresh');
const hotspotToggle = element<HTMLButtonElement>('hotspot-toggle');
const deviceTitle = element('device-title');
const deviceDescription = element('device-description');
const linkStatus = element('link-status');
const connectionWarning = element('connection-warning');
const connectionWarningText = element('connection-warning-text');
const connectionNotice = element('connection-notice');
const hotspotNotice = element('hotspot-notice');
const statusTitle = element('status-title');
const statusDescription = element('status-description');
const hotspotFoot = element('hotspot-foot');
const deviceBattery = element('device-battery');
const deviceBatteryIcon = element<SVGUseElement>('device-battery-icon');
const deviceBatteryLevel = element('device-battery-level');

const defaultDescription = deviceDescription.textContent ?? '';

function unavailableReason(): string {
  if (!window.isSecureContext) return 'Bluetooth requires HTTPS or localhost.';
  if (typeof navigator.bluetooth?.requestDevice === 'function') return '';

  const standalone = (navigator as Navigator & { standalone?: boolean }).standalone === true
    || window.matchMedia?.('(display-mode: standalone)').matches === true;
  const onIos = /iPad|iPhone|iPod/.test(navigator.userAgent)
    || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  if (onIos && standalone) {
    return 'Pages added to the Home Screen cannot load the beacio Safari extension. Open this page in Safari with beacio installed to control the hotspot.';
  }
  return 'This browser cannot connect over Bluetooth. Use Chrome or Edge on desktop, Chrome on Android, or the beacio Safari extension on iPhone and iPad.';
}

const unavailable = unavailableReason();

interface HotspotCopy {
  title: string;
  description?: string;
}

const hotspotCopy: Record<HotspotStatus, HotspotCopy> = {
  IDLE: { title: 'Hotspot is off' },
  STARTING: { title: 'Starting hotspot…' },
  ACTIVE: { title: 'Hotspot is on', description: 'Join it from Wi-Fi settings.' },
  STOPPING: { title: 'Stopping hotspot…' },
  FAILED: { title: 'Hotspot error', description: 'Check the Android server app for details.' },
  UNSUPPORTED: { title: 'Hotspot control unavailable', description: 'Check the Android server’s permission settings.' },
};

type ConnectionState = 'disconnected' | 'choosing' | 'connecting' | 'connected';

let session: BluetoothSession | undefined;
let connection: ConnectionState = 'disconnected';
let hotspot: HotspotStatus | undefined;
let battery: number | null = null;
let action: 'refresh' | 'start' | 'stop' | undefined;

function deviceName(): string {
  return session?.device.name?.trim() || 'BlueHotspot Android server';
}

function showNotice(target: HTMLElement, text = ''): void {
  target.textContent = text;
  target.hidden = !text;
}

function clearNotices(): void {
  showNotice(connectionNotice);
  showNotice(hotspotNotice);
}

function render(): void {
  const connected = connection === 'connected';
  const busy = action !== undefined;
  const changing = hotspot === 'STARTING' || hotspot === 'STOPPING';

  // Connection card
  if (unavailable) {
    deviceTitle.textContent = 'Bluetooth unavailable';
    deviceDescription.textContent = 'Cannot connect over Bluetooth';
    deviceDescription.hidden = false;
    linkStatus.hidden = true;
    connectionWarningText.textContent = unavailable;
    connectionWarning.hidden = false;
    connect.hidden = true;
  } else {
    connectionWarning.hidden = true;
    connect.hidden = false;

    if (connection === 'connected') {
      deviceTitle.textContent = deviceName();
      deviceDescription.hidden = true;
      linkStatus.hidden = false;
      linkStatus.dataset.state = 'connected';
      linkStatus.textContent = 'Connected';
    } else if (connection === 'connecting') {
      deviceTitle.textContent = deviceName();
      deviceDescription.textContent = 'Accept the pairing prompt.';
      deviceDescription.hidden = false;
      linkStatus.hidden = false;
      linkStatus.dataset.state = 'connecting';
      linkStatus.textContent = 'Connecting…';
    } else if (connection === 'choosing') {
      deviceTitle.textContent = 'Connect your device';
      deviceDescription.textContent = 'Choose the Android server.';
      deviceDescription.hidden = false;
      linkStatus.hidden = false;
      linkStatus.dataset.state = 'choosing';
      linkStatus.textContent = 'Waiting for picker';
    } else {
      deviceTitle.textContent = 'Connect your device';
      deviceDescription.textContent = defaultDescription;
      deviceDescription.hidden = false;
      linkStatus.hidden = true;
    }
  }

  deviceBattery.hidden = !connected || battery === null;
  if (battery !== null) {
    const icon = battery < 10 ? 'empty' : battery < 35 ? 'low' : battery < 75 ? 'medium' : 'full';
    deviceBatteryIcon.setAttribute('href', `#battery-${icon}`);
    deviceBatteryLevel.textContent = `${battery}%`;
    deviceBattery.dataset.low = String(battery <= 20);
  }

  const disconnect = connection === 'connected' || connection === 'connecting';
  connect.textContent = disconnect ? 'Disconnect'
    : connection === 'choosing' ? 'Waiting…' : 'Connect';
  connect.disabled = Boolean(unavailable) || connection === 'choosing';
  connect.classList.toggle('button-primary', !disconnect);
  connect.classList.toggle('button-secondary', disconnect);

  // Hotspot card
  let copy: HotspotCopy;
  let tone: 'default' | 'active' | 'error' = 'default';
  if (unavailable) {
    copy = { title: 'Unavailable in this browser' };
  } else if (!connected) {
    copy = { title: 'Connect a device to continue.' };
  } else if (!hotspot) {
    copy = { title: 'Checking hotspot status…' };
  } else {
    const shown = action === 'start' && (hotspot === 'IDLE' || hotspot === 'FAILED') ? 'STARTING'
      : action === 'stop' && hotspot === 'ACTIVE' ? 'STOPPING'
      : hotspot;
    copy = hotspotCopy[shown];
    if (shown === 'ACTIVE') tone = 'active';
    else if (shown === 'FAILED' || shown === 'UNSUPPORTED') tone = 'error';
  }

  statusTitle.textContent = copy.title;
  statusTitle.dataset.state = tone;
  statusDescription.textContent = copy.description ?? '';
  statusDescription.hidden = !copy.description;

  const toggleOn = hotspot === 'ACTIVE' || hotspot === 'STOPPING';
  const switchBusy = action === 'start' || action === 'stop' || changing;
  hotspotToggle.setAttribute('aria-checked', String(toggleOn));
  hotspotToggle.dataset.busy = String(switchBusy);
  hotspotToggle.setAttribute('aria-busy', String(switchBusy));
  hotspotToggle.disabled = !connected || busy || changing || !hotspot || hotspot === 'UNSUPPORTED';

  refresh.hidden = !connected;
  refresh.disabled = !connected || busy;
  refresh.dataset.busy = String(action === 'refresh');
  hotspotFoot.hidden = !connected;
  hotspotFoot.dataset.empty = String(!copy.description);
}

function resetConnection(expected: BluetoothSession | undefined): void {
  if (expected !== session) return;
  session?.disconnect();
  session = undefined;
  connection = 'disconnected';
  hotspot = undefined;
  battery = null;
  action = undefined;
  showNotice(hotspotNotice);
  render();
}

function errorText(error: unknown): string {
  return error instanceof Error && error.message ? error.message : 'Bluetooth could not complete the operation.';
}

async function connectDevice(): Promise<void> {
  if (session) {
    resetConnection(session);
    showNotice(connectionNotice);
    return;
  }
  if (unavailable || connection !== 'disconnected') return;

  clearNotices();
  connection = 'choosing';
  render();
  let selected: BluetoothSession | undefined;
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    const device = await chooseDevice();
    selected = new BluetoothSession(device, {
      status: (status) => {
        if (session !== selected) return;
        hotspot = status;
        render();
      },
      battery: (level) => {
        if (session !== selected) return;
        battery = level;
        render();
      },
      warning: (text) => {
        if (session === selected) showNotice(hotspotNotice, text);
      },
      disconnected: (text) => {
        if (session !== selected) return;
        resetConnection(selected);
        showNotice(connectionNotice, text);
      },
    });
    session = selected;
    connection = 'connecting';
    render();
    const timeout = new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new Error('Bluetooth setup timed out.')), 45_000);
    });
    await Promise.race([selected.open(), timeout]);
    if (session !== selected) return;
    connection = 'connected';
    render();
  } catch (error) {
    if (session !== selected) return;
    resetConnection(selected);
    if (!selected && error instanceof DOMException && error.name === 'NotFoundError') {
      showNotice(connectionNotice, 'No device was selected. Keep the Android server running nearby, then try again.');
    } else if (selected) {
      showNotice(connectionNotice, `${errorText(error)} Check the Android server and accept any system pairing prompt before reconnecting.`);
    } else {
      showNotice(connectionNotice, errorText(error));
    }
  } finally {
    clearTimeout(timer);
  }
}

async function runAction(next: NonNullable<typeof action>): Promise<void> {
  const current = session;
  if (!current || action || connection !== 'connected') return;
  showNotice(hotspotNotice);
  action = next;
  render();
  try {
    if (next === 'refresh') await current.readStatus();
    else await current.setHotspot(next === 'start');
  } catch (error) {
    if (current === session) showNotice(hotspotNotice, errorText(error));
  } finally {
    if (current === session) {
      action = undefined;
      render();
    }
  }
}

connect.addEventListener('click', connectDevice);
hotspotToggle.addEventListener('click', () => {
  if (!hotspot || hotspot === 'STARTING' || hotspot === 'STOPPING' || hotspot === 'UNSUPPORTED') return;
  void runAction(hotspot === 'ACTIVE' ? 'stop' : 'start');
});
refresh.addEventListener('click', () => runAction('refresh'));
render();

if (import.meta.env.PROD && 'serviceWorker' in navigator) {
  navigator.serviceWorker.register(`${import.meta.env.BASE_URL}service-worker.js`).catch(error => {
    console.warn('Offline page cache could not be installed.', error);
  });
}
