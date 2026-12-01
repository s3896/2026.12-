export const buyerHeaders = { 'X-Demo-User': 'demo-001' };
export const orderPath = id => '/api/orders/' + encodeURIComponent(id);

export async function api(path, { method = 'GET', body, headers = {} } = {}) {
  const result = { method, path, ok: false };
  try {
    const response = await fetch(path, {
      method,
      cache: 'no-store',
      redirect: 'error',
      headers: {
        Accept: 'application/json',
        ...(body ? { 'Content-Type': 'application/json' } : {}),
        ...headers
      },
      body: body ? JSON.stringify(body) : undefined
    });
    result.status = response.status;
    result.ok = response.ok;
    result.location = response.headers.get('Location');
    result.requestId = response.headers.get('X-Request-ID');
    result.raw = await response.text();
    try {
      result.data = JSON.parse(result.raw);
    } catch {
      result.data = null;
    }
  } catch {
    result.ok = false;
    result.message = '浏览器无法取得接口响应，请检查联调入口和网络。';
  }
  return result;
}

export function validate(result, matches, message) {
  return result.ok && !matches(result.data) ? { ...result, ok: false, message } : result;
}

export const isPage = data => Array.isArray(data?.items) && Number.isInteger(data.page)
  && Number.isInteger(data.size) && data.size > 0 && Number.isInteger(data.total);
export const isProduct = data => typeof data?.productId === 'string' && typeof data.name === 'string'
  && Number.isInteger(data.priceCents) && Number.isInteger(data.availableStock);
export const isOrder = data => typeof data?.orderId === 'string' && typeof data.productName === 'string'
  && typeof data.status === 'string' && Number.isInteger(data.amountCents);
