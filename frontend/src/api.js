let csrfRequest;

// Cookie 由浏览器管理。写请求再附上从当前会话获取的 CSRF 令牌。
export function clearCsrf() {
  csrfRequest = undefined;
}

export async function api(path, options = {}) {
  let result;
  if ((options.method || 'GET') === 'POST') {
    for (let attempt = 0; attempt < 2; attempt++) {
      csrfRequest ??= fetchApi('/api/auth/csrf');
      const ticket = await csrfRequest;
      if (!ticket.ok || !ticket.data?.token) {
        clearCsrf();
        return { ...ticket, ok: false, message: '暂时无法取得会话校验令牌，请重试。' };
      }
      result = await fetchApi(path, {
        ...options,
        headers: { ...options.headers, 'X-CSRF-TOKEN': ticket.data.token }
      });
      if (result.data?.code !== 'CSRF_INVALID') break;
      clearCsrf();
    }
  } else {
    result = await fetchApi(path, options);
  }
  if (result.status === 401 && /^\/api\/(orders|admin|auth\/(?:username|password|avatar))(?:[/?]|$)/.test(path)) {
    clearCsrf();
    window.dispatchEvent(new Event('mall-session-expired'));
  }
  return result;
}

export const orderPath = id => '/api/orders/' + encodeURIComponent(id);

async function fetchApi(path, { method = 'GET', body, headers = {} } = {}) {
  const result = { method, path, ok: false };
  const formData = body instanceof FormData;
  try {
    const response = await fetch(path, {
      method,
      cache: 'no-store',
      credentials: 'same-origin',
      redirect: 'error',
      headers: {
        Accept: 'application/json',
        ...(body && !formData ? { 'Content-Type': 'application/json' } : {}),
        ...headers
      },
      body: formData ? body : body ? JSON.stringify(body) : undefined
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
