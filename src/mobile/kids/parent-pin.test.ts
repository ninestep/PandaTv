import { afterEach, expect, test, vi } from 'vitest'
import { pinStatus, savePin, verifyPin } from './parent-pin'

let saved: string | null = null
vi.mock('../native-bridge', () => ({
  storageRead: async () => saved,
  storageWrite: async (_key: string, value: string) => { saved = value },
}))

afterEach(() => {
  saved = null
  vi.useRealTimers()
})

test('首次设置不可覆盖已有密码，修改后旧密码失效', async () => {
  expect((await pinStatus()).configured).toBe(false)
  await expect(savePin('123', false)).rejects.toThrow('6 位')
  await savePin('003411', false)
  expect(JSON.parse(saved!).hash).toHaveLength(64)
  await expect(savePin('777777', false)).rejects.toThrow('已变更')
  await savePin('811213', true)
  expect((await verifyPin('003411')).valid).toBe(false)
  expect((await verifyPin('811213')).valid).toBe(true)
  expect(JSON.parse(saved!).failures).toBe(0)
})

test('连续尝试按顺序计数，锁定期间即使输入正确也无法通过', async () => {
  vi.useFakeTimers({ toFake: ['Date'] })
  await savePin('714083', false)
  const attempts = await Promise.all([...Array(5).fill('888888'), '714083'].map(verifyPin))
  const retryAt = Date.now() + 60_000
  expect(attempts[4]).toEqual({ valid: false, retryAt })
  expect(attempts[5]).toEqual(attempts[4])
  expect((await pinStatus()).retryAt).toBe(retryAt)
  vi.setSystemTime(retryAt)
  expect((await verifyPin('714083')).valid).toBe(true)
})

test('本地密码记录受损时禁止重新设置', async () => {
  saved = '{}'
  await expect(pinStatus()).rejects.toThrow('异常')
  await expect(savePin('222222', false)).rejects.toThrow('异常')
})
