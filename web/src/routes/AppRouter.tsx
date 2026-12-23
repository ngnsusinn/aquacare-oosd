import NotFoundPage from '../pages/NotFoundPage';
import PortalIcon from '../components/common/PortalIcon';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { BrowserRouter, Link, Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { portals } from '../config/portals';
import { homes, permitted } from '../features/access/model';
import { current, notice, subscribe, logout, restore } from '../features/access/session';
import Login from '../features/access/Login';
import Ponds from '../features/access/Ponds';
import PondPage from '../features/pond/PondPage';
import '../features/access/style.css';

function Workspace() {
  const [ready, setReady] = useState(false);
  const user = useSyncExternalStore(subscribe, current);
  const info = useSyncExternalStore(subscribe, notice);
  const path = useLocation().pathname.replace(/\/+$/, '') || '/';
  useEffect(() => { void restore().finally(() => setReady(true)); }, []);
  if (!ready) return <p role="status">Đang kiểm tra phiên…</p>;
  if (!user) return path === '/login' || path === '/register'
    ? <Login key={path} registerMode={path === '/register'} info={info}/>
    : <Navigate replace to="/login"/>;
  const home = homes[user.role];
  if (['/', '/login', '/register'].includes(path)) return <Navigate replace to={home}/>;
  if (!Object.keys(homes).some(role => permitted(role as keyof typeof homes, path))) {
    return <NotFoundPage />;
  }
  const portal = portals.find(item => item.path === home)!;
  return <div className="aq">
    <header><div className="aq-row"><Link className="aq-brand" to={home}><span><PortalIcon path="/farmer" size={24}/></span>AquaCare</Link>
      <Link to={home}>{portal.name}</Link></div>
      <div className="aq-row">
        <button onClick={() => void logout()}>Đăng xuất</button>
      </div></header>
    <main className="aq-home">{!permitted(user.role, path)
      ? <section className="aq-panel aq-denied"><span><PortalIcon path="/admin" size={32}/></span><h1>Không có quyền truy cập</h1>
        <p role="alert">Tài khoản {portal.name} không thể mở trang này.</p><Link to={home}>Về cổng {portal.name} →</Link></section>
      : user.role === 'CUSTOMER' ? <Ponds token={user.accessToken} id={path.split('/')[3]}/>
      : <section className="aq-panel"><small>KHÔNG GIAN LÀM VIỆC</small><h1>Cổng {portal.name}</h1><p>{portal.description}</p></section>}
    </main>
  </div>;
}
export default function AppRouter() {
  return <BrowserRouter>
    {import.meta.env.DEV && import.meta.env.MODE === 'mock'
      ? <Routes><Route path="/farmer/ponds/:pondId?" element={<PondPage/>}/><Route path="*" element={<Navigate replace to="/farmer/ponds"/>}/></Routes>
      : <Workspace/>}
  </BrowserRouter>;
}
