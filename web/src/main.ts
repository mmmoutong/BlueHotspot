import './style.css';
import { BluetoothSession, chooseDevice, vpnShareLabels, type HotspotStatus, type VpnShareStatus } from './bluetooth.ts';

function element<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.querySelector<T>(`#${id}`);
  if (!node) throw new Error(`Missing page element: ${id}`);
  return node;
}

const connect = element<HTMLButtonElement>('connect');
const refresh = element<HTMLButtonElement>('refresh');
const start = element<HTMLButtonElement>('start');
const stop = element<HTMLButtonElement>('stop');
const linkStatus = element('link-status');
const deviceName = element('device-name');
const connectionHelp = element('connection-help');
const hotspotState = element('hotspot-state');
const statusTitle = element('status-title');
const statusDescription = element('status-description');
const notice = element('notice');
const vpnShare = element<HTMLInputElement>('vpn-share');
const vpnStatus = element('vpn-status');

const defaultHelp = connectionHelp.textContent ?? '';
const unavailable = !window.isSecureContext
  ? 'Bluetooth requires HTTPS or localhost.'
  : typeof navigator.bluetooth?.requestDevice !== 'function'
    ? 'This browser cannot connect over Bluetooth. Use Chrome or Edge on desktop, Chrome on Android, or try Bluefy on iPhone and iPad.'
    : '';

const statusText: Record<HotspotStatus, [string, string]> = {
  IDLE: ['Hotspot off', ''],
  STARTING: ['Starting hotspot', ''],
  ACTIVE: ['Hotspot on', 'Join the hotspot in your device’s Wi-Fi settings.'],
  STOPPING: ['Stopping hotspot', ''],
  FAILED: ['Hotspot error', 'Check the Android server app for details.'],
  UNSUPPORTED: ['Hotspot control unavailable', 'Check the Android server’s permission settings.'],
};

let session: BluetoothSession | undefined;
let connection: 'disconnected' | 'choosing' | 'connecting' | 'connected' = 'disconnected';
let hotspot: HotspotStatus | undefined;
let vpn: VpnShareStatus | undefined;
let action: 'refresh' | 'start' | 'stop' | 'vpn-on' | 'vpn-off' | undefined;

function render(): void {
  const connected = connection === 'connected';
  const busy = action !== undefined;
  const changing = hotspot === 'STARTING' || hotspot === 'STOPPING';
  const linkText = { disconnected: 'Disconnected', choosing: 'Choosing a device',
    connecting: 'Connecting', connected: 'Connected' };
  const [title, description] = hotspot ? statusText[hotspot] : ['Status unknown', ''];

  linkStatus.dataset.state = connection;
  linkStatus.textContent = linkText[connection];
  deviceName.textContent = session?.device.name || (session ? 'BlueHotspot Android server' : 'No device selected');
  const help = unavailable || (connection === 'connecting'
    ? 'Accept the system Bluetooth pairing prompt if it appears.' : connected ? '' : defaultHelp);
  connectionHelp.textContent = help;
  connectionHelp.hidden = !help;
  connect.textContent = connected || connection === 'connecting' ? 'Disconnect'
    : connection === 'choosing' ? 'Choose a device…' : 'Connect device';
  connect.disabled = Boolean(unavailable) || connection === 'choosing';
  connect.classList.toggle('primary', connection === 'disconnected' || connection === 'choosing');

  hotspotState.dataset.state = hotspot?.toLowerCase() ?? 'unknown';
  statusTitle.textContent = title;
  statusDescription.textContent = description;
  statusDescription.hidden = !description;
  refresh.textContent = action === 'refresh' ? 'Refreshing…' : 'Refresh';
  start.textContent = action === 'start' ? 'Starting…' : 'Start hotspot';
  stop.textContent = action === 'stop' ? 'Stopping…' : 'Stop hotspot';
  vpnShare.checked = vpn === 'ON' || vpn === 'WAITING_FOR_VPN' || vpn === 'CLEANUP_FAILED';
  vpnShare.disabled = !connected || busy || !vpn || vpn === 'UNSUPPORTED' ||
    vpn === 'ROOT_REQUIRED' || vpn === 'HOTSPOT_REQUIRED' || (hotspot !== 'ACTIVE' && !vpnShare.checked);
  vpnStatus.textContent = action === 'vpn-on' || action === 'vpn-off' ? 'Updating…'
    : vpn ? vpnShareLabels[vpn] : connected ? 'Checking…' : 'Connect to an Android server.';
  refresh.disabled = !connected || busy;
  start.disabled = !connected || busy || changing || !hotspot || hotspot === 'ACTIVE' || hotspot === 'UNSUPPORTED';
  stop.disabled = !connected || busy || changing || hotspot !== 'ACTIVE';
}

function setNotice(text = ''): void {
  notice.textContent = text;
  notice.hidden = !text;
}

function resetConnection(expected: BluetoothSession | undefined): void {
  if (expected !== session) return;
  session?.disconnect();
  session = undefined;
  connection = 'disconnected';
  hotspot = undefined;
  vpn = undefined;
  action = undefined;
  render();
}

function errorText(error: unknown): string {
  return error instanceof Error && error.message ? error.message : 'Bluetooth could not complete the operation.';
}

async function connectDevice(): Promise<void> {
  if (session) {
    resetConnection(session);
    setNotice();
    return;
  }
  if (unavailable || connection !== 'disconnected') return;

  setNotice();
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
      vpnStatus: status => {
        if (session !== selected) return;
        vpn = status;
        render();
      },
      warning: (text) => {
        if (session === selected) setNotice(text);
      },
      disconnected: (text) => {
        if (session !== selected) return;
        resetConnection(selected);
        setNotice(text);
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
      setNotice('No device was selected. Keep the Android server running nearby, then try again.');
    } else if (selected) {
      setNotice(`${errorText(error)} Check the Android server and accept any system pairing prompt before reconnecting.`);
    } else {
      setNotice(errorText(error));
    }
  } finally {
    clearTimeout(timer);
  }
}

async function runAction(next: NonNullable<typeof action>): Promise<void> {
  const current = session;
  if (!current || action || connection !== 'connected') return;
  setNotice();
  action = next;
  render();
  try {
    if (next === 'refresh') await current.refresh();
    else if (next === 'vpn-on' || next === 'vpn-off') await current.setVpnSharing(next === 'vpn-on');
    else await current.setHotspot(next === 'start');
  } catch (error) {
    if (current === session) setNotice(errorText(error));
  } finally {
    if (current === session) {
      action = undefined;
      render();
    }
  }
}

connect.addEventListener('click', connectDevice);
refresh.addEventListener('click', () => runAction('refresh'));
start.addEventListener('click', () => runAction('start'));
stop.addEventListener('click', () => runAction('stop'));
vpnShare.addEventListener('change', () => runAction(vpnShare.checked ? 'vpn-on' : 'vpn-off'));
render();

if (import.meta.env.PROD && 'serviceWorker' in navigator) {
  navigator.serviceWorker.register(`${import.meta.env.BASE_URL}service-worker.js`).catch(error => {
    console.warn('Offline page cache could not be installed.', error);
  });
}
