import { env } from '../config/env';

function buildGatewayUrl(path: string): URL {
  if (!path.startsWith('/') || path.startsWith('//')) {
    throw new Error('Đường dẫn API không hợp lệ.');
  }

  const url = new URL(path, env.kongBaseUrl);

  if (url.origin !== env.kongBaseUrl) {
    throw new Error(
      'Không được gọi API ngoài Kong Gateway.',
    );
  }

  return url;
}

export function buildRestUrl(path: string): string {
  return buildGatewayUrl(path).toString();
}

export function buildWebSocketUrl(path: string): string {
  const url = buildGatewayUrl(path);

  url.protocol =
    url.protocol === 'https:' ? 'wss:' : 'ws:';

  return url.toString();
}