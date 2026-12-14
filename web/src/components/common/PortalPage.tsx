import { Link, useLocation } from 'react-router-dom';
import { portals } from '../../config/portals';
import PortalIcon from './PortalIcon';

export default function PortalPage({ title, description }: { title: string; description: string }) {
  const { pathname } = useLocation();
  return (
    <section className="portal-page">
      <div className="page-heading"><span className="eyebrow">TỔNG QUAN KHÔNG GIAN</span><h1>{title}</h1><p>{description}</p></div>
      <div className="hero-card"><div className="hero-content"><span className="hero-kicker"><span className="status-dot"/> AQUACARE / SPRINT 1</span><h2>{title}</h2><p>{description} Một không gian thống nhất cho các chức năng sẽ được triển khai trong những sprint tiếp theo.</p><span className="hero-tag">Khung ứng dụng</span></div><div className="hero-art" aria-hidden="true"><svg viewBox="0 0 300 200" fill="none"><circle cx="190" cy="100" r="83" stroke="currentColor" opacity=".25"/><circle cx="190" cy="100" r="65" stroke="currentColor" opacity=".4"/><circle cx="190" cy="100" r="47" stroke="currentColor" opacity=".6"/><path d="M0 130Q50 90 100 130T200 130T300 130M0 160Q50 120 100 160T200 160T300 160M0 190Q50 150 100 190T200 190T300 190" stroke="currentColor" opacity=".3" strokeWidth="2"/></svg><span className="hero-icon"><PortalIcon path={pathname} size={52}/></span></div></div>
      <div className="section-heading"><div><h2>Cổng chức năng</h2><p>Điều hướng đến không gian làm việc khác.</p></div><span className="count-label">06 cổng</span></div>
      <div className="portal-grid">{portals.map(portal => <Link key={portal.path} to={portal.path} className={`portal-tile ${pathname === portal.path ? 'portal-tile-active' : ''}`} aria-current={pathname === portal.path ? 'page' : undefined}><span className="tile-icon"><PortalIcon path={portal.path}/></span><div className="tile-body"><h3>{portal.name}</h3><p>{portal.description}</p><span className="tile-link">{pathname === portal.path ? 'Đang mở' : 'Mở cổng'} <span aria-hidden="true">{pathname === portal.path ? '•' : '↗'}</span></span></div></Link>)}</div>
      <div className="foundation-note"><span className="note-icon" aria-hidden="true">i</span><div><strong>Thông tin phiên bản</strong><p>Hiện tại là khung giao diện Sprint 1. Các chức năng nghiệp vụ và phân quyền chưa được triển khai.</p></div></div>
    </section>
  );
}
