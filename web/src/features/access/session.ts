import { BaseAPI, Configuration, IdentityApi, PondConfigApi, ResponseError } from '../../api/generated';
import type { TokenPair, HTTPMethod, PondCreate } from '../../api/generated';
import { REST_API_BASE_URL } from '../../api/gateway';
import { knownRole, renewalDelay, types, type Pond } from './model';

const key = 'aquacare.session.v1';
const config = new Configuration({ basePath: REST_API_BASE_URL,
  fetchApi: (url, init) => fetch(url, { ...init, signal: AbortSignal.timeout(15000) }) });
const identity = new IdentityApi(config);
const ponds = new PondConfigApi(config);
// Sprint 2 operations not present in the committed Sprint 1 client.
class ExtraApi extends BaseAPI {
  call(path: string, method: HTTPMethod, body?: object, token?: string) {
    const headers: Record<string,string> = {};
    if (body) headers['Content-Type'] = 'application/json';
    if (token) headers.Authorization = 'Bearer ' + token;
    return this.request({ path, method, body, headers });
  }
}
const extra = new ExtraApi(config);
let pair: TokenPair | null = null;
let pending: Promise<TokenPair> | undefined;
let timer: number | undefined;
let generation = 0;
let message = '';
const listeners = new Set<() => void>();
export const current = () => pair;
export const notice = () => message;
export function subscribe(fn: () => void) {
  listeners.add(fn);
  return () => { listeners.delete(fn); };
}
const notify = () => listeners.forEach(fn => fn());
const expired = 'Phiên đã hết hạn. Vui lòng đăng nhập lại.';
function clear(reason: string) {
  generation++;
  window.clearTimeout(timer);
  pair = null;
  pending = undefined;
  message = reason;
  sessionStorage.removeItem(key);
  notify();
}
function accept(next: TokenPair) {
  if (!next?.accessToken || !next.refreshToken || !knownRole(next.role)) {
    clear('Không xác định được vai trò tài khoản.');
    throw Error('Phản hồi đăng nhập không hợp lệ.');
  }
  // Only the rotation credential survives a reload in this tab.
  sessionStorage.setItem(key, next.refreshToken);
  pair = next;
  message = '';
  window.clearTimeout(timer);
  timer = window.setTimeout(() => { void renew().catch(() => {}); },
    renewalDelay(next.accessToken, Date.now()));
  notify();
  return next;
}
function renew(): Promise<TokenPair> {
  if (pending) return pending;
  const refreshToken = sessionStorage.getItem(key);
  if (!refreshToken) { clear(expired); return Promise.reject(Error(expired)); }
  const version = generation;
  pending = identity.postAuthRefresh({ postAuthRefreshRequest: { refreshToken } })
    .then(value => {
      if (version !== generation) throw Error(expired);
      return accept(value);
    }).catch(error => {
      if (version === generation) clear(error instanceof ResponseError && [401,403,422].includes(error.response.status)
        ? expired : 'Không thể làm mới phiên. Kiểm tra mạng và đăng nhập lại.');
      throw error;
    }).finally(() => { if (generation === version) pending = undefined; });
  return pending;
}
export async function restore() {
  if (!pair && sessionStorage.getItem(key)) await renew().catch(() => {});
}
export async function signIn(email: string, password: string) {
  const result = await identity.postAuthLogin({ postAuthLoginRequest: { email, password } });
  generation++;
  return accept(result);
}
export async function register(email: string, password: string, fullName: string) {
  await extra.call('/auth/register', 'POST', { email, password, fullName });
}
export async function logout() {
  const old = pair;
  clear('');
  const version = generation;
  if (!old) return;
  try {
    await extra.call('/auth/logout', 'POST', { refreshToken: old.refreshToken }, old.accessToken);
  } catch {
    if (generation === version) {
      message = 'Đã thoát trên máy này. Máy chủ chưa xác nhận thu hồi phiên.';
      notify();
    }
  }
}
export function status(error: unknown) {
  return error instanceof ResponseError ? error.response.status : 0;
}
export function describe(error: unknown, action: 'login'|'register'|'read'|'save') {
  const code = status(error);
  if (code === 401) return action === 'login' ? 'Email hoặc mật khẩu chưa đúng.' : expired;
  if (code === 403) return 'Bạn không có quyền thực hiện thao tác này.';
  if (code === 404) return 'Không tìm thấy dữ liệu. Hãy tải lại danh sách.';
  if (code === 409) return action === 'register' ? 'Email đã được đăng ký.' : 'MAC đang được sử dụng. Kiểm tra bo đã gắn ở ao khác hay chưa.';
  if (code === 422) return action === 'save' ? 'MAC lạ hoặc dữ liệu không hợp lệ. Kiểm tra mã trên bo và thông tin ao.' : 'Kiểm tra lại các thông tin đã nhập.';
  if (code === 429) return 'Bạn thử quá nhiều lần. Vui lòng đợi rồi thử lại.';
  if (!code && action === 'save') return 'Mất kết nối khi lưu. Chưa xác nhận kết quả. Kiểm tra mạng và danh sách trước khi thử lại.';
  return 'Không thể kết nối dịch vụ. Kiểm tra mạng và thử lại.';
}
async function authorized<T>(run: (token: string) => Promise<T>): Promise<T> {
  const original = pair;
  const version = generation;
  if (!original) throw Error(expired);
  try { return await run(original.accessToken); }
  catch (e) {
    if (status(e) !== 401 || generation !== version) throw e;
    const updated = original === pair ? await renew() : pair;
    if (!updated || generation !== version || updated.role !== original.role) throw e;
    try { return await run(updated.accessToken); }
    catch (retry) {
      if (status(retry) === 401 && version === generation) clear(expired);
      throw retry;
    }
  }
}
const auth = (token: string) => ({ headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' } });
function toPond(value: Pond) {
  if (!value?.id || !value.pondName || !Object.prototype.hasOwnProperty.call(types, value.pondType))
    throw Error('Dữ liệu ao không hợp lệ');
  return value;
}
export const listPonds = () => authorized(async token => {
  const response = await ponds.getPondsRaw(auth(token));
  const items: Pond[] = await response.raw.json();
  return items.map(toPond);
});
export const createPond = (pondCreate: PondCreate) => authorized(async token =>
  toPond(await (await ponds.postPondsRaw({ pondCreate }, auth(token))).raw.json()));
const pondPath = (id: string) => '/ponds/' + encodeURIComponent(id);
export const editPond = (id: string, pondName: string, pondType: Pond['pondType']) =>
  authorized(async token => toPond(await (await extra.call(pondPath(id), 'PATCH', { pondName, pondType }, token)).json()));
export const changeMac = (id: string, mac?: string) => authorized(token =>
  extra.call(pondPath(id) + '/mac', mac ? 'PUT' : 'DELETE', mac ? { deviceMac: mac } : undefined, token));
