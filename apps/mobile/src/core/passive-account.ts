/**
 * 旁听模式（LSPosed 桥）：只读复用官方 App 当前 MQTT 凭据。
 *
 * 本模块绝不发起 smsLogin / token refresh / createMqttAccount，
 * 因此官方 App 会话与蓝牙钥匙完全不受影响。凭据新鲜度由 LSPosed 模块
 * `XPengLsposedBridge` 自动维护，断连时重读即可无缝恢复。
 */
import type { MqttAccount } from '@xpeng/protocol/src/vehicles';
import { native } from './native';

export interface PassiveAccount extends MqttAccount {
  uid: number;
  vin: string;
}

let enabled = false;
let current: PassiveAccount | null = null;
let manualVin = '';
const vinListeners = new Set<(vin: string) => void>();

/** 桥未带出 vin 时，从第一条 st=19 下行帧自动发现并回填。 */
export function onPassiveVin(cb: (vin: string) => void): () => void {
  vinListeners.add(cb);
  return () => vinListeners.delete(cb);
}

/** 旁听模式下自举到的 VIN 按账号落盘：下次冷启动桥若没带 VIN 也能直接建车。 */
function vinStorageKey(uid: number): string {
  return `passive.vin.${uid}`;
}

export function setPassiveVin(vin: string): void {
  if (!vin) return;
  if (!current || current.vin === vin) return;
  current = { ...current, vin };
  const uid = current.uid;
  if (native.storageSet) void native.storageSet(vinStorageKey(uid), vin).catch(() => {});
  for (const cb of vinListeners) cb(vin);
}

/** 第一帧 MQTT 下行自举出 VIN 时可能 current 还没建立（极早期帧），这里兜底写缓存。 */
export function rememberPassiveVin(uid: number, vin: string): void {
  if (!vin || !Number.isFinite(uid) || uid <= 0) return;
  if (native.storageSet) void native.storageSet(vinStorageKey(uid), vin).catch(() => {});
}

export function isPassiveMode(): boolean {
  return enabled;
}

export function currentPassiveAccount(): PassiveAccount | null {
  return current;
}

export function clearPassiveMode(): void {
  enabled = false;
  current = null;
  manualVin = '';
}

/** VIN 只做格式校验（17 位、去掉 I/O/Q），不校验第 9 位校验位——车端只按字符串匹配。 */
export function normalizeVin(raw: string): string | null {
  const vin = raw.trim().toUpperCase();
  return /^[A-HJ-NPR-Z0-9]{17}$/.test(vin) ? vin : null;
}

/** 手动填写 VIN：优先级最高，并写入当前账号的持久存储。 */
export function applyManualVin(uid: number, raw: string): string | null {
  const vin = normalizeVin(raw);
  if (!vin) return null;
  manualVin = vin;
  if (current && current.uid === uid) current = { ...current, vin };
  if (Number.isFinite(uid) && uid > 0 && native.storageSet) {
    void native.storageSet(vinStorageKey(uid), vin).catch(() => {});
  }
  return vin;
}

/** 读取并校验 LSPosed 桥导出的凭据；任何异常都返回 null，回落普通登录流程。 */
export async function readPassiveAccount(): Promise<PassiveAccount | null> {
  if (!native.readSharedMqttAccount) return null;
  const raw = await native.readSharedMqttAccount().catch(() => null);
  if (!raw) return null;
  try {
    const obj = JSON.parse(raw) as Record<string, unknown>;
    const clientId = typeof obj.clientId === 'string' ? obj.clientId : '';
    const username = typeof obj.username === 'string' ? obj.username : clientId;
    const password = typeof obj.password === 'string' ? obj.password : '';
    const serverSsl = typeof obj.serverSsl === 'string' ? obj.serverSsl : 'iot-app.xiaopeng.com:8883';
    const uid = Number(clientId.split(':')[2]);
    if (!clientId.startsWith('xmart:app:') || !password || !Number.isFinite(uid) || uid <= 0) {
      return null;
    }
    // 桥的广播缓存可能不带 vin（例如只从 Paho 拿到账号）；若 MQTT 下行帧已自举出 vin，
    // 重新读取缓存时不能用空 vin 覆盖内存里的自举结果。
    const cachedVin = current && current.clientId === clientId ? current.vin : '';
    let storedVin = '';
    const fromBridge = typeof obj.vin === 'string' && obj.vin.length >= 17 ? obj.vin : '';
    if (!fromBridge && !cachedVin && native.storageGet) {
      storedVin = (await native.storageGet(vinStorageKey(uid)).catch(() => null)) ?? '';
    }
    const acc: PassiveAccount = {
      clientId,
      username,
      password,
      serverSsl,
      expireTime: typeof obj.expireTime === 'number' ? obj.expireTime : 0,
      uid,
      vin: manualVin || fromBridge || cachedVin || (storedVin.length >= 17 ? storedVin : ''),
    };
    enabled = true;
    current = acc;
    return acc;
  } catch {
    return null;
  }
}
