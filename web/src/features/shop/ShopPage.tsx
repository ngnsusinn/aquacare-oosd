import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import type { HardwarePackage, PaymentMethod } from '../../api/generated';
import PageBand from '../../components/common/PageBand';
import { commandKey, current, subscribe } from '../access/session';
import {
  addToCart,
  cartCount,
  cartSubtotal,
  clearCart,
  formatVnd,
  getCart,
  PAYMENT_METHOD_LABELS,
  removeFromCart,
  subscribeCart,
  syncCartWithCatalog,
  updateCartQty,
} from './cart';
import { describeCommerceError, getPackageDetail, listPackages, placeOrder } from './commerce';
import './shop.css';

function stockBadge(stockQty: number) {
  if (stockQty <= 0) return { label: 'Hết hàng', cls: 'stock-badge stock-out' };
  if (stockQty <= 3) return { label: `Sắp hết (còn ${stockQty} bộ)`, cls: 'stock-badge stock-low' };
  return { label: `Còn ${stockQty} bộ`, cls: 'stock-badge stock-ok' };
}

function fold(text: string) {
  return text.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replace(/đ/g, 'd').trim();
}

export default function ShopPage({ packageId }: { packageId?: string }) {
  const navigate = useNavigate();
  const user = useSyncExternalStore(subscribe, current);
  const cart = useSyncExternalStore(subscribeCart, getCart);

  const [packages, setPackages] = useState<HardwarePackage[]>([]);
  const [detail, setDetail] = useState<HardwarePackage | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [query, setQuery] = useState('');
  const [detailQty, setDetailQty] = useState(1);
  const [toast, setToast] = useState('');

  // Checkout form state
  const [recipientName, setRecipientName] = useState('');
  const [recipientPhone, setRecipientPhone] = useState('');
  const [shippingAddress, setShippingAddress] = useState('');
  const [paymentMethod, setPaymentMethod] = useState<PaymentMethod>('COD');
  const [notes, setNotes] = useState('');
  const [checkoutBusy, setCheckoutBusy] = useState(false);
  const [checkoutError, setCheckoutError] = useState('');
  const checkoutKeyRef = useRef<string | null>(null);
  const requestSeqRef = useRef(0);

  const resetCheckoutKey = () => {
    checkoutKeyRef.current = null;
  };

  const loadCatalog = useCallback(async () => {
    const seq = ++requestSeqRef.current;
    setLoading(true);
    setLoadError('');
    try {
      const list = await listPackages();
      if (seq !== requestSeqRef.current) return;
      setPackages(list);
      syncCartWithCatalog(list);
      if (packageId) {
        const single = await getPackageDetail(packageId);
        if (seq !== requestSeqRef.current) return;
        setDetail(single);
        setDetailQty(1);
      } else {
        setDetail(null);
      }
    } catch (err) {
      if (seq !== requestSeqRef.current) return;
      const info = await describeCommerceError(err, 'catalog');
      if (seq !== requestSeqRef.current) return;
      setDetail(null);
      setLoadError(info.message);
    } finally {
      if (seq === requestSeqRef.current) {
        setLoading(false);
      }
    }
  }, [packageId]);

  const cancelPending = useCallback(() => {
    requestSeqRef.current += 1;
  }, []);

  useEffect(() => {
    setDetail(null);
    void loadCatalog();
    return cancelPending;
  }, [loadCatalog, cancelPending]);

  const totalItems = cartCount(cart);
  const estimatedSubtotal = cartSubtotal(cart);
  const isCustomer = user?.role === 'CUSTOMER';

  function handleAdd(pkg: HardwarePackage, qty = 1) {
    const added = addToCart(pkg, qty);
    resetCheckoutKey();
    setCheckoutError('');
    if (added) {
      setToast(`Đã thêm "${pkg.name}" vào giỏ hàng.`);
    } else if (pkg.stockQty <= 0) {
      setToast(`"${pkg.name}" hiện đã hết hàng.`);
    } else {
      setToast(`Giỏ hàng đã đạt mức tồn kho tối đa (${pkg.stockQty} bộ) cho "${pkg.name}".`);
    }
  }

  async function handlePlaceOrder(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (checkoutBusy || !isCustomer) return;
    if (cart.length === 0) {
      setCheckoutError('Giỏ hàng đang trống. Hãy chọn ít nhất một gói thiết bị.');
      return;
    }

    const trimmedName = recipientName.trim();
    const trimmedPhone = recipientPhone.trim();
    const trimmedAddress = shippingAddress.trim();
    const trimmedNotes = notes.trim();

    if (!trimmedName) return setCheckoutError('Vui lòng nhập họ tên người nhận.');
    if (!trimmedPhone) return setCheckoutError('Vui lòng nhập số điện thoại liên hệ.');
    const digitCount = trimmedPhone.replace(/\D/g, '').length;
    if (!/^[0-9+()\-\s]{9,20}$/.test(trimmedPhone) || digitCount < 9 || digitCount > 15) {
      return setCheckoutError('Số điện thoại người nhận không hợp lệ (cần 9–15 chữ số).');
    }
    if (!trimmedAddress) return setCheckoutError('Vui lòng nhập địa chỉ trại lắp đặt.');
    if (!navigator.onLine) {
      return setCheckoutError('Mất kết nối mạng. Vui lòng kết nối lại rồi đặt đơn.');
    }

    const idempotencyKey = checkoutKeyRef.current ?? commandKey();
    checkoutKeyRef.current = idempotencyKey;

    setCheckoutBusy(true);
    setCheckoutError('');
    setToast('');
    try {
      const created = await placeOrder(
        {
          items: cart.map(item => ({ packageId: item.packageId, quantity: item.quantity })),
          recipientName: trimmedName,
          recipientPhone: trimmedPhone,
          shippingAddress: trimmedAddress,
          paymentMethod,
          notes: trimmedNotes || undefined,
        },
        idempotencyKey,
      );
      clearCart();
      resetCheckoutKey();
      navigate(`/farmer/orders/${encodeURIComponent(created.id)}`, {
        state: { justCreated: created.orderCode },
      });
    } catch (err) {
      const info = await describeCommerceError(err, 'order-create');
      setCheckoutError(info.message);
      if (info.status === 409) {
        resetCheckoutKey();
        void loadCatalog();
      } else if (info.status === 422 || info.status === 404) {
        resetCheckoutKey();
      }
    } finally {
      setCheckoutBusy(false);
    }
  }

  const term = fold(query);
  const filteredPackages = term
    ? packages.filter(
        pkg =>
          fold(pkg.name).includes(term) ||
          fold(pkg.packageCode).includes(term) ||
          fold(pkg.description ?? '').includes(term),
      )
    : packages;

  return (
    <>
      <PageBand
        title={packageId ? (detail?.name ?? 'Chi tiết gói thiết bị') : 'Cửa hàng thiết bị AquaCare'}
        sub={
          packageId
            ? 'Thông số kỹ thuật, chế độ bảo hành và tồn kho khả dụng theo thời gian thực.'
            : 'Chọn gói phần cứng phù hợp với mô hình ao nuôi của bạn, thêm vào giỏ và đặt mua trực tuyến.'
        }
        actions={
          <>
            {packageId && (
              <Link className="btn btn-ghost" to="/shop">
                ← Danh mục gói
              </Link>
            )}
            {isCustomer && (
              <Link className="btn btn-white" to="/farmer/orders">
                Đơn hàng của tôi
              </Link>
            )}
          </>
        }
      />

      <div className="wrap page">
        {toast && (
          <p className="notice" role="status">
            {toast}
          </p>
        )}

        {loading ? (
          <section className="panel">
            <p role="status">Đang tải danh mục gói thiết bị…</p>
          </section>
        ) : loadError ? (
          <section className="panel">
            <p className="alert" role="alert">
              {loadError}
            </p>
            <div className="row" style={{ marginTop: 14 }}>
              <button className="btn btn-primary" type="button" onClick={() => void loadCatalog()}>
                Thử lại
              </button>
              {packageId && (
                <Link className="btn" to="/shop">
                  Về danh mục gói
                </Link>
              )}
            </div>
          </section>
        ) : packageId && detail ? (
          <section className="panel pkg-detail">
            <div className="form">
              <div className="row">
                <span className="pkg-code">{detail.packageCode}</span>
                <span className={stockBadge(detail.stockQty).cls}>
                  {stockBadge(detail.stockQty).label}
                </span>
                {typeof detail.warrantyMonths === 'number' && (
                  <span className="pkg-warranty">Bảo hành {detail.warrantyMonths} tháng</span>
                )}
              </div>
              <h2>{detail.name}</h2>
              {detail.description && <p className="pkg-desc">{detail.description}</p>}
              {detail.specs && detail.specs.length > 0 && (
                <div>
                  <h3 style={{ marginBottom: 10 }}>Thông số kỹ thuật & thiết bị đi kèm</h3>
                  <ul className="pkg-specs">
                    {detail.specs.map(spec => (
                      <li key={spec}>{spec}</li>
                    ))}
                  </ul>
                </div>
              )}
            </div>

            <div className="pkg-detail-buy">
              <div>
                <p className="muted" style={{ fontSize: 14 }}>
                  Đơn giá niêm yết
                </p>
                <p className="pkg-price">{formatVnd(detail.unitPrice)}</p>
              </div>
              {detail.stockQty > 0 ? (
                <>
                  <div className="row">
                    <span>Số lượng</span>
                    <div className="qty-control">
                      <button
                        type="button"
                        aria-label="Giảm số lượng"
                        disabled={detailQty <= 1}
                        onClick={() => setDetailQty(q => Math.max(1, q - 1))}
                      >
                        −
                      </button>
                      <span>{detailQty}</span>
                      <button
                        type="button"
                        aria-label="Tăng số lượng"
                        disabled={detailQty >= detail.stockQty}
                        onClick={() => setDetailQty(q => Math.min(detail.stockQty, q + 1))}
                      >
                        +
                      </button>
                    </div>
                  </div>
                  <button
                    className="btn btn-primary"
                    type="button"
                    onClick={() => {
                      handleAdd(detail, detailQty);
                      navigate('/shop');
                    }}
                  >
                    Thêm vào giỏ & đi tới thanh toán
                  </button>
                </>
              ) : (
                <p className="alert" role="status">
                  Gói thiết bị này hiện tạm hết hàng. AquaCare không nhận đặt trước.
                </p>
              )}
              <Link className="btn" to="/shop">
                Xem thêm gói khác ({totalItems > 0 ? `Giỏ: ${totalItems}` : 'Danh mục'})
              </Link>
            </div>
          </section>
        ) : (
          <div className="shop-layout">
            <section style={{ display: 'grid', gap: 16 }}>
              <div className="shop-toolbar">
                <input
                  className="input shop-search"
                  type="search"
                  aria-label="Tìm gói thiết bị"
                  placeholder="Tìm theo tên hoặc mã gói thiết bị…"
                  value={query}
                  onChange={e => setQuery(e.target.value)}
                />
                <button className="btn" type="button" onClick={() => void loadCatalog()}>
                  Cập nhật tồn kho
                </button>
              </div>

              {filteredPackages.length === 0 ? (
                <section className="panel">
                  <p role="status">Không tìm thấy gói thiết bị phù hợp.</p>
                </section>
              ) : (
                <div className="shop-grid">
                  {filteredPackages.map(pkg => {
                    const badge = stockBadge(pkg.stockQty);
                    const inCart = cart.find(i => i.packageId === pkg.id)?.quantity ?? 0;
                    const maxed = pkg.stockQty <= 0 || inCart >= pkg.stockQty;
                    return (
                      <article className="pkg-card" key={pkg.id}>
                        <div className="pkg-head">
                          <span className="pkg-code">{pkg.packageCode}</span>
                          <span className={badge.cls}>{badge.label}</span>
                        </div>
                        <h2>{pkg.name}</h2>
                        {pkg.description && <p className="pkg-desc">{pkg.description}</p>}
                        {pkg.specs && pkg.specs.length > 0 && (
                          <ul className="pkg-specs">
                            {pkg.specs.slice(0, 3).map(spec => (
                              <li key={spec}>{spec}</li>
                            ))}
                          </ul>
                        )}
                        <div className="pkg-price-row">
                          <span className="pkg-price">{formatVnd(pkg.unitPrice)}</span>
                          {typeof pkg.warrantyMonths === 'number' && (
                            <span className="pkg-warranty">BH {pkg.warrantyMonths} tháng</span>
                          )}
                        </div>
                        <div className="pkg-actions">
                          <Link className="btn" to={`/shop/${encodeURIComponent(pkg.id)}`}>
                            Chi tiết
                          </Link>
                          <button
                            className="btn btn-primary"
                            type="button"
                            disabled={maxed}
                            onClick={() => handleAdd(pkg, 1)}
                          >
                            {pkg.stockQty <= 0
                              ? 'Hết hàng'
                              : inCart > 0
                                ? `Thêm (+1 · trong giỏ ${inCart})`
                                : 'Thêm vào giỏ'}
                          </button>
                        </div>
                      </article>
                    );
                  })}
                </div>
              )}
            </section>

            <aside className="panel cart-panel" aria-labelledby="cart-title">
              <div className="row" style={{ justifyContent: 'space-between' }}>
                <h2 id="cart-title">
                  Giỏ hàng {totalItems > 0 && <span className="pill-badge">{totalItems}</span>}
                </h2>
                {cart.length > 0 && (
                  <button
                    className="cart-remove"
                    type="button"
                    disabled={checkoutBusy}
                    onClick={() => {
                      clearCart();
                      resetCheckoutKey();
                      setCheckoutError('');
                    }}
                  >
                    Xóa giỏ
                  </button>
                )}
              </div>

              {cart.length === 0 ? (
                <p className="muted">
                  Giỏ hàng đang trống. Chọn gói thiết bị ở danh sách bên cạnh để thêm vào giỏ.
                </p>
              ) : (
                <>
                  <div className="cart-list">
                    {cart.map(item => (
                      <div className="cart-row" key={item.packageId}>
                        <div className="cart-row-top">
                          <div>
                            <strong>{item.name}</strong>
                            <p className="muted" style={{ fontSize: 13 }}>
                              {item.packageCode} · {formatVnd(item.unitPrice)} / bộ · Tồn:{' '}
                              {item.stockQty}
                            </p>
                          </div>
                          <button
                            className="cart-remove"
                            type="button"
                            disabled={checkoutBusy}
                            onClick={() => {
                              removeFromCart(item.packageId);
                              resetCheckoutKey();
                            }}
                          >
                            Xóa
                          </button>
                        </div>
                        <div className="cart-row-bottom">
                          <div className="qty-control">
                            <button
                              type="button"
                              aria-label={`Giảm số lượng ${item.name}`}
                              disabled={checkoutBusy || item.quantity <= 1}
                              onClick={() => {
                                updateCartQty(item.packageId, item.quantity - 1);
                                resetCheckoutKey();
                              }}
                            >
                              −
                            </button>
                            <span>{item.quantity}</span>
                            <button
                              type="button"
                              aria-label={`Tăng số lượng ${item.name}`}
                              disabled={checkoutBusy || item.quantity >= item.stockQty}
                              onClick={() => {
                                updateCartQty(item.packageId, item.quantity + 1);
                                resetCheckoutKey();
                              }}
                            >
                              +
                            </button>
                          </div>
                          <strong>{formatVnd(item.unitPrice * item.quantity)}</strong>
                        </div>
                      </div>
                    ))}
                  </div>

                  <div className="cart-total">
                    <div>
                      <span>Tạm tính</span>
                      <p className="hint">Tổng tiền chính thức do máy chủ tính khi tạo đơn.</p>
                    </div>
                    <strong>{formatVnd(estimatedSubtotal)}</strong>
                  </div>

                  {!user ? (
                    <div className="form">
                      <p className="notice">
                        Đăng nhập bằng tài khoản Người nuôi để hoàn tất đặt đơn. Giỏ hàng của bạn
                        được giữ nguyên.
                      </p>
                      <Link className="btn btn-primary" to="/login" state={{ returnTo: '/shop' }}>
                        Đăng nhập để đặt đơn →
                      </Link>
                    </div>
                  ) : !isCustomer ? (
                    <p className="notice">
                      Chức năng đặt mua thiết bị chỉ dành cho tài khoản Người nuôi (CUSTOMER).
                    </p>
                  ) : (
                    <form className="form" onSubmit={e => void handlePlaceOrder(e)} noValidate>
                      <h3>Thông tin nhận & lắp đặt</h3>
                      <label className="field">
                        Họ và tên người nhận *
                        <input
                          required
                          maxLength={120}
                          autoComplete="name"
                          placeholder="Nguyễn Văn A"
                          value={recipientName}
                          onChange={e => {
                            setRecipientName(e.target.value);
                            resetCheckoutKey();
                          }}
                        />
                      </label>
                      <label className="field">
                        Số điện thoại *
                        <input
                          required
                          type="tel"
                          maxLength={20}
                          autoComplete="tel"
                          placeholder="0901234567"
                          value={recipientPhone}
                          onChange={e => {
                            setRecipientPhone(e.target.value);
                            resetCheckoutKey();
                          }}
                        />
                      </label>
                      <label className="field">
                        Địa chỉ trại lắp đặt *
                        <textarea
                          required
                          maxLength={500}
                          placeholder="Số nhà/Ấp, Xã/Phường, Huyện/Quận, Tỉnh/Thành phố"
                          value={shippingAddress}
                          onChange={e => {
                            setShippingAddress(e.target.value);
                            resetCheckoutKey();
                          }}
                        />
                      </label>
                      <label className="field">
                        Phương thức thanh toán *
                        <select
                          value={paymentMethod}
                          onChange={e => {
                            setPaymentMethod(e.target.value as PaymentMethod);
                            resetCheckoutKey();
                          }}
                        >
                          {Object.entries(PAYMENT_METHOD_LABELS).map(([value, label]) => (
                            <option key={value} value={value}>
                              {label}
                            </option>
                          ))}
                        </select>
                      </label>
                      <label className="field">
                        Ghi chú khảo sát ao (tùy chọn)
                        <textarea
                          maxLength={1000}
                          placeholder="Ví dụ: Ao có sẵn mái che nguồn 220V và WiFi cách bờ 15m…"
                          value={notes}
                          onChange={e => {
                            setNotes(e.target.value);
                            resetCheckoutKey();
                          }}
                        />
                      </label>
                      {checkoutError && (
                        <p className="alert" role="alert">
                          {checkoutError}
                        </p>
                      )}
                      <button className="btn btn-primary" type="submit" disabled={checkoutBusy}>
                        {checkoutBusy ? 'Đang tạo đơn…' : 'Đặt mua ngay'}
                      </button>
                    </form>
                  )}
                </>
              )}
            </aside>
          </div>
        )}
      </div>
    </>
  );
}
