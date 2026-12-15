import { proxyFetch } from '../native-bridge'

export interface Device { baseUrl: string; token: string; account: string }
export interface Config { device?: Device; intervalSeconds: number; enabled: boolean }

export function uuid() {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  return Array.from(bytes, (v, i) => ([4, 6, 8, 10].includes(i) ? '-' : '') + v.toString(16).padStart(2, '0')).join('')
}

export function normalizeUrl(input: string) {
  const invalid = new Error('请输入完整的题库地址，例如 https://example.com')
  let url: URL
  try { url = new URL(input.trim()) } catch { throw invalid }
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) throw invalid
  return url.href.replace(/\/+$/, '').replace(/\/api$/, '')
}

export function deviceUrl(device: Device, path: string) {
  return device.baseUrl + '/api/device' + path
}

export class ApiError extends Error {
  constructor(readonly status: number, message: string) { super(message) }
}

async function send(device: Device, url: string, body?: unknown, binary = false) {
  const response = await proxyFetch(url, {
    followRedirects: false, timeoutMs: binary ? 25000 : 10000, binary,
    headers: {
      ...(device.token ? { Authorization: 'Bearer ' + device.token } : {}),
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
    },
    method: body === undefined ? 'GET' : 'POST',
    body: JSON.stringify(body),
  })
  if (response.status < 200 || response.status >= 300) {
    let message = '题库请求失败（' + response.status + '）'
    if (response.text.startsWith('{')) {
      try {
        const { detail } = JSON.parse(response.text)
        if (typeof detail === 'string') message = detail.slice(0, 150)
      } catch { message = '题库返回的数据格式错误' }
    }
    throw new ApiError(response.status, message)
  }
  return response
}

export async function request<T>(device: Device, path: string, body?: unknown): Promise<T> {
  const result = await send(device, deviceUrl(device, path), body)
  return result.status === 204 ? undefined as T : JSON.parse(result.text)
}

export async function binary(device: Device, path: string) {
  return (await send(device, deviceUrl(device, path), undefined, true)).bytes
}

export async function imageUrl(device: Device, path: string) {
  if (!/^\/api\/images\/[a-f0-9-]{36}$/.test(path)) throw new Error('题目图片地址无效')
  const response = await send(device, device.baseUrl + path, undefined, true)
  const mime = response.headers['content-type']?.split(';')[0]
  if (!['image/png', 'image/jpeg', 'image/webp'].includes(mime)) throw new Error('题目图片格式不支持')
  return URL.createObjectURL(new Blob([new Uint8Array(response.bytes)], { type: mime }))
}
