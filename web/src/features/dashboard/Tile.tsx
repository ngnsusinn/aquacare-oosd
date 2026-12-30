import Fish from '../../components/water/Fish';
import type { SensorChannelConfig } from '../../api/generated';
import type { usePondLive } from '../pond/usePondPh';
import { channels, type Channel } from '../pond/telemetry';
import { title, code, type Card } from './layout';

const formats: Record<Channel, [number,string]> = {
  PH: [2,'pH'], TEMP: [1,'°C'], TDS: [0,'ppm'], LEVEL: [1,'%'],
};
const paths: Record<string,string> = {
  PH: 'M12 2C10 6 4 11 4 14a8 8 0 0 0 16 0C20 11 14 6 12 2ZM8 14q0 3 3 4',
  TEMP: 'M9 13V5a3 3 0 0 1 6 0v8a5 5 0 1 1-6 0ZM12 9v9m6-12h3m-3 4h2',
  TDS: 'M8 3h8m-6 0v7L4 19q-1 2 2 2h12q3 0 2-2l-6-9V3M8 14h8m-5 3h.2',
  LEVEL: 'M2 10q3-3 7 0t7 0q3-3 6 0M2 15q3-3 7 0t7 0q3-3 6 0M2 20q3-3 7 0t7 0q3-3 6 0M12 2v4m-3-3 3 3 3-3',
  CONNECTION: 'M2 8q10-9 20 0M5 12q7-7 14 0M8 16q4-4 8 0m-4 4h.1',
  PUMP: 'M5 8h9a6 6 0 0 1 0 12H5zM9 8V4h10v4M2 12h3m-3 4h3m9-5a3 3 0 1 0 .1 0',
  AERATOR: 'M2 19q3-3 7 0t7 0q3-3 6 0M8 10a3 3 0 1 0 .1 0M16 3a4 4 0 1 0 .1 0',
};
const clock = new Intl.DateTimeFormat('vi-VN', {
  timeZone: 'Asia/Ho_Chi_Minh', hour:'2-digit', minute:'2-digit', second:'2-digit',
});
const states = {
  connecting: 'Đang kết nối', lost: 'Mất kết nối', denied: 'Không có quyền',
  waiting: 'Chờ dữ liệu', online: 'Chưa có mẫu mới', stale: 'Chưa có mẫu mới', badPond: 'Mã ao không hợp lệ',
};

type Props = {
  card: Card; live: ReturnType<typeof usePondLive>; mac?: string; sensors?: SensorChannelConfig[];
};

export default function Tile({ card, live, mac, sensors }: Props) {
  const key = code(card);
  const heading = <h4><svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor"
    strokeLinecap="round" strokeLinejoin="round" strokeWidth="1.8" aria-hidden="true"><path d={paths[key]}/></svg>{title(card)}</h4>;
  const status = !mac ? 'Chưa gắn bo' : live.online === false ? 'Offline'
    : live.online ? 'Online' : live.connection === 'online' ? 'Đang nhận mẫu' : states[live.connection];
  if (key === 'CONNECTION') return <div className="db-content db-link">
    <Fish kind="koi" size={126}/>
    {heading}
    <strong><i className={mac && live.online ? 'db-on' : ''}/>{status}</strong>
    <small>{live.lastHeartbeatAt != null && mac ? 'Liên lạc cuối lúc ' + clock.format(live.lastHeartbeatAt) : 'Chưa có thông tin liên lạc'}</small>
  </div>;
  if (key === 'PUMP' || key === 'AERATOR') return <div className="db-content db-switch">
    {heading}<button type="button" disabled aria-label={title(card) + ' chưa hỗ trợ điều khiển'}><span/></button>
    <small>Chưa hỗ trợ điều khiển</small>
  </div>;
  const channel = channels.find(c => c === key);
  if (!channel) return <div className="db-content">{heading}<small>Thẻ chưa được hỗ trợ</small></div>;
  const sample = mac && live.online !== false ? live.samples[channel] : undefined;
  const [digits, unit] = formats[channel];
  const range = sensors?.find(s => s.channel === key)?.threshold;
  const value = sample?.value;
  const warning = value != null && range && (value < range.min || value > range.max);
  const label = range && value != null ? value < range.min ? 'Dưới ngưỡng' :
    value > range.max ? 'Trên ngưỡng' : 'Trong ngưỡng' : 'Đã nhận';
  const fault = value === null;
  return <div className={'db-content db-reading' + (fault ? ' db-fault' : warning ? ' db-warning' : '')}>
    {heading}
    {value != null ? <strong>{value.toFixed(digits)} <span>{unit}</span></strong>
      : <b>{fault ? 'Lỗi đầu dò' : !mac || live.online === false ? status : states[live.connection]}</b>}
    {card.h > 1 && range && !fault && <div className="db-range">Ngưỡng {range.min} – {range.max} {unit}</div>}
    <small>{fault ? sample?.faultCode || 'Mẫu không hợp lệ' : !sample || value == null ? '—' :
      <><span>{label}</span>
        <time dateTime={sample.recordedAt} title={sample.recordedAt}>{clock.format(Date.parse(sample.recordedAt))}</time></>}</small>
  </div>;
}
