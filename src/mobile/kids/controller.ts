import { storageRead, storageWrite } from '../native-bridge'
import { normalizeUrl, uuid, type Config } from './api'

interface Stored {
  config: Config
  watchedMs: number
  eventId?: string
}
const key = 'kids-state'

function validate(state: Stored) {
  const { enabled, intervalSeconds, device } = state.config
  if (typeof enabled !== 'boolean' || !Number.isSafeInteger(intervalSeconds) || intervalSeconds < 10 ||
      !Number.isFinite(state.watchedMs) || state.watchedMs < 0 ||
      (enabled && !device) || (device && (!device.token || normalizeUrl(device.baseUrl) !== device.baseUrl)) ||
      (state.eventId !== undefined && (!enabled || typeof state.eventId !== 'string' || !state.eventId))) {
    throw new Error('儿童模式设置损坏，请检查设备存储')
  }
}

// 原生私有目录跨 WebView 端口和应用重启保留。先写入任务标识再请求题库。
export async function createKidsController() {
  const raw = await storageRead(key)
  let state: Stored = raw === null
    ? { config: { enabled: false, intervalSeconds: 60 }, watchedMs: 0 }
    : JSON.parse(raw)
  validate(state)
  let started: number | undefined
  let timer: number | undefined
  let parent = false
  let failure = false
  let pending = false
  const listeners = new Set<() => void>()
  let snapshot = { ...state, parent, failure }
  function publish() {
    snapshot = { ...state, parent, failure }
    for (const listener of listeners) listener()
  }
  let writes = Promise.resolve()
  function write(next: Stored) {
    const value = JSON.stringify(next)
    const result = writes.then(() => storageWrite(key, value))
    writes = result.catch(() => {
      failure = true
      cancel()
      publish()
    })
    return result
  }
  function cancel() {
    clearTimeout(timer)
    started = undefined
  }
  function blocked() { return !!state.eventId || failure || pending }
  function advance(keepPlaying: boolean) {
    if (started === undefined) return
    const now = performance.now()
    state = { ...state, watchedMs: state.watchedMs + Math.max(0, now - started) }
    cancel()
    if (state.watchedMs >= state.config.intervalSeconds * 1000) {
      state.eventId = uuid()
      pending = true
      parent = false
      publish()
      void write(state).then(() => {
        pending = false
        publish()
      }, () => { pending = false })
    } else {
      void write(state)
      if (keepPlaying) start()
    }
  }
  function start() {
    if (started !== undefined || blocked() || !state.config.enabled) return
    started = performance.now()
    timer = window.setTimeout(() => advance(true), Math.min(2000, state.config.intervalSeconds * 1000 - state.watchedMs))
  }
  async function replace(next: Stored) {
    validate(next)
    await write(next)
    state = next
    failure = false
    publish()
  }
  return {
    snapshot: () => snapshot,
    subscribe(listener: () => void) {
      listeners.add(listener)
      return () => { listeners.delete(listener) }
    },
    enabled: () => state.config.enabled,
    blocked,
    watching(active: boolean) { if (active) start(); else advance(false) },
    settings() { if (!blocked()) { parent = true; publish() } },
    close() { parent = false; publish() },
    async save(config: Config) {
      if (blocked() || started !== undefined) throw new Error('请先暂停播放并完成当前答题')
      const same = config.enabled && state.config.device?.token === config.device?.token
      const watchedMs = same ? state.watchedMs : 0
      await replace({ config, watchedMs, ...(watchedMs >= config.intervalSeconds * 1000 ? { eventId: uuid() } : {}) })
    },
    async complete(eventId: string) {
      if (eventId !== state.eventId || pending) throw new Error('答题任务已变更，请重试')
      await replace({ config: state.config, watchedMs: 0 })
    },
    retry() {
      if (pending || !failure) return
      pending = true
      void write(state).then(() => {
        pending = false
        failure = false
        publish()
      }, () => { pending = false })
    },
    ready: () => !pending && !failure,
  }
}
export type KidsController = Awaited<ReturnType<typeof createKidsController>>
