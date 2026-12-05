export enum BluetoothState {
  Unsupported = 'Unsupported',
  PoweredOff = 'PoweredOff',
  Ready = 'Ready'
}

export enum ConnectionState {
  Disconnected = 'Disconnected',
  Scanning = 'Scanning',
  Connecting = 'Connecting',
  Pairing = 'Pairing',
  DiscoveringServices = 'DiscoveringServices',
  Subscribing = 'Subscribing',
  Connected = 'Connected'
}

export interface DiscoveredDevice {
  id: string;
  name: string;
  rssi: number;
}

export interface ClientSnapshot {
  bluetoothState: BluetoothState;
  connectionState: ConnectionState;
  devices: Array<DiscoveredDevice>;
  hotspotState: string;
  vpnShareStatus: string;
  vpnSharePending: boolean;
  deviceName: string;
  lastError: string;
  autoConnectEnabled: boolean;
}

export function connectionStateLabel(value: ConnectionState): string {
  switch (value) {
    case ConnectionState.Scanning:
      return 'Scanning';
    case ConnectionState.Connecting:
      return 'Connecting';
    case ConnectionState.Pairing:
      return 'Pairing required';
    case ConnectionState.DiscoveringServices:
      return 'Discovering services';
    case ConnectionState.Subscribing:
      return 'Enabling notifications';
    case ConnectionState.Connected:
      return 'Connected';
    default:
      return 'Disconnected';
  }
}

export function vpnShareLabel(value: string): string {
  switch (value) {
    case 'UNSUPPORTED': return 'Update the Android server to use VPN sharing.';
    case 'ROOT_REQUIRED': return 'Select and authorize Root on the Android server.';
    case 'HOTSPOT_REQUIRED': return 'Start the Wi-Fi hotspot first.';
    case 'OFFLOAD_ACTIVE': return 'Tethering offload must be disabled on the Android server.';
    case 'NO_VPN': return 'Connect a VPN with an IPv4 default route and DNS.';
    case 'WAITING_FOR_VPN': return 'VPN unavailable. Hotspot internet is blocked.';
    case 'FAILED': return 'Android could not set up VPN sharing.';
    case 'CLEANUP_FAILED': return 'VPN rule cleanup failed. Try turning sharing off again.';
    case 'OFF': return 'Off';
    case 'ON': return 'On';
    default: return 'Checking…';
  }
}

export function vpnShareEnabled(value: string): boolean {
  return value === 'ON' || value === 'WAITING_FOR_VPN' || value === 'CLEANUP_FAILED';
}

export function canChangeVpnShare(value: string): boolean {
  return value.length > 0 && value !== 'UNSUPPORTED' && value !== 'ROOT_REQUIRED' && value !== 'HOTSPOT_REQUIRED';
}

export function hotspotStateLabel(value: string): string {
  return value.length === 0 ? 'Unknown' : value;
}
