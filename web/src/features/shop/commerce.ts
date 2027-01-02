import {
  CommerceOpsApi,
  Configuration,
  FetchError,
  ResponseError,
  type HardwarePackage,
  type ModelError,
  type Order,
  type OrderCreate,
} from '../../api/generated';
import { REST_API_BASE_URL } from '../../api/gateway';
import { authorized } from '../access/session';

const config = new Configuration({
  basePath: REST_API_BASE_URL,
  fetchApi: (url, init) => fetch(url, { ...init, signal: AbortSignal.timeout(15000) }),
});

const commerceApi = new CommerceOpsApi(config);

const bearer =
  (token: string) =>
  async ({ init }: { init: RequestInit }) => {
    const headers = new Headers(init.headers);
    headers.set('Authorization', 'Bearer ' + token);
    return { headers };
  };

export function listPackages(): Promise<HardwarePackage[]> {
  return commerceApi.getPackages({ cache: 'no-store' });
}

export function getPackageDetail(packageId: string): Promise<HardwarePackage> {
  return commerceApi.getPackage({ packageId }, { cache: 'no-store' });
}

export function listMyOrders(): Promise<Order[]> {
  return authorized(token => commerceApi.getOrders(bearer(token)));
}

export function getMyOrder(orderId: string): Promise<Order> {
  return authorized(token => commerceApi.getOrder({ orderId }, bearer(token)));
}

export function placeOrder(orderCreate: OrderCreate, idempotencyKey: string): Promise<Order> {
  return authorized(token =>
    commerceApi.postOrders({ idempotencyKey, orderCreate }, bearer(token)),
  );
}

export function cancelMyOrder(
  orderId: string,
  idempotencyKey: string,
  reason?: string,
): Promise<Order> {
  const trimmed = reason?.trim();
  return authorized(token =>
    commerceApi.postOrdersCancel(
      {
        orderId,
        idempotencyKey,
        orderCancelRequest: trimmed ? { reason: trimmed } : undefined,
      },
      bearer(token),
    ),
  );
}

export async function describeCommerceError(
  error: unknown,
  action: 'catalog' | 'order-list' | 'order-create' | 'order-cancel',
): Promise<{ code?: string; status: number; message: string }> {
  if (error instanceof FetchError) {
    return {
      status: 0,
      message:
        action === 'order-create' || action === 'order-cancel'
          ? 'Mất kết nối khi gửi yêu cầu. Vui lòng kiểm tra mục Đơn hàng của tôi trước khi thử lại.'
          : 'Không thể kết nối máy chủ cửa hàng. Vui lòng kiểm tra mạng và thử lại.',
    };
  }
  if (!(error instanceof ResponseError)) {
    return {
      status: 0,
      message: 'Có lỗi xảy ra khi xử lý dữ liệu. Vui lòng thử lại.',
    };
  }
  const status = error.response.status;
  const body: Partial<ModelError> | null = await error.response
    .clone()
    .json()
    .catch(() => null);
  const code = typeof body?.code === 'string' ? body.code : undefined;
  const detail = typeof body?.message === 'string' ? body.message.trim() : '';

  if (detail) {
    return { code, status, message: detail };
  }
  if (status === 401) {
    return { code, status, message: 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.' };
  }
  if (status === 403) {
    return { code, status, message: 'Tài khoản hiện tại không có quyền thực hiện thao tác này.' };
  }
  if (status === 404) {
    return {
      code,
      status,
      message:
        action === 'catalog'
          ? 'Không tìm thấy gói thiết bị này.'
          : 'Không tìm thấy đơn hàng yêu cầu.',
    };
  }
  if (status === 409) {
    if (action === 'order-create') {
      return {
        code,
        status,
        message: 'Số lượng đặt vượt tồn kho khả dụng hiện tại. Vui lòng cập nhật giỏ hàng.',
      };
    }
    return {
      code,
      status,
      message: 'Trạng thái đơn hàng đã thay đổi nên không thể thực hiện thao tác này.',
    };
  }
  if (status === 422) {
    return {
      code,
      status,
      message: 'Thông tin nhập chưa hợp lệ. Vui lòng kiểm tra lại người nhận, số điện thoại và địa chỉ.',
    };
  }
  if (status === 429) {
    return { code, status, message: 'Bạn thao tác quá nhanh. Vui lòng đợi giây lát rồi thử lại.' };
  }
  return { code, status, message: 'Dịch vụ tạm thời gián đoạn. Vui lòng thử lại sau.' };
}
