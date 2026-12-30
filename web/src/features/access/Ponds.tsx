import PageBand from '../../components/common/PageBand';
import Fish from '../../components/water/Fish';
import { onBindingChange, useDeviceStatus } from '../pond/usePondPh';
import { useEffect, useState, useRef } from 'react';
import { useNavigate } from 'react-router-dom';
import Dashboard from '../dashboard/Dashboard';
import { useOtherLayouts } from '../dashboard/useLayout';
import { types, macOf, type Pond } from './model';
import { bindMac, unbindMac, createPond, describe, editPond, listPonds, status } from './session';
import './ponds.css';

type Mode = 'create'|'edit'|'bind'|'unbind';
const titles = { create: 'Tạo ao mới', edit: 'Sửa hồ sơ ao', bind: 'Gắn bo', unbind: 'Gỡ bo' };
function Badge({row}: {row:Pond}) {
  const online = useDeviceStatus(row.id, row.deviceMac);
  if (!row.deviceMac) return <span className="state">Chưa gắn bo</span>;
  return <span className={'state' + (online ? ' state-on' : online === false ? ' state-off' : '')}>● {online === true ? 'Online' : online === false ? 'Offline' : 'Chưa rõ'}</span>;
}
export default function Ponds({ id }: { id?: string }) {
  const navigate = useNavigate();
  const [rows, setRows] = useState<Pond[]>([]);
  const [revision, setRevision] = useState(0);
  const [loading, setLoading] = useState(true);
  const [arranging, setArranging] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState('');
  const [error, setError] = useState('');
  const [note, setNote] = useState('');
  const [mode, setMode] = useState<Mode>();
  const [uncertain, setUncertain] = useState(false);
  const [sync, setSync] = useState(0);
  const [syncNote, setSyncNote] = useState('');
  // A failed read ends the request, but cannot validate a stale binding.
  const bindingVersion = useRef(0);
  const [verifiedVersion, setVerifiedVersion] = useState(0);
  const action = useRef<{ id: string; mac?: string }>();
  const tabs = useRef<HTMLElement>(null);
  const selected = id ? rows.find(p => p.id === id) : rows[0];
  useOtherLayouts(rows, selected?.id);
  useEffect(() => {
    const nav = tabs.current;
    const current = nav?.querySelector<HTMLElement>('[aria-pressed=true]');
    if (nav && current) nav.scrollLeft = current.offsetLeft - nav.offsetLeft - 5;
  }, [selected?.id,loading,mode]);
  const bindingForm = mode === 'bind' || mode === 'unbind';
  const changed = bindingForm && (action.current?.id !== selected?.id || action.current?.mac !== selected?.deviceMac);
  const stale = verifiedVersion !== bindingVersion.current;
  const blocked = busy || !!sync || (bindingForm && (stale || changed));
  useEffect(() => {
    let live = true;
    const version = bindingVersion.current;
    setLoading(true); setFailure('');
    listPonds().then(data => { if (live && version === bindingVersion.current) { setRows(data); setVerifiedVersion(version); } })
      .catch(async e => { const reason = await describe(e,'read'); if (live) setFailure(reason); })
      .finally(() => { if (live) setLoading(false); });
    return () => { live = false; };
  }, [revision]);
  // Coalesce socket notifications. Cancel stale reads when saving or switching views.
  useEffect(() => onBindingChange(() => {
    bindingVersion.current++;
    setSync(n => n + 1);
  }), []);
  useEffect(() => {
    if (!sync || busy || loading) return;
    let live = true;
    const version = bindingVersion.current;
    const timer = window.setTimeout(async () => {
      try {
        const fresh = await listPonds();
        if (!live || version !== bindingVersion.current) return;
        setRows(fresh);
        setVerifiedVersion(version);
        setSyncNote('Đã cập nhật danh sách ao.');
        setSync(0);
      } catch {
        if (!live || version !== bindingVersion.current) return;
        setSyncNote('Chưa đồng bộ được hồ sơ ao. Hãy tải lại danh sách trước khi thao tác.');
        setSync(0);
      }
    }, 100);
    return () => { live = false; window.clearTimeout(timer); };
  }, [sync, busy, loading]);
  useEffect(() => { setMode(undefined); setError(''); setUncertain(false); }, [id]);
  useEffect(() => {
    if (changed) {
      setMode(undefined);
      setError('');
      setSyncNote('Liên kết bo đã thay đổi. Vui lòng kiểm tra MAC hiện tại và xác nhận lại.');
    }
  }, [changed]);
  function open(value?: Mode) {
    if ((value === 'bind' || value === 'unbind') && (sync || verifiedVersion !== bindingVersion.current)) return;
    action.current = selected && { id: selected.id, mac: selected.deviceMac };
    setMode(value); setError(''); setNote(''); setUncertain(false); setSyncNote('');
  }
  function select(next: string) {
    open(); navigate('/farmer/ponds/' + encodeURIComponent(next));
  }
  if (loading) return <><PageBand title="Ao của tôi"/>
    <div className="wrap page"><section className="panel wait"><Fish kind="koi" size={92}/><p role="status">Đang tải danh sách ao…</p></section></div></>;
  if (failure) return <><PageBand title="Ao của tôi"/>
    <div className="wrap page"><section className="panel wait"><p className="alert" role="alert">{failure}</p>
      <button className="btn btn-primary" onClick={() => setRevision(v => v+1)}>Thử lại</button></section></div></>;
  return <>
    <div className="pond-strip">
      <div className="wrap pond-strip-inner">
        <nav ref={tabs} className="pond-list" aria-label="Danh sách ao">
          {rows.map(row => <button className="pond-item" disabled={busy || arranging} key={row.id}
            aria-pressed={selected?.id === row.id && mode !== 'create'} title={row.pondName}
            onClick={() => select(row.id)}><b>{row.pondName}</b><Badge row={row}/></button>)}
          {!rows.length && <strong>Ao của tôi</strong>}
        </nav>
        {!arranging && <div className="row">
          <button className="btn btn-ghost" disabled={busy} onClick={() => {open();setRevision(v => v+1);}}>Tải lại</button>
          <button disabled={busy} className="btn btn-white" onClick={() => open('create')}>＋ Tạo ao</button>
        </div>}
      </div>
    </div>
    <div className="wrap page ponds">
    {!rows.length && !mode && <section className="panel empty"><Fish kind="koi" size={110}/><h1>Chưa có ao</h1><p>Chọn Tạo ao để gắn bo đầu tiên.</p></section>}
    {stale ? <div className="alert" role="alert">
      {sync ? 'Đang kiểm tra liên kết bo…' : 'Chưa đồng bộ được hồ sơ ao. Tạm khóa gắn/gỡ bo cho đến khi tải lại thành công.'}
      {!sync && <button className="btn" type="button" disabled={busy} onClick={() => setSync(n => n + 1)}>Thử lại</button>}
    </div> : syncNote && <p className="notice" role="status">{syncNote}</p>}
    {note && <p className="notice" role="status">{note}</p>}
    {id && !selected && mode !== 'create' && <p className="alert" role="alert">Không tìm thấy ao trong tài khoản này. Hãy chọn ao khác.</p>}
      {mode && (mode === 'create' || selected) ? <form className="panel form pond-form" key={mode + id} onSubmit={async event => {
        event.preventDefault();
        if (blocked || (bindingForm && verifiedVersion !== bindingVersion.current)) return;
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
        setBusy(true); setError(''); setUncertain(false); setSyncNote('');
        try {
          let next: Pond;
          if (mode === 'create') next = await createPond({ pondName, pondType, deviceMac: mac });
          else if (!selected) return;
          else if (mode === 'edit') next = await editPond(selected.id, pondName, pondType);
          else {
            if (mode === 'unbind') {
              const confirmed = action.current;
              if (!confirmed?.mac || confirmed.id !== selected.id || confirmed.mac !== selected.deviceMac) return;
              await unbindMac(confirmed.id, confirmed.mac);
            } else {
              await bindMac(selected.id, mac);
            }
            next = {...selected, deviceMac: mac || undefined};
          }
          setRows(old => mode === 'create' && !old.some(p => p.id === next.id) ? [...old, next] : old.map(p => p.id === next.id ? next : p));
          select(next.id); setNote(titles[mode] + ' thành công.');
        } catch (e) {
          if (mode === 'unbind' && [409, 412, 404, 405].includes(status(e))) {
            // Never fall back to an unconditional DELETE, even on an older gateway.
            bindingVersion.current++;
            open();
            setNote([409, 412].includes(status(e))
              ? 'Liên kết bo đã thay đổi. Chưa gỡ bo. Kiểm tra MAC hiện tại và xác nhận lại.'
              : 'Chưa gỡ bo. Không tìm thấy ao hoặc dịch vụ chưa hỗ trợ gỡ theo MAC.');
            setSync(n => n + 1);
            return;
          }
          setUncertain(status(e) === 504);
          setError(await describe(e,mode));
        }
        finally { setBusy(false); }
      }}>
        <h2>{titles[mode]}</h2>
        {mode !== 'create' && <p>{selected?.pondName}</p>}
        {(mode === 'create' || mode === 'edit') && <>
          <label className="field">Tên ao<input name="name" maxLength={120} required defaultValue={mode === 'edit' ? selected?.pondName : ''}/></label>
          <label className="field">Mô hình nuôi<select name="type" defaultValue={mode === 'edit' ? selected?.pondType : 'COMMERCIAL'}>
            {Object.entries(types).map(([key,name]) => <option key={key} value={key}>{name}</option>)}
          </select></label></>}
        {(mode === 'create' || mode === 'bind') && <label className="field">Địa chỉ MAC của bo<input name="mac" maxLength={17} onChange={() => { if (!uncertain) setError(''); }} required placeholder="A1:B2:C3:D4:E5:F8"/><span className="hint">Nhập 12 ký tự trên nhãn bo, có thể bỏ dấu hai chấm.</span></label>}
        {mode === 'unbind' && <p>Gỡ bo {selected?.deviceMac}? Ao sẽ ngừng nhận dữ liệu từ bo này. Bạn có thể gắn bo mới sau đó.</p>}
        {error && <p className="alert" role="alert">{error}</p>}
        {uncertain && <button className="btn" type="button" disabled={!!sync} onClick={() => setSync(n => n + 1)}>
          {sync ? 'Đang đối chiếu…' : 'Đối chiếu danh sách ao'}
        </button>}
        <div className="row"><button disabled={blocked} className="btn btn-primary">{busy ? 'Đang lưu…' : mode === 'unbind' ? 'Xác nhận gỡ' : 'Lưu'}</button>
          <button className="btn" disabled={busy} type="button" onClick={() => open()}>Hủy</button></div>
      </form> : selected ? <section className="pond-detail">
        <Dashboard key={selected.id} summary={selected} mac={selected.deviceMac} name={selected.pondName}
          info={<>{types[selected.pondType]} · <Badge row={selected}/></>}
          onEditing={setArranging} onEditPond={() => open('edit')}/>
        <div className="pond-device"><div><span>Bo điều khiển</span>
          <strong>{selected.deviceMac ?? 'Chưa gắn bo'}</strong></div>
          <button className="btn" disabled={arranging || stale || !!sync} onClick={() => open(selected.deviceMac ? 'unbind' : 'bind')}>{selected.deviceMac ? 'Gỡ bo' : 'Gắn bo'}</button>
        </div>
      </section> : null}
    </div>
  </>;
}
