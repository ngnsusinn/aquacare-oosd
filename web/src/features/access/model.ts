export const homes = {
  CUSTOMER: '/farmer', ADMIN: '/admin', WAREHOUSE: '/warehouse',
  DELIVERY: '/installation', MAINTENANCE: '/maintenance', SUPPORT: '/support',
} as const;
export type Role = keyof typeof homes;
export const types = {
  ORNAMENTAL: 'Bể cá cảnh', NURSERY: 'Bể ươm giống',
  COMMERCIAL: 'Ao thương phẩm', RAS: 'Hệ thống RAS',
};
export type Pond = {
  id: string; pondName: string; pondType: keyof typeof types;
  deviceMac?: string;
};
export function permitted(role: Role, path: string) {
  return path === homes[role] || (role === 'CUSTOMER' && /^\/farmer\/ponds(\/[^/]+)?$/.test(path));
}
export function macOf(raw: string) {
  const mac = raw.trim().toUpperCase();
  if (/^[0-9A-F]{12}$/.test(mac)) return mac.match(/../g)!.join(':');
  if (/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(mac)) return mac;
  throw Error('MAC cần 12 ký tự từ 0–9 hoặc A–F, ví dụ A1:B2:C3:D4:E5:F8.');
}
export function knownRole(value: unknown): value is Role {
  return typeof value === 'string' && Object.prototype.hasOwnProperty.call(homes, value);
}
export function renewalDelay(token: string, now: number) {
  try {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    const { exp } = JSON.parse(atob(payload));
    if (typeof exp === 'number') {
      const remaining = exp * 1000 - now;
      return Math.max(1000, remaining - Math.min(30000, remaining / 4));
    }
  } catch { /* Use the default interval when the expiry cannot be read. */ }
  return 14 * 60 * 1000;
}
