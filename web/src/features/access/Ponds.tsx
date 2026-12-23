import PortalIcon from '../../components/common/PortalIcon';
import { useDeviceStatus } from '../pond/usePondPh';
import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import PhCard from '../pond/PhCard';
import { types, macOf, type Pond } from './model';
import { changeMac, createPond, describe, editPond, listPonds } from './session';

type Mode = 'create'|'edit'|'bind'|'unbind';
const titles = { create: 'Tạo ao mới', edit: 'Sửa hồ sơ ao', bind: 'Gắn bo', unbind: 'Gỡ bo' };
function Badge({row,token}: {row:Pond;token:string}) {
  return row.deviceMac ? <BoundBadge id={row.id} token={token} mac={row.deviceMac}/> : <span>Chưa gắn bo</span>;
}
function BoundBadge({id,token,mac}: {id:string;token:string;mac:string}) {
  const online = useDeviceStatus(id,token,mac);
  return <span className={online ? 'aq-green' : ''}>● {online === true ? 'Online' : online === false ? 'Offline' : 'Chưa rõ'}</span>;
}
function Monitor({id,token,mac}: {id:string;token:string;mac:string}) {
  const online = useDeviceStatus(id,token,mac);
  return online === false ? <div className="aq-idle"><PortalIcon path="/farmer" size={30}/><h2>Bo đang Offline</h2>
    <p>Kiểm tra nguồn và kết nối của bo. Trạng thái sẽ tự cập nhật khi bo gửi tín hiệu.</p></div>
    : <div className="pond aq-ph"><PhCard pondId={id} token={token} mac={mac}/></div>;
}
export default function Ponds({ token, id }: { token: string; id?: string }) {
  const navigate = useNavigate();
  const [rows, setRows] = useState<Pond[]>([]);
  const [revision, setRevision] = useState(0);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState('');
  const [error, setError] = useState('');
  const [note, setNote] = useState('');
  const [mode, setMode] = useState<Mode>();
  const selected = id ? rows.find(p => p.id === id) : rows[0];
  useEffect(() => {
    let live = true;
    setLoading(true); setFailure('');
    listPonds().then(data => { if (live) setRows(data); })
      .catch(e => { if (live) setFailure(describe(e,'read')); })
      .finally(() => { if (live) setLoading(false); });
    return () => { live = false; };
  }, [revision]);
  useEffect(() => { setMode(undefined); setError(''); }, [id]);
  function open(value?: Mode) { setMode(value); setError(''); setNote(''); }
  function select(next: string) {
    open(); navigate('/farmer/ponds/' + encodeURIComponent(next));
  }
  if (loading) return <p role="status">Đang tải danh sách ao…</p>;
  if (failure) return <section className="aq-panel"><p role="alert">{failure}</p>
    <button onClick={() => setRevision(v => v+1)}>Thử lại</button></section>;
  return <>
    <div className="aq-row aq-heading"><div><h1>Ao của tôi</h1>
      <p>{rows.length} ao · {rows.filter(p => p.deviceMac).length} bo đã gắn</p></div>
      <div className="aq-row"><button disabled={busy} onClick={() => {open();setRevision(v => v+1);}}>Tải lại</button>
      <button disabled={busy} className="aq-primary" onClick={() => open('create')}>＋ Tạo ao</button></div></div>
    {note && <p role="status">{note}</p>}
    {id && !selected && <p role="alert">Không tìm thấy ao trong tài khoản này. Hãy chọn ao khác.</p>}
    <div className="aq-grid">
      <section className="aq-list"><h2><PortalIcon path="/farmer" size={22}/> Danh sách ao</h2>
        {!rows.length && <p>Chọn Tạo ao để gắn bo đầu tiên.</p>}
        {rows.map(row => <button disabled={busy} key={row.id} aria-pressed={selected?.id === row.id && mode !== 'create'}
          onClick={() => select(row.id)}><div><b>{row.pondName}</b><small>{types[row.pondType]}</small></div><Badge row={row} token={token}/></button>)}
      </section>
      {mode && (mode === 'create' || selected) ? <form className="aq-panel" key={mode + id} onSubmit={async event => {
        event.preventDefault();
        if (busy) return;
        const form = new FormData(event.currentTarget);
        const pondName = String(form.get('name') ?? '').trim();
        const pondType = form.get('type') as Pond['pondType'];
        if ((mode === 'create' || mode === 'edit') && !pondName) return setError('Nhập tên ao.');
        let mac = '';
        if (mode === 'create' || mode === 'bind') {
          try { mac = macOf(String(form.get('mac'))); }
          catch (e) { return setError((e as Error).message); }
        }
        if (!navigator.onLine) return setError('Mất mạng. Dữ liệu chưa được gửi. Kết nối lại rồi thử lưu.');
        setBusy(true); setError('');
        try {
          let next: Pond;
          if (mode === 'create') next = await createPond({ pondName, pondType, deviceMac: mac });
          else if (!selected) return;
          else if (mode === 'edit') next = await editPond(selected.id, pondName, pondType);
          else {
            await changeMac(selected.id, mac || undefined);
            next = {...selected, deviceMac: mac || undefined};
          }
          setRows(old => mode === 'create' ? [...old, next] : old.map(p => p.id === next.id ? next : p));
          select(next.id); setNote(titles[mode] + ' thành công.');
        } catch (e) { setError(describe(e,'save')); }
        finally { setBusy(false); }
      }}>
        <h2>{titles[mode]}</h2>
        {mode !== 'create' && <p>{selected?.pondName}</p>}
        {(mode === 'create' || mode === 'edit') && <>
          <label>Tên ao<input name="name" maxLength={120} required defaultValue={mode === 'edit' ? selected?.pondName : ''}/></label>
          <label>Mô hình nuôi<select name="type" defaultValue={mode === 'edit' ? selected?.pondType : 'COMMERCIAL'}>
            {Object.entries(types).map(([key,name]) => <option key={key} value={key}>{name}</option>)}
          </select></label></>}
        {(mode === 'create' || mode === 'bind') && <label>Địa chỉ MAC của bo<input name="mac" onChange={() => setError('')} required placeholder="A1:B2:C3:D4:E5:F8"/><span className="aq-hint">Nhập 12 ký tự trên nhãn bo, có thể bỏ dấu hai chấm.</span></label>}
        {mode === 'unbind' && <p>Gỡ bo {selected?.deviceMac}? Ao sẽ ngừng nhận dữ liệu từ bo này. Bạn có thể gắn bo mới sau đó.</p>}
        {error && <p role="alert">{error}</p>}
        <div className="aq-row"><button disabled={busy} className="aq-primary">{busy ? 'Đang lưu…' : mode === 'unbind' ? 'Xác nhận gỡ' : 'Lưu'}</button>
          <button disabled={busy} type="button" onClick={() => open()}>Hủy</button></div>
      </form> : selected ? <section className="aq-panel aq-details">
        <label className="aq-switch">Chuyển nhanh<select value={selected.id} onChange={e => select(e.target.value)}>
          {rows.map(r => <option key={r.id} value={r.id}>{r.pondName}</option>)}
        </select></label>
        <div className="aq-summary">
          <div><h2>{selected.pondName}</h2><p>{types[selected.pondType]} · <Badge row={selected} token={token}/></p></div>
          <button onClick={() => open('edit')}>Sửa ao</button>
        </div>
        {selected.deviceMac && <Monitor id={selected.id} token={token} mac={selected.deviceMac}/>}
        {!selected.deviceMac && <div className="aq-idle"><h2>Ao chưa gắn bo</h2><p>Gắn bo để bắt đầu theo dõi pH.</p></div>}
        <div className="aq-summary aq-device"><div><small>BO ĐIỀU KHIỂN</small>
          <strong>{selected.deviceMac ?? 'Chưa gắn bo'}</strong></div>
          <button onClick={() => open(selected.deviceMac ? 'unbind' : 'bind')}>{selected.deviceMac ? 'Gỡ bo' : 'Gắn bo'}</button>
        </div>
      </section> : null}
    </div>
  </>;
}
