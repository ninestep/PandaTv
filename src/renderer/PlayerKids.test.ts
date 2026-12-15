import { afterEach, expect, test, vi } from 'vitest'
import { bindKidsPlayback } from './PlayerKids'

afterEach(() => vi.unstubAllGlobals())

function player() {
  const page = Object.assign(new EventTarget(), { hidden: false })
  vi.stubGlobal('document', page)
  const video = Object.assign(new EventTarget(), {
    readyState: 3, HAVE_FUTURE_DATA: 3, paused: false, ended: false, seeking: false,
    pause() { this.paused = true },
  })
  const state = { enabled: true, blocked: false, remote: false }
  const watching = vi.fn()
  const gate = vi.fn()
  const notify = new EventTarget()
  const detach = bindKidsPlayback({
    enabled: () => state.enabled, blocked: () => state.blocked, watching,
    subscribe(callback) {
      notify.addEventListener('change', callback)
      return () => notify.removeEventListener('change', callback)
    },
  }, video as unknown as HTMLVideoElement, () => state.remote, gate)
  return { video, watching, gate, state, detach,
    emit: (name: string) => video.dispatchEvent(new Event(name)),
    hide(hidden: boolean) { page.hidden = hidden; page.dispatchEvent(new Event('visibilitychange')) },
    lock(blocked: boolean) { state.blocked = blocked; notify.dispatchEvent(new Event('change')) },
  }
}

test('暂停、缓冲和跳转期间停止计时，离开时结算最后一段', () => {
  const { video, emit, watching, detach } = player()
  emit('play')
  expect(watching).not.toHaveBeenCalled()
  emit('playing')
  emit('timeupdate')
  video.readyState = 2
  emit('waiting')
  emit('timeupdate')
  video.readyState = 3
  emit('playing')
  video.seeking = true
  emit('seeking')
  emit('timeupdate')
  video.seeking = false
  emit('seeked')
  video.paused = true
  emit('pause')
  video.paused = false
  emit('playing')
  detach()
  emit('playing')
  expect(watching.mock.calls.flat()).toEqual([true, false, true, false, true, false, true, false])
})

test('未完成答题时系统播放指令、切换前后台都不能恢复视频', () => {
  const { emit, video, gate, lock, watching, hide } = player()
  emit('playing')
  lock(true)
  expect(video.paused).toBe(true)
  video.paused = false
  emit('play')
  expect(video.paused).toBe(true)
  hide(true)
  lock(false)
  expect(gate.mock.calls.flat()).toEqual([true])
  hide(false)
  expect(gate.mock.calls.flat()).toEqual([true, false])
  expect(watching.mock.calls.flat()).toEqual([true, false])
})

test('DLNA 接管后本地媒体事件不再改变远端计时', () => {
  const { emit, video, state, watching, gate, hide } = player()
  state.remote = true
  emit('play')
  expect(video.paused).toBe(true)
  emit('pause')
  expect(watching).not.toHaveBeenCalled()
  hide(true)
  expect(gate).toHaveBeenCalledWith(true)
})
