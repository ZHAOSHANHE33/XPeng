import type * as React from 'react';
import { ScrollView, Text, View } from 'react-native';
import { SheetShell, SectionLabel } from '../components';
import { usePalette } from '../../core/theme';
import {
  summarizeChargeHistory,
  type ChargingRecord,
  type ChargingSummary,
} from '../../core/charge-history';

function pad(n: number): string {
  return String(n).padStart(2, '0');
}

function formatDateTime(ts: number): string {
  if (!ts || ts <= 0) return '—';
  const d = new Date(ts);
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function formatDuration(minutes: number): string {
  if (!Number.isFinite(minutes) || minutes <= 0) return '—';
  if (minutes < 60) return `${Math.round(minutes)} 分钟`;
  const h = Math.floor(minutes / 60);
  const m = Math.round(minutes - h * 60);
  return m > 0 ? `${h} 小时 ${m} 分` : `${h} 小时`;
}

function Cell({
  label,
  value,
  wide,
}: {
  label: string;
  value: string;
  wide?: boolean;
}): React.JSX.Element {
  return (
    <View className="px-3 py-2.5" style={wide ? undefined : { flex: 1 }}>
      <Text className="text-[11px] font-label text-on-surface-variant">{label}</Text>
      <Text className="mt-1 text-[16px] font-headline font-bold text-on-surface tabular-nums">
        {value}
      </Text>
    </View>
  );
}

export function ChargingHistorySheet({
  visible,
  onClose,
  records,
}: {
  visible: boolean;
  onClose: () => void;
  records: ChargingRecord[];
}): React.JSX.Element {
  const palette = usePalette();
  const s: ChargingSummary = summarizeChargeHistory(records);
  return (
    <SheetShell
      visible={visible}
      onClose={onClose}
      title="充电记录"
      height="84%"
      right={
        <Text className="text-[10px] font-label text-on-surface-variant bg-surface-dim px-1.5 py-0.5 border border-outline-variant rounded">
          {`共 ${s.count} 次`}
        </Text>
      }>
      <ScrollView
        className="flex-1"
        contentContainerClassName="p-4 gap-4"
        showsVerticalScrollIndicator={false}>
        {s.count === 0 ? (
          <View className="rounded-card border border-outline-variant bg-surface px-4 py-6">
            <Text className="text-[14px] font-body text-on-surface text-center">还没有保存到充电记录</Text>
            <Text className="mt-2 text-[12px] font-body text-on-surface-variant text-center leading-5">
              每次车辆完成一次充电，车端只保留「最近一次」统计；本 App 刷新到新的完整充电统计后会自动保存到这里，多次充电后即可看到累计统计。
            </Text>
          </View>
        ) : (
          <>
            <View>
              <SectionLabel
                right={<Text className="text-[11px] font-label text-on-surface-variant">全部记录汇总</Text>}>
                整体统计
              </SectionLabel>
              <View className="rounded-card border border-outline-variant bg-surface overflow-hidden">
                <View className="flex-row border-b border-outline-variant">
                  <Cell label="充电次数" value={`${s.count} 次`} />
                  <Cell label="累计用电量" value={`${s.totalKwh.toFixed(1)} kWh`} />
                </View>
                <View className="flex-row border-b border-outline-variant">
                  <Cell label="累计充电时长" value={formatDuration(s.totalMinutes)} />
                  <Cell label="累计增加续航" value={`+${Math.round(s.totalAddedRange)} km`} />
                </View>
                <View className="flex-row border-b border-outline-variant">
                  <Cell label="平均每次电量" value={`${s.avgKwh.toFixed(1)} kWh`} />
                  <Cell label="平均每次时长" value={formatDuration(s.avgMinutes)} />
                </View>
                <View className="flex-row">
                  <Cell label="平均增加续航" value={`+${Math.round(s.avgAddedRange)} km`} />
                  <Cell label="单次最大电量" value={`${s.maxKwh.toFixed(1)} kWh`} />
                </View>
              </View>
            </View>

            <View>
              <SectionLabel
                right={<Text className="text-[11px] font-label text-on-surface-variant">最近在前</Text>}>
                充电历史
              </SectionLabel>
              <View className="rounded-card border border-outline-variant bg-surface overflow-hidden">
                {records.map((r, idx) => (
                  <View
                    key={r.id}
                    className="px-3 py-2.5"
                    style={
                      idx === records.length - 1
                        ? undefined
                        : { borderBottomWidth: 1, borderBottomColor: palette['outline-variant'] }
                    }>
                    <View className="flex-row items-center justify-between">
                      <Text className="text-[13px] font-label text-on-surface">
                        {formatDateTime(r.completeTime)}
                      </Text>
                      <Text className="text-[13px] font-label font-bold text-on-surface tabular-nums">
                        {`${r.usageElectricity.toFixed(1)} kWh`}
                      </Text>
                    </View>
                    <View className="mt-1 flex-row items-center justify-between">
                      <Text className="text-[11px] font-body text-on-surface-variant">
                        {`时长 ${formatDuration(r.chargeTime / 60000)}`}
                      </Text>
                      <Text className="text-[11px] font-body text-on-surface-variant">
                        {`增加续航 +${Math.round(r.addedRange)} km`}
                      </Text>
                    </View>
                  </View>
                ))}
              </View>
            </View>
            <Text className="text-[11px] font-body text-on-surface-variant leading-4">
              记录保存在本机，仅统计本 App 运行期间观测到的充电（车端只保留最近一次，历史无法从云端回补）。
            </Text>
          </>
        )}
      </ScrollView>
    </SheetShell>
  );
}
