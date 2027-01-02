import type { HardwarePackage, OrderStatus, PaymentMethod } from '../../api/generated';

export interface CartItem {
  packageId: string;
  packageCode: string;
  name: string;
  unitPrice: number;
  stockQty: number;
  quantity: number;
}

const STORAGE_KEY = 'aquacare.cart.v1';
const listeners = new Set<() => void>();

function readInitial(): CartItem[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed.filter(
      (item): item is CartItem =>
        item &&
        typeof item.packageId === 'string' &&
        typeof item.packageCode === 'string' &&
        typeof item.name === 'string' &&
        typeof item.unitPrice === 'number' &&
        Number.isFinite(item.unitPrice) &&
        typeof item.stockQty === 'number' &&
        typeof item.quantity === 'number' &&
        Number.isInteger(item.quantity) &&
        item.quantity >= 1,
    );
  } catch {
    return [];
  }
}

let items: CartItem[] = readInitial();

function commit(next: CartItem[]) {
  items = next;
  try {
    if (next.length === 0) localStorage.removeItem(STORAGE_KEY);
    else localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
  } catch {
    // Ignore storage quota / private mode failures.
  }
  listeners.forEach(fn => fn());
}

export function subscribeCart(fn: () => void) {
  listeners.add(fn);
  return () => {
    listeners.delete(fn);
  };
}

export function getCart(): readonly CartItem[] {
  return items;
}

export function cartCount(list: readonly CartItem[] = items) {
  return list.reduce((sum, item) => sum + item.quantity, 0);
}

export function cartSubtotal(list: readonly CartItem[] = items) {
  return list.reduce((sum, item) => sum + item.unitPrice * item.quantity, 0);
}

export function addToCart(pkg: HardwarePackage, delta = 1) {
  if (pkg.stockQty <= 0 || delta < 1) return false;
  const existing = items.find(i => i.packageId === pkg.id);
  if (existing) {
    const nextQty = Math.min(pkg.stockQty, existing.quantity + delta);
    if (nextQty === existing.quantity) return false;
    commit(
      items.map(i =>
        i.packageId === pkg.id
          ? {
              ...i,
              packageCode: pkg.packageCode,
              name: pkg.name,
              unitPrice: pkg.unitPrice,
              stockQty: pkg.stockQty,
              quantity: nextQty,
            }
          : i,
      ),
    );
    return true;
  }
  commit([
    ...items,
    {
      packageId: pkg.id,
      packageCode: pkg.packageCode,
      name: pkg.name,
      unitPrice: pkg.unitPrice,
      stockQty: pkg.stockQty,
      quantity: Math.min(pkg.stockQty, delta),
    },
  ]);
  return true;
}

export function updateCartQty(packageId: string, quantity: number) {
  if (!Number.isInteger(quantity) || quantity <= 0) {
    removeFromCart(packageId);
    return;
  }
  commit(
    items.map(i =>
      i.packageId === packageId
        ? { ...i, quantity: Math.min(Math.max(1, quantity), Math.max(1, i.stockQty)) }
        : i,
    ),
  );
}

export function removeFromCart(packageId: string) {
  commit(items.filter(i => i.packageId !== packageId));
}

export function clearCart() {
  commit([]);
}

export function syncCartWithCatalog(catalog: readonly HardwarePackage[]) {
  if (items.length === 0) return;
  const byId = new Map(catalog.map(pkg => [pkg.id, pkg]));
  let changed = false;
  const synced: CartItem[] = [];
  for (const item of items) {
    const latest = byId.get(item.packageId);
    if (!latest) {
      changed = true;
      continue;
    }
    const nextQty = latest.stockQty > 0 ? Math.min(item.quantity, latest.stockQty) : item.quantity;
    if (
      latest.name !== item.name ||
      latest.packageCode !== item.packageCode ||
      latest.unitPrice !== item.unitPrice ||
      latest.stockQty !== item.stockQty ||
      nextQty !== item.quantity
    ) {
      changed = true;
    }
    synced.push({
      ...item,
      packageCode: latest.packageCode,
      name: latest.name,
      unitPrice: latest.unitPrice,
      stockQty: latest.stockQty,
      quantity: nextQty,
    });
  }
  if (changed) commit(synced);
}

const vndFormatter = new Intl.NumberFormat('vi-VN');

export function formatVnd(amount: number) {
  return `${vndFormatter.format(Math.round(amount))} ₫`;
}

export function formatDateTime(value: Date | string | null | undefined) {
  if (!value) return '—';
  const date = value instanceof Date ? value : new Date(value);
  if (Number.isNaN(date.getTime())) return '—';
  return new Intl.DateTimeFormat('vi-VN', {
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(date);
}

export const ORDER_STATUS_META: Record<
  OrderStatus,
  { label: string; tone: 'pending' | 'progress' | 'done' | 'cancelled' }
> = {
  PENDING: { label: 'Chờ duyệt', tone: 'pending' },
  APPROVED: { label: 'Đã duyệt', tone: 'progress' },
  PACKED: { label: 'Đang đóng gói kho', tone: 'progress' },
  DELIVERING: { label: 'Đang giao & lắp đặt', tone: 'progress' },
  INSTALLED: { label: 'Hoàn tất', tone: 'done' },
  CANCELLED: { label: 'Đã hủy', tone: 'cancelled' },
};

export const ORDER_FLOW_STEPS: readonly OrderStatus[] = [
  'PENDING',
  'APPROVED',
  'PACKED',
  'DELIVERING',
  'INSTALLED',
];

export const PAYMENT_METHOD_LABELS: Record<PaymentMethod, string> = {
  COD: 'Thanh toán khi giao lắp (COD)',
  BANK_TRANSFER: 'Chuyển khoản ngân hàng',
};
