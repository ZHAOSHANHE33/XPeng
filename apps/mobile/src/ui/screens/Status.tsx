import type { ReactNode } from 'react';
import { Pressable, Text, View } from 'react-native';
import type { Vehicle, VehicleStatus } from '@xpeng/protocol/src/vehicles';
import { resolveCloudCapabilities, type CloudCapabilities } from '@xpeng/protocol/src/cloud-capability';
import { ScreenScroll, SectionLabel } from '../components';
import { usePalette } from '../../core/theme';
import { formatTotalMileage } from '../vehicle-summary';

const EMPTY = '—';

/** 充电上限只读分段的固定档位（与官方 App 的 80 / 90 / 100 三档一致）。 */
const CHARGE_LIMIT_STEPS = [80, 90, 100] as const;

type Scalar = number | string | null | undefined;

function readout(value: Scalar, unit = ''): string {
  const text = value === null || value === undefined || value === '' ? EMPTY : String(value);
  return unit ? `${text} ${unit}` : text;
}

function minutes(value: Scalar): string {
  if (value === null || value === undefined || value === '') return EMPTY;
  const n = Number(value);
  return Number.isFinite(n) && n > 0 ? `${n} 分钟` : '未充电';
}

function portText(value?: number): string {
  if (value === undefined) return EMPTY;
  return value === 0 ? '已关闭' : '已打开';
}

function keepWarmText(value?: number): string {
  if (value === undefined) return EMPTY;
  return value === 0 ? '待机' : '保温中';
}

function formatChargeDuration(ms?: number): string {
  if (ms === undefined || ms <= 0) return EMPTY;
  return `${Math.round(ms / 60000)} min`;
}

function formatCompleteTime(ts?: number): string {
  if (ts === undefined || ts <= 0) return EMPTY;
  const d = new Date(ts);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

function pressureBar(kpa?: number): string {
  return kpa === undefined ? EMPTY : (kpa / 100).toFixed(1);
}

function compass(angle?: number): string {
  if (angle === undefined) return EMPTY;
  const names = ['北', '东北', '东', '东南', '南', '西南', '西', '西北'];
  return names[Math.round((((angle % 360) + 360) % 360) / 45) % 8];
}

function coordText(type?: number): string {
  if (type === undefined) return EMPTY;
  if (type === 2) return 'GCJ-02';
  return String(type);
}

function powerText(state?: number): string {
  if (state === undefined) return EMPTY;
  return state === 0 ? '已下电' : '已上电';
}

/** COUI 指标列：12px 次要标签 + 20px 数值 + 12px 单位，列间 1px 描边。 */
function Metric({
  label,
  value,
  unit,
  borderRight,
  testID,
  accessibilityLabel,
}: {
  label: string;
  value: string;
  unit?: string;
  borderRight?: boolean;
  testID?: string;
  accessibilityLabel?: string;
}) {
  const palette = usePalette();
  return (
    <View
      className="flex-1 px-4 py-2"
      style={{
        borderRightWidth: borderRight ? 1 : 0,
        borderRightColor: palette['outline-variant'],
      }}>
      <Text
        className="text-[12px] font-label text-on-surface-variant"
        numberOfLines={1}
        maxFontSizeMultiplier={1.15}>
        {label}
      </Text>
      <Text
        className="mt-1 text-[20px] font-headline-sm text-on-surface tabular-nums"
        numberOfLines={1}
        ellipsizeMode="clip"
        maxFontSizeMultiplier={1}
        testID={testID}
        accessibilityLabel={accessibilityLabel}>
        {value}
        {unit ? (
          <Text className="text-[12px] font-label font-normal text-on-surface-variant">{` ${unit}`}</Text>
        ) : null}
      </Text>
    </View>
  );
}

/**
 * 充电上限只读分段：旁听模式只读，不提供点击调整。
 *
 * 当前上限命中 80 / 90 / 100 档位时高亮选中胶囊；命中不了（如 85%）三段都保持未选，
 * 由分组标题右侧的「充电上限 xx%」给出准确值，避免把「不知道」画成某一档。
 */
function ChargeLimitSegmented({ limit }: { limit: number | null }) {
  const palette = usePalette();
  const current = limit === null ? null : Math.round(limit);
  return (
    <View
      testID="status-charge-limit-segmented"
      accessibilityLabel={`充电上限 ${current === null ? EMPTY : `${current}%`}，只读不可调整`}
      className="mx-4 my-2 h-10 flex-row items-center rounded-full bg-surface-container p-1">
      {CHARGE_LIMIT_STEPS.map((step) => {
        const on = current !== null && current === step;
        return (
          <View
            key={step}
            className="flex-1 h-8 items-center justify-center rounded-full"
            style={{ backgroundColor: on ? palette['primary-container'] : 'transparent' }}>
            <Text
              className="text-[12px] font-label"
              style={{
                color: on ? palette.accent : palette['on-surface-variant'],
                fontWeight: on ? '600' : '400',
              }}>
              {`${step}%`}
            </Text>
          </View>
        );
      })}
    </View>
  );
}

/** COUI Group 行：14px 标题 + 14px 次要值，底部 16px 缩进分隔线。 */
function SpecRow({ label, value, last }: { label: string; value: string; last?: boolean }) {
  const palette = usePalette();
  return (
    <View className="min-h-[48px] flex-row items-center justify-between px-4 py-2.5">
      <Text className="text-[14px] font-body text-on-surface flex-shrink">{label}</Text>
      <Text
        className="text-[14px] font-body text-on-surface-variant tabular-nums flex-shrink ml-3 text-right"
        numberOfLines={1}>
        {value}
      </Text>
      {last ? null : (
        <View
          pointerEvents="none"
          className="absolute left-4 right-4 bottom-0 h-px"
          style={{ backgroundColor: palette['outline-variant'] }}
        />
      )}
    </View>
  );
}

function StatCell({
  label,
  value,
  borderRight,
  borderBottom,
}: {
  label: string;
  value: string;
  borderRight?: boolean;
  borderBottom?: boolean;
}) {
  const palette = usePalette();
  return (
    <View
      className="flex-1 px-4 py-2"
      style={{
        borderRightWidth: borderRight ? 1 : 0,
        borderRightColor: palette['outline-variant'],
        borderBottomWidth: borderBottom ? 1 : 0,
        borderBottomColor: palette['outline-variant'],
      }}>
      <Text className="text-[12px] font-label text-on-surface-variant mb-1">{label}</Text>
      <Text className="text-[20px] font-headline-sm text-on-surface tabular-nums" numberOfLines={1}>
        {value}
      </Text>
    </View>
  );
}

function Panel({ children }: { children: ReactNode }) {
  return <View className="rounded-card bg-surface border border-outline-variant overflow-hidden">{children}</View>;
}

/** COUI 胎压胶囊格：64px 高、24px 圆角、浅灰底，2×2 等宽排列。 */
function TireCell({ label, value }: { label: string; value: string }) {
  return (
    <View className="flex-1 h-16 justify-center rounded-card bg-surface-container px-4 py-2">
      <Text className="text-[12px] font-label text-on-surface-variant">{label}</Text>
      <Text className="mt-1 text-[20px] font-headline-sm text-on-surface tabular-nums">
        {value}
        <Text className="text-[12px] font-label font-normal text-on-surface-variant"> bar</Text>
      </Text>
    </View>
  );
}

export function StatusScreen({
  status,
  bottomInset,
  vehicle,
  capabilityTypeCodeOverride = null,
  caps: capsProp = null,
  onOpenChargeHistory,
  cloudOffline = false,
}: {
  status: VehicleStatus | null;
  bottomInset: number;
  /** 用于按车型能力展开座椅只读展示；未传时回退现有主驾展示。 */
  vehicle?: Vehicle;
  /** 仅调试接缝：只覆盖能力判定用的车型代号，不替换真实 vehicle。 */
  capabilityTypeCodeOverride?: string | null;
  /** 仅调试接缝：App 按覆盖车型 + function 预设算好的能力表透传；未传时组件自行解析。 */
  caps?: CloudCapabilities | null;
  /** 打开「充电记录」历史弹层（上次充电统计的入口）。 */
  onOpenChargeHistory?: () => void;
  /** 离线降级态：当前无法连接小鹏云，读数为缓存/非实时。 */
  cloudOffline?: boolean;
}) {
  const palette = usePalette();
  // 能力表优先用 App 透传的（Debug function 预设）；未传时按覆盖车型代号自行解析。
  const caps =
    capsProp ??
    resolveCloudCapabilities({
      vehicleTypeCode: capabilityTypeCodeOverride ?? vehicle?.vehicleTypeCode ?? '',
      function: vehicle?.function,
    });
  const charge = status?.instant?.charge;
  const odometer = status?.instant?.odometer;
  const tpms = status?.instant?.tpms;
  const power = status?.instant?.power;
  const stats = status?.instant?.chargeStatistics;
  const drive = status?.interval?.drive;
  const ext = status?.instant?.ext;
  const seat = status?.instant?.seat;

  const soc = charge?.battery_soc;
  const limit = charge?.max_range_charge;
  const limitPct = limit === undefined ? null : Math.round(limit);
  const mileage = formatTotalMileage(odometer?.total_mileage);
  const mileageText = mileage?.text ?? EMPTY;
  const tpmsValues = [
    tpms?.tpms_pressure_fl_warn,
    tpms?.tpms_pressure_fr_warn,
    tpms?.tpms_pressure_rl_warn,
    tpms?.tpms_pressure_rr_warn,
  ];
  const tpmsNormal =
    tpmsValues.some((v) => v === undefined)
      ? null
      : tpmsValues.every((v) => v === 0);
  const remoteStart = power?.remote_start_status;
  const sentinel = ext?.soldier_camera_status;
  const sensitivity = ext?.sentinel_mode_sensitivity;

  // 座椅只读展示：按车型能力展开已支持座区；无 vehicle 或无可支持座区时回退现有主驾展示。
  const seatLevel = (v: number | undefined): string =>
    v === undefined ? EMPTY : v > 0 ? `${v} 档` : '关';
  const seatRows: Array<{ label: string; value: string }> = [];
  if (vehicle) {
    if (caps.driverSeatHeat)
      seatRows.push({ label: '主驾加热', value: seatLevel(seat?.driver_seat_heat) });
    if (caps.driverSeatWind)
      seatRows.push({ label: '主驾通风', value: seatLevel(seat?.driver_seat_ventilation) });
    if (caps.passengerSeatHeat)
      seatRows.push({ label: '副驾加热', value: seatLevel(seat?.passenger_seat_heat) });
    if (caps.passengerSeatWind)
      seatRows.push({ label: '副驾通风', value: seatLevel(seat?.passenger_seat_ventilation) });
    if (caps.backSeatHeat) {
      seatRows.push({ label: '左后加热', value: seatLevel(seat?.left_rear_seat_heat) });
      seatRows.push({ label: '右后加热', value: seatLevel(seat?.right_rear_seat_heat) });
    }
    if (caps.backSeatWind) {
      seatRows.push({ label: '左后通风', value: seatLevel(seat?.left_rear_seat_ventilation) });
      seatRows.push({ label: '右后通风', value: seatLevel(seat?.right_rear_seat_ventilation) });
    }
  }
  if (seatRows.length === 0) {
    seatRows.push({
      label: '主驾座椅',
      // 只有两个字段都读到了才敢断言开/关：`seat` 对象存在但子字段缺失时输出
      // 「加热关 · 通风关」等于把「不知道」说成「已关闭」（与车控页电量行同一类假事实）。
      value:
        seat === undefined ||
        seat.driver_seat_heat === undefined ||
        seat.driver_seat_ventilation === undefined
          ? EMPTY
          : `${seat.driver_seat_heat > 0 ? '加热开' : '加热关'} · ${
              seat.driver_seat_ventilation > 0 ? '通风开' : '通风关'
            }`,
    });
  }
  const sysRows: Array<{ label: string; value: string }> = [
    {
      label: '远程启动',
      value: remoteStart === undefined ? EMPTY : remoteStart === 1 ? '运行中' : '未启动',
    },
    {
      label: '哨兵影像',
      value: sentinel === undefined ? EMPTY : sentinel === 1 ? '开启' : '关闭',
    },
    {
      label: '哨兵灵敏度',
      value:
        sensitivity === undefined
          ? EMPTY
          : (['低', '中', '高'] as const)[sensitivity - 1] ?? String(sensitivity),
    },
    {
      label: '维修模式',
      value: ext?.repairMode === undefined ? EMPTY : ext.repairMode === 1 ? '开启' : '关闭',
    },
    ...seatRows,
  ];

  return (
    <ScreenScroll bottomInset={bottomInset}>
      {cloudOffline ? (
        <View
          testID="status-offline-banner"
          className="mb-4 rounded-box border border-outline-variant bg-surface-container-highest px-4 py-3"
          accessibilityRole="text">
          <Text className="text-[13px] font-body font-bold text-on-surface">
            当前离线：无法连接小鹏云
          </Text>
          <Text className="mt-1 text-[12px] font-body text-on-surface-variant leading-relaxed">
            车辆状态可能不是实时数据，仅近车蓝牙与私桩可用。
          </Text>
        </View>
      ) : null}
      <View className="mb-5">
        <SectionLabel
          right={
            <Text className="text-[11px] font-label text-on-surface-variant">
              {limitPct === null ? '只读遥测' : `充电上限 ${limitPct}%`}
            </Text>
          }>
          电池与充电系统
        </SectionLabel>
        <Panel>
          <View className="flex-row">
            <Metric
              label="剩余续航"
              value={readout(
                odometer?.avalible_driving_distance === undefined
                  ? undefined
                  : Math.round(odometer.avalible_driving_distance),
              )}
              unit="km"
              borderRight
            />
            <Metric label="电量" value={readout(soc)} unit="%" borderRight />
            <Metric
              label="总里程"
              value={mileageText}
              unit="km"
              testID="status-total-mileage"
              accessibilityLabel={`总里程 ${mileageText === EMPTY ? EMPTY : `${mileageText} 公里`}`}
            />
          </View>
          <View className="h-px mx-4" style={{ backgroundColor: palette['outline-variant'] }} />
          <ChargeLimitSegmented limit={limit === undefined ? null : limit} />
          <View className="h-px mx-4" style={{ backgroundColor: palette['outline-variant'] }} />
          <SpecRow label="快充口状态" value={portText(charge?.fast_charge_port_status)} />
          <SpecRow label="慢充口状态" value={portText(charge?.slow_charge_port_status)} />
          <SpecRow label="预计充满" value={minutes(charge?.time_to_complete_charge_min)} />
          <SpecRow
            label="预约充电"
            value={
              charge?.reserve_charge_start_time === undefined ||
              charge.reserve_charge_start_time === ''
                ? '未设置'
                : charge.reserve_charge_start_time
            }
          />
          <SpecRow label="电池保温" value={keepWarmText(charge?.battery_keep_warm_status)} last />
        </Panel>
      </View>

      <View className="mb-5">
        <SectionLabel
          right={
            <Pressable
              onPress={onOpenChargeHistory}
              accessibilityRole="button"
              accessibilityLabel="查看全部充电记录"
              className="min-h-[32px] flex-row items-center gap-0.5 active:opacity-70">
              <Text className="text-[11px] font-label text-on-surface-variant">最近一次</Text>
              {onOpenChargeHistory ? (
                <Text className="text-[11px] font-label text-on-surface">
                  {' · 全部记录 ›'}
                </Text>
              ) : null}
            </Pressable>
          }>
          上次充电统计
        </SectionLabel>
        <Panel>
          <View className="flex-row">
            <StatCell
              label="用电量"
              value={
                stats?.usageElectricity === undefined
                  ? EMPTY
                  : `${stats.usageElectricity.toFixed(1)} kWh`
              }
              borderRight
              borderBottom
            />
            <StatCell label="充电时长" value={formatChargeDuration(stats?.chargeTime)} borderBottom />
          </View>
          <View className="flex-row">
            <StatCell label="完成时间" value={formatCompleteTime(stats?.completeTime)} borderRight />
            <StatCell
              label="增加续航"
              value={stats?.addedRange === undefined ? EMPTY : `+${stats.addedRange} km`}
            />
          </View>
        </Panel>
      </View>

      <View className="mb-5">
        <SectionLabel
          right={
            <View className="flex-row items-center gap-1.5">
              <View
                className="w-1.5 h-1.5 rounded-full"
                style={{
                  backgroundColor:
                    tpmsNormal === null
                      ? palette.outline
                      : tpmsNormal
                        ? palette['secondary-fixed']
                        : palette.error,
                }}
              />
              <Text className="text-[11px] font-label text-on-surface-variant">
                {tpmsNormal === null ? EMPTY : tpmsNormal ? '四轮正常' : '胎压异常'}
              </Text>
            </View>
          }>
          胎压监测
        </SectionLabel>
        <Panel>
          <View className="p-2 gap-2">
            <View className="flex-row gap-2">
              <TireCell label="左前轮" value={pressureBar(tpms?.tpms_pressure_fl)} />
              <TireCell label="右前轮" value={pressureBar(tpms?.tpms_pressure_fr)} />
            </View>
            <View className="flex-row gap-2">
              <TireCell label="左后轮" value={pressureBar(tpms?.tpms_pressure_rl)} />
              <TireCell label="右后轮" value={pressureBar(tpms?.tpms_pressure_rr)} />
            </View>
          </View>
        </Panel>
      </View>

      <View className="mb-5">
        <SectionLabel
          right={<Text className="text-[11px] font-label text-on-surface-variant">GNSS</Text>}>
          定位与行驶遥测
        </SectionLabel>
        <Panel>
          <SpecRow
            label="经纬度"
            value={
              drive?.latitude === undefined || drive?.longitude === undefined
                ? EMPTY
                : `${drive.latitude.toFixed(4)}°N, ${drive.longitude.toFixed(4)}°E`
            }
          />
          <SpecRow
            label="航向角"
            value={drive?.angle === undefined ? EMPTY : `${drive.angle}° ${compass(drive.angle)}`}
          />
          <SpecRow
            label="车速"
            value={drive?.speed === undefined ? EMPTY : `${drive.speed} km/h`}
          />
          <SpecRow label="坐标系" value={coordText(drive?.coordType)} />
          <SpecRow label="电源状态" value={powerText(power?.car_power_state)} last />
        </Panel>
      </View>

      <View>
        <SectionLabel
          right={<Text className="text-[11px] font-label text-on-surface-variant">SYS-REG</Text>}>
          低频只读状态
        </SectionLabel>
        <Panel>
          {sysRows.map((row, index) => (
            <SpecRow
              key={row.label}
              label={row.label}
              value={row.value}
              last={index === sysRows.length - 1}
            />
          ))}
        </Panel>
      </View>
    </ScreenScroll>
  );
}
