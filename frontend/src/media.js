// 构建时可替换为同一个 Bucket 的 HTTPS 地址或绑定的图片域名。
export const imageOrigin = (import.meta.env.VITE_PRODUCT_IMAGE_ORIGIN
  || 'https://lijunhao-firstbucket.oss-cn-beijing.aliyuncs.com').replace(/\/+$/, '');
