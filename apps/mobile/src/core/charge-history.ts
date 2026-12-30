/**
 * 充电历史：车端 `chargeStatistics` 只保留「最近一次」充电，重新充电就被覆盖。
 * 这里在每次状态刷新时把新出现的一条快照落盘，形成本地历史，并给出整体统计。
 *
 * 只存必要字段：完成时间、用电量(kWh)、充电时长(ms)、增加续航(km)。同一辆车共用
 * 一份存储（多车账号按 vin 区分条目，避免串车）。
 */
import type { VehicleStatus } from '@xpeng/protocol/src/vehicles';
import { native } from './native';

export interface ChargingRecord {
  /** 去重指纹：car 端 completeTime + 用量 + 续航 + 时长 */
  id: string;
  completeTime: number;
  /** kWh */
  usageElectricity: number;
  /** ms */
  chargeTime: number;
  /** km */
  addedRange: number;
  /** 本地保存时间戳(ms) */
  savedAt: number;
  vin: string;
}

export interface ChargingSummary {
  count: number;
  totalKwh: number;
  totalMinutes: number;
  totalAddedRange: number;
  avgKwh: number;
  avgMinutes: number;
  avgAddedRange: number;
  /** 最近一次充电的完成时间戳；无记录为 0 */
  lastCompleteTime: number;
  /** 单次最大用电量 kWh；无记录为 0 */
  maxKwh: number;
}

const STORAGE_KEY = 'charge.history.v1';
const MAX_RECORDS = 300;

let cache: ChargingRecord[] | null = null;
let loading: Promise<ChargingRecord[]> | null = null;
const listeners = new Set<(list: ChargingRecord[]) => void>();

function notify(): void {
  const list = cache ?? [];
  for (const cb of listeners) cb(list);
}

function parseList(raw: string | null): ChargingRecord[] {
  if (!raw) return [];
  try {
    const data = JSON.parse(raw);
    if (!Array.isArray(data)) return [];
    return data.filter(
      (it): it is ChargingRecord =>
        it &&
        typeof it === 'object' &&
        typeof it.id === 'string' &&
        typeof it.completeTime === 'number' &&
        typeof it.usageElectricity === 'number' &&
        typeof it.chargeTime === 'number' &&
        typeof it.addedRange === 'number',
    );
  } catch {
    return [];
  }
}

async function persist(list: ChargingRecord[]): Promise<void> {
  try {
    await native.storageSet(STORAGE_KEY, JSON.stringify(list));
  } catch {
    /* 落盘失败不影响内存与展示 */
  }
}

/** 读取全部历史（时间倒序：最近的在最前）。 */
export async function loadChargeHistory(): Promise<ChargingRecord[]> {
  if (cache !== null) return cache;
  if (!loading) {
    loading = (async () => {
      let list: ChargingRecord[] = [];
      try {
        if (native.storageGet) list = parseList(await native.storageGet(STORAGE_KEY));
      } catch {
        list = [];
      }
      cache = list;
      loading = null;
      notify();
      return list;
    })();
  }
  return loading;
}

export function subscribeChargeHistory(cb: (list: ChargingRecord[]) => void): () => void {
  listeners.add(cb);
  return () => listeners.delete(cb);
}

/**
 * 用当前状态里的 `chargeStatistics` 做一次同步：只有出现「新的、有效的」一次完整
 * 充电才追加；同一次重复推送不会写重复条目。返回更新后的完整历史（倒序）。
 */
export async function syncChargeHistory(
  status: VehicleStatus | null | undefined,
  vin: string,
): Promise<ChargingRecord[]> {
  const list = await loadChargeHistory();
  const stats = status?.instant?.chargeStatistics;
  if (!stats) return list;
  // 车端未完成充电时这些字段可能是 0 / 缺失：不记残缺条目，避免污染统计。
  const completeTime = stats.completeTime;
  const usageElectricity = stats.usageElectricity;
  const chargeTime = stats.chargeTime;
  const addedRange = stats.addedRange;
  if (
    typeof completeTime !== 'number' ||
    completeTime <= 0 ||
    typeof usageElectricity !== 'number' ||
    typeof chargeTime !== 'number' ||
    typeof addedRange !== 'number' ||
    (usageElectricity <= 0 && addedRange <= 0)
  ) {
    return list;
  }
  // 指纹不含 vin：首次同步时可能还不知道 vin，若把 vin 编进 id 会把同一次充电记成两条。
  const id = `${completeTime}:${usageElectricity}:${chargeTime}:${addedRange}`;
  if (list.some((r) => r.id === id)) return list;
  const record: ChargingRecord = {
    id,
    completeTime,
    usageElectricity,
    chargeTime,
    addedRange,
    savedAt: Date.now(),
    vin,
  };
  const next = [record, ...list]
    .sort((a, b) => b.completeTime - a.completeTime)
    .slice(0, MAX_RECORDS);
  cache = next;
  await persist(next);
  notify();
  return next;
}

/** 整体统计：次数、累计电量/时长/增加续航，以及平均值与单次最大电量。 */
export function summarizeChargeHistory(records: ChargingRecord[]): ChargingSummary {
  const count = records.length;
  if (count === 0) {
    return {
      count: 0,
      totalKwh: 0,
      totalMinutes: 0,
      totalAddedRange: 0,
      avgKwh: 0,
      avgMinutes: 0,
      avgAddedRange: 0,
      lastCompleteTime: 0,
      maxKwh: 0,
    };
  }
  let totalKwh = 0;
  let totalMs = 0;
  let totalAddedRange = 0;
  let maxKwh = 0;
  let last = 0;
  for (const r of records) {
    totalKwh += r.usageElectricity;
    totalMs += r.chargeTime;
    totalAddedRange += r.addedRange;
    if (r.usageElectricity > maxKwh) maxKwh = r.usageElectricity;
    if (r.completeTime > last) last = r.completeTime;
  }
  const totalMinutes = totalMs / 60000;
  return {
    count,
    totalKwh,
    totalMinutes,
    totalAddedRange,
    avgKwh: totalKwh / count,
    avgMinutes: totalMinutes / count,
    avgAddedRange: totalAddedRange / count,
    lastCompleteTime: last,
    maxKwh,
  };
}

/** 供测试重置内存缓存。 */
export function __resetChargeHistoryForTest(): void {
  cache = null;
  loading = null;
  listeners.clear();
}
