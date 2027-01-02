import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useLocation } from 'react-router-dom';
import type { Order, OrderStatus } from '../../api/generated';
import PageBand from '../../components/common/PageBand';
import { commandKey } from '../access/session';
import {
  formatDateTime,
  formatVnd,
  ORDER_FLOW_STEPS,
  ORDER_STATUS_META,
  PAYMENT_METHOD_LABELS,
} from './cart';
import { cancelMyOrder, describeCommerceError, getMyOrder, listMyOrders } from './commerce';
import './shop.css';

type FilterGroup = 'ALL' | 'PENDING' | 'ACTIVE' | 'INSTALLED' | 'CANCELLED';

function StatusBadge({ status }: { status: OrderStatus }) {
  const meta = ORDER_STATUS_META[status];
  return <span className={`status-pill status-${meta.tone}`}>{meta.label}</span>;
}

function matchesFilter(order: Order, filter: FilterGroup) {
  if (filter === 'ALL') return true;
  if (filter === 'PENDING') return order.status === 'PENDING';
  if (filter === 'ACTIVE') return ['APPROVED', 'PACKED', 'DELIVERING'].includes(order.status);
  return order.status === filter;
}

export default function OrdersPage({ orderId }: { orderId?: string }) {
  const location = useLocation();
  const justCreated =
    typeof location.state?.justCreated === 'string' ? location.state.justCreated : '';

  const [orders, setOrders] = useState<Order[]>([]);
  const [selected, setSelected] = useState<Order | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [filter, setFilter] = useState<FilterGroup>('ALL');

  // Cancel confirmation state
  const [confirmCancel, setConfirmCancel] = useState(false);
  const [cancelReason, setCancelReason] = useState('');
  const [cancelBusy, setCancelBusy] = useState(false);
  const [cancelError, setCancelError] = useState('');
  const [notice, setNotice] = useState('');
  const [dismissedCreated, setDismissedCreated] = useState(false);
  const cancelKeyRef = useRef<string | null>(null);
  const requestSeqRef = useRef(0);

  const loadData = useCallback(async () => {
    const seq = ++requestSeqRef.current;
    setLoading(true);
    setLoadError('');
    try {
      if (orderId) {
        const order = await getMyOrder(orderId);
        if (seq !== requestSeqRef.current) return;
        setSelected(order);
      } else {
        const list = await listMyOrders();
        if (seq !== requestSeqRef.current) return;
        setOrders(list);
        setSelected(null);
      }
    } catch (err) {
      if (seq !== requestSeqRef.current) return;
      const info = await describeCommerceError(err, 'order-list');
      if (seq !== requestSeqRef.current) return;
      setSelected(null);
      setLoadError(info.message);
    } finally {
      if (seq === requestSeqRef.current) {
        setLoading(false);
      }
    }
  }, [orderId]);

  const cancelPending = useCallback(() => {
    requestSeqRef.current += 1;
  }, []);

  useEffect(() => {
    setSelected(null);
    setConfirmCancel(false);
    setCancelReason('');
    setCancelError('');
    setNotice('');
    setDismissedCreated(false);
    cancelKeyRef.current = null;
    void loadData();
    return cancelPending;
  }, [loadData, cancelPending]);

  async function handleCancelSubmit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selected || cancelBusy) return;

    const idempotencyKey = cancelKeyRef.current ?? commandKey();
    cancelKeyRef.current = idempotencyKey;

    setCancelBusy(true);
    setCancelError('');
    setNotice('');
    try {
      const updated = await cancelMyOrder(selected.id, idempotencyKey, cancelReason);
      setSelected(updated);
      setConfirmCancel(false);
      setCancelReason('');
      setDismissedCreated(true);
      cancelKeyRef.current = null;
      setNotice(`Đã hủy đơn ${updated.orderCode} và hoàn trả tồn kho thành công.`);
    } catch (err) {
      const info = await describeCommerceError(err, 'order-cancel');
      setCancelError(info.message);
      setDismissedCreated(true);
      if (info.status === 409 || info.status === 422) {
        setConfirmCancel(false);
        cancelKeyRef.current = null;
        void loadData();
      }
    } finally {
      setCancelBusy(false);
    }
  }

  const visibleOrders = orders.filter(order => matchesFilter(order, filter));

  return (
    <>
      <PageBand
        title={orderId ? `Đơn hàng ${selected?.orderCode ?? ''}`.trim() : 'Đơn hàng của tôi'}
        sub={
          orderId
            ? 'Theo dõi trạng thái xử lý, danh sách thiết bị và thông tin giao lắp.'
            : 'Tra cứu tất cả đơn mua gói thiết bị AquaCare và tiến độ giao lắp của bạn.'
        }
        actions={
          <>
            {orderId && (
              <Link className="btn btn-ghost" to="/farmer/orders">
                ← Danh sách đơn hàng
              </Link>
            )}
            <Link className="btn btn-white" to="/shop">
              Cửa hàng thiết bị
            </Link>
          </>
        }
      />

      <div className="wrap page">
        {justCreated && !dismissedCreated && selected?.status !== 'CANCELLED' && (
          <p className="notice" role="status">
            Đặt đơn thành công! Mã đơn của bạn là <strong>{justCreated}</strong> (trạng thái Chờ
            duyệt). Tồn kho đã được giữ cho đơn hàng này.
          </p>
        )}
        {notice && (
          <p className="notice" role="status">
            {notice}
          </p>
        )}
        {cancelError && (
          <p className="alert" role="alert">
            {cancelError}
          </p>
        )}

        {loading ? (
          <section className="panel">
            <p role="status">Đang tải thông tin đơn hàng…</p>
          </section>
        ) : loadError ? (
          <section className="panel">
            <p className="alert" role="alert">
              {loadError}
            </p>
            <div className="row" style={{ marginTop: 14 }}>
              <button className="btn btn-primary" type="button" onClick={() => void loadData()}>
                Thử lại
              </button>
              {orderId && (
                <Link className="btn" to="/farmer/orders">
                  Về danh sách đơn
                </Link>
              )}
            </div>
          </section>
        ) : orderId && selected ? (
          <>
            <section className="panel form">
              <div className="order-card-head">
                <div>
                  <p className="muted" style={{ fontSize: 13 }}>
                    Mã đơn hàng
                  </p>
                  <h2 className="order-code">{selected.orderCode}</h2>
                </div>
                <StatusBadge status={selected.status} />
              </div>

              {selected.status === 'CANCELLED' ? (
                <div className="alert" role="status">
                  <strong>Đơn hàng đã bị hủy</strong> vào lúc {formatDateTime(selected.cancelledAt)}
                  {selected.cancelReason ? ` · Lý do: ${selected.cancelReason}` : '.'}
                </div>
              ) : (
                <div className="order-steps" aria-label="Tiến độ vòng đời đơn hàng">
                  {ORDER_FLOW_STEPS.map((step, index) => {
                    const currentIdx = ORDER_FLOW_STEPS.indexOf(selected.status);
                    const state =
                      index < currentIdx ? 'done' : index === currentIdx ? 'current' : 'todo';
                    return (
                      <div className="order-step" key={step} data-state={state}>
                        <span>{ORDER_STATUS_META[step].label}</span>
                      </div>
                    );
                  })}
                </div>
              )}

              {selected.status === 'PENDING' && (
                <div>
                  {!confirmCancel ? (
                    <button
                      className="btn btn-danger"
                      type="button"
                      onClick={() => {
                        setConfirmCancel(true);
                        setCancelError('');
                      }}
                    >
                      Hủy đơn hàng
                    </button>
                  ) : (
                    <form className="cancel-box" onSubmit={e => void handleCancelSubmit(e)}>
                      <strong>Xác nhận hủy đơn {selected.orderCode}?</strong>
                      <p className="muted" style={{ fontSize: 14 }}>
                        Khi hủy, tồn kho các gói thiết bị trong đơn sẽ được hoàn trả ngay lập tức.
                      </p>
                      <label className="field">
                        Lý do hủy (tùy chọn)
                        <input
                          maxLength={500}
                          placeholder="Ví dụ: Đổi gói thiết bị hoặc cập nhật địa chỉ trại"
                          value={cancelReason}
                          onChange={e => {
                            setCancelReason(e.target.value);
                            cancelKeyRef.current = null;
                          }}
                        />
                      </label>
                      <div className="row">
                        <button className="btn btn-danger" type="submit" disabled={cancelBusy}>
                          {cancelBusy ? 'Đang hủy…' : 'Xác nhận hủy đơn'}
                        </button>
                        <button
                          className="btn"
                          type="button"
                          disabled={cancelBusy}
                          onClick={() => {
                            setConfirmCancel(false);
                            setCancelError('');
                          }}
                        >
                          Giữ lại đơn
                        </button>
                      </div>
                    </form>
                  )}
                </div>
              )}
            </section>

            <div className="order-detail-grid">
              <section className="panel form">
                <h3>Chi tiết gói thiết bị</h3>
                <div style={{ overflowX: 'auto' }}>
                  <table className="order-table">
                    <thead>
                      <tr>
                        <th>Gói thiết bị</th>
                        <th className="num">Đơn giá</th>
                        <th className="num">SL</th>
                        <th className="num">Thành tiền</th>
                      </tr>
                    </thead>
                    <tbody>
                      {selected.items.map(item => (
                        <tr key={item.id}>
                          <td>
                            <strong>{item.packageName}</strong>
                            <div className="muted" style={{ fontSize: 13 }}>
                              {item.packageCode}
                            </div>
                          </td>
                          <td className="num">{formatVnd(item.unitPrice)}</td>
                          <td className="num">{item.quantity}</td>
                          <td className="num">
                            <strong>{formatVnd(item.lineTotal)}</strong>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                <div className="cart-total">
                  <span>Tổng thanh toán</span>
                  <strong>{formatVnd(selected.totalAmount)}</strong>
                </div>
              </section>

              <section className="panel form">
                <h3>Thông tin giao lắp & thanh toán</h3>
                <dl className="order-dl">
                  <div>
                    <dt>Người nhận</dt>
                    <dd>{selected.recipientName}</dd>
                  </div>
                  <div>
                    <dt>Số điện thoại</dt>
                    <dd>{selected.recipientPhone}</dd>
                  </div>
                  <div>
                    <dt>Địa chỉ trại lắp đặt</dt>
                    <dd>{selected.shippingAddress}</dd>
                  </div>
                  <div>
                    <dt>Phương thức thanh toán</dt>
                    <dd>{PAYMENT_METHOD_LABELS[selected.paymentMethod]}</dd>
                  </div>
                  {selected.notes && (
                    <div>
                      <dt>Ghi chú khảo sát ao</dt>
                      <dd>{selected.notes}</dd>
                    </div>
                  )}
                  <div>
                    <dt>Thời gian đặt đơn</dt>
                    <dd>{formatDateTime(selected.createdAt)}</dd>
                  </div>
                  <div>
                    <dt>Cập nhật gần nhất</dt>
                    <dd>{formatDateTime(selected.updatedAt)}</dd>
                  </div>
                </dl>
              </section>
            </div>
          </>
        ) : (
          <>
            <div className="shop-toolbar">
              <div className="row" role="group" aria-label="Lọc trạng thái đơn hàng">
                {(
                  [
                    ['ALL', 'Tất cả'],
                    ['PENDING', 'Chờ duyệt'],
                    ['ACTIVE', 'Đang xử lý'],
                    ['INSTALLED', 'Hoàn tất'],
                    ['CANCELLED', 'Đã hủy'],
                  ] as const
                ).map(([value, label]) => (
                  <button
                    key={value}
                    type="button"
                    className={filter === value ? 'btn btn-primary' : 'btn'}
                    aria-pressed={filter === value}
                    onClick={() => setFilter(value)}
                  >
                    {label}
                  </button>
                ))}
              </div>
              <button className="btn" type="button" onClick={() => void loadData()}>
                Tải lại
              </button>
            </div>

            {visibleOrders.length === 0 ? (
              <section className="panel" style={{ display: 'grid', justifyItems: 'start', gap: 14 }}>
                <h2>Chưa có đơn hàng nào</h2>
                <p className="muted">
                  {filter === 'ALL'
                    ? 'Bạn chưa đặt mua gói thiết bị nào. Ghé cửa hàng để xem các gói phần cứng AquaCare.'
                    : 'Không có đơn hàng nào ở trạng thái đã chọn.'}
                </p>
                <Link className="btn btn-primary" to="/shop">
                  Xem gói thiết bị →
                </Link>
              </section>
            ) : (
              <div className="orders-list">
                {visibleOrders.map(order => (
                  <Link
                    className="order-card"
                    key={order.id}
                    to={`/farmer/orders/${encodeURIComponent(order.id)}`}
                  >
                    <div className="order-card-head">
                      <span className="order-code">{order.orderCode}</span>
                      <StatusBadge status={order.status} />
                    </div>
                    <div className="order-meta">
                      <span>Ngày đặt: {formatDateTime(order.createdAt)}</span>
                      <span>Người nhận: {order.recipientName}</span>
                      <span>{PAYMENT_METHOD_LABELS[order.paymentMethod]}</span>
                    </div>
                    <p className="muted" style={{ fontSize: 14 }}>
                      {order.items
                        .map(item => `${item.packageName} × ${item.quantity}`)
                        .join(' · ')}
                    </p>
                    <div className="order-card-foot">
                      <span className="link">Xem chi tiết đơn →</span>
                      <span className="order-amount">{formatVnd(order.totalAmount)}</span>
                    </div>
                  </Link>
                ))}
              </div>
            )}
          </>
        )}
      </div>
    </>
  );
}
