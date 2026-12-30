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
const vinListeners = new Set<(vin: string) => void>();

/** 桥未带出 vin 时，从第一条 st=19 下行帧自动发现并回填。 */
export function onPassiveVin(cb: (vin: string) => void): () => void {
  vinListeners.add(cb);
  return () => vinListeners.delete(cb);
}

export function setPassiveVin(vin: string): void {
  if (!current || !vin || current.vin === vin) return;
  current = { ...current, vin };
  for (const cb of vinListeners) cb(vin);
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
    const acc: PassiveAccount = {
      clientId,
      username,
      password,
      serverSsl,
      expireTime: typeof obj.expireTime === 'number' ? obj.expireTime : 0,
      uid,
      vin: typeof obj.vin === 'string' && obj.vin ? obj.vin : cachedVin,
    };
    enabled = true;
    current = acc;
    return acc;
  } catch {
    return null;
  }
}
