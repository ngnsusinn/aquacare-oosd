import { useSyncExternalStore, type ReactNode } from 'react';
import { Link, useLocation } from 'react-router-dom';
import Brand from '../components/common/Brand';
import type { Role } from '../features/access/model';
import { cartCount, getCart, subscribeCart } from '../features/shop/cart';

/** Khung của các trang sau đăng nhập. Mỗi trang tự đặt PageBand ngay dưới thanh trên cùng. */
export default function AppShell({ home, portalName, role, onLogout, children }: {
  home: string; portalName: string; role?: Role; onLogout: () => void; children: ReactNode;
}) {
  const { pathname } = useLocation();
  const cart = useSyncExternalStore(subscribeCart, getCart);
  const count = cartCount(cart);
  const isShop = pathname === '/shop' || pathname.startsWith('/shop/');
  const isOrders = pathname === '/farmer/orders' || pathname.startsWith('/farmer/orders/');
  const isPonds = pathname === '/farmer' || pathname.startsWith('/farmer/ponds');

  return (
    <div className="shell">
      <header className="shell-bar">
        <div className="wrap row">
          <Link className="brand" to={home}><Brand/></Link>
          {role === 'CUSTOMER' ? (
            <nav className="shell-nav" aria-label="Điều hướng người nuôi">
              <Link className="shell-nav-link" aria-current={isPonds ? 'page' : undefined} to="/farmer">
                Ao của tôi
              </Link>
              <Link className="shell-nav-link" aria-current={isShop ? 'page' : undefined} to="/shop">
                Cửa hàng{count > 0 ? ` (${count})` : ''}
              </Link>
              <Link className="shell-nav-link" aria-current={isOrders ? 'page' : undefined} to="/farmer/orders">
                Đơn hàng
              </Link>
            </nav>
          ) : (
            <Link className="shell-portal" to={home}>{portalName}</Link>
          )}
          <button className="btn btn-ghost shell-out" onClick={onLogout}>Đăng xuất</button>
        </div>
      </header>
      <main>{children}</main>
    </div>
  );
}
