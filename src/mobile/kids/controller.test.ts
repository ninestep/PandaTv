import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { createKidsController } from './controller'

const config = { enabled: true, intervalSeconds: 10, device: { baseUrl: 'https://quiz.test', token: 'fixture', account: 'parent' } }
let saved: string | null
let failed: boolean
vi.mock('../native-bridge', () => ({
  storageRead: async () => saved,
  storageWrite: async (_key: string, value: string) => {
    if (failed) throw new Error('no space')
    saved = value
  },
}))

beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('window', globalThis)
  saved = null
  failed = false
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

test('跨集累计实际观看时间，重启仍锁定同一任务，旧回调不能解除新题', async () => {
  let kids = await createKidsController()
  await kids.save(config)
  kids.watching(true)
  await vi.advanceTimersByTimeAsync(5200)
  kids.watching(false)
  await vi.advanceTimersByTimeAsync(30000)
  expect(kids.blocked()).toBe(false)
  kids = await createKidsController()
  kids.watching(true)
  await vi.advanceTimersByTimeAsync(4800)
  const id = kids.snapshot().eventId!
  expect(id).toBeTruthy()
  kids = await createKidsController()
  expect(kids.blocked()).toBe(true)
  expect(kids.snapshot().eventId).toBe(id)
  await kids.complete(id)
  kids.watching(true)
  await vi.advanceTimersByTimeAsync(10000)
  await expect(kids.complete(id)).rejects.toThrow()
  expect(kids.blocked()).toBe(true)
})

test('存储异常先暂停，写入成功后才允许加载任务和恢复播放', async () => {
  const kids = await createKidsController()
  await kids.save(config)
  kids.watching(true)
  await vi.advanceTimersByTimeAsync(8000)
  failed = true
  await vi.advanceTimersByTimeAsync(2000)
  expect(kids.blocked()).toBe(true)
  expect(kids.ready()).toBe(false)
  failed = false
  kids.retry()
  await vi.advanceTimersByTimeAsync(1)
  expect(kids.ready()).toBe(true)
  expect(kids.blocked()).toBe(true)
  const id = JSON.parse(saved!).eventId
  failed = true
  await expect(kids.complete(id)).rejects.toThrow()
  expect(kids.blocked()).toBe(true)
  expect((await createKidsController()).snapshot().eventId).toBe(id)
})
