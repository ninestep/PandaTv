import { storageRead, storageWrite } from '../native-bridge'

const key = 'kids-pin'
interface PinRecord {
  salt: string
  hash: string
  failures: number
  retryAt: number
}

async function read(): Promise<PinRecord | null> {
  const saved = await storageRead(key)
  if (saved === null) return null
  const record = JSON.parse(saved) as PinRecord
  if (!record || !/^[0-9a-f]{32}$/.test(record.salt) || !/^[0-9a-f]{64}$/.test(record.hash) ||
      !Number.isSafeInteger(record.retryAt) || record.retryAt < 0 ||
      !Number.isInteger(record.failures) || record.failures < 0 || record.failures > 4) {
    throw new Error('家长密码记录异常')
  }
  return record
}

const hex = (bytes: Uint8Array) => Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')

async function digest(pin: string, salt: Uint8Array<ArrayBuffer>) {
  if (!/^\d{6}$/.test(pin)) throw new Error('请输入 6 位数字密码')
  if (!crypto.subtle) throw new Error('设备缺少安全加密功能，请更新系统或 WebView')
  const pass = await crypto.subtle.importKey('raw', new TextEncoder().encode(pin), 'PBKDF2', false, ['deriveBits'])
  const bits = await crypto.subtle.deriveBits({ name: 'PBKDF2', salt, iterations: 600_000, hash: 'SHA-256' }, pass, 256)
  return hex(new Uint8Array(bits))
}

// 退出面板再打开时，仍要等待上次验证写回失败次数。
let pending = Promise.resolve()
function serial<T>(action: () => Promise<T>) {
  const result = pending.then(action)
  pending = result.then(() => undefined, () => undefined)
  return result
}

export function pinStatus() {
  return serial(async () => {
    const record = await read()
    return { configured: !!record, retryAt: record?.retryAt ?? 0 }
  })
}

export function savePin(pin: string, changing: boolean) {
  return serial(async () => {
    if (Boolean(await read()) !== changing) throw new Error('密码设置已变更，请重新进入')
    const salt = crypto.getRandomValues(new Uint8Array(16))
    const hash = await digest(pin, salt)
    await storageWrite(key, JSON.stringify({ salt: hex(salt), hash, failures: 0, retryAt: 0 }))
  })
}

export function verifyPin(pin: string) {
  return serial(async () => {
    const record = await read()
    if (!record) throw new Error('未设置家长密码')
    if (record.retryAt > Date.now()) return { valid: false, retryAt: record.retryAt }
    const result = await digest(pin, Uint8Array.from(record.salt.match(/../g)!, byte => parseInt(byte, 16)))
    const valid = result === record.hash
    const failures = valid ? 0 : record.failures + 1
    const retryAt = failures === 5 ? Date.now() + 60_000 : 0
    if (!valid || record.failures || record.retryAt) {
      await storageWrite(key, JSON.stringify({ ...record, failures: failures % 5, retryAt }))
    }
    return { valid, retryAt }
  })
}
