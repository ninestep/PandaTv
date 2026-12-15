import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { binary, request } from './api'
import { speak } from './speech'

vi.mock('./api', () => ({
  binary: vi.fn(),
  request: vi.fn(),
  deviceUrl: (device: { baseUrl: string }, path: string) => device.baseUrl + '/api/device' + path,
}))
vi.mock('../native-bridge', () => ({
  getNativeConfigSync: () => ({ token: 'local-test', origin: 'http://127.0.0.1:9988' }),
}))

const device = { baseUrl: 'https://quiz.example.org', token: 'test-device', account: 'test' }
const speech = '/tasks/task/speech'
const generate = { status: 'generate', key: 'c'.repeat(64), lease: 'claim', voice: 'en-US-JennyNeural', rate: -20, pitch: 0, edge: {} }
const mp3 = () => new Response('ID3 audio', { headers: { 'Content-Type': 'audio/mpeg' } })
const read = (signal = new AbortController().signal) => speak(device, 'task', 'issue', 'Good morning!', signal)
const calls: string[] = []
const fetch = vi.fn<typeof globalThis.fetch>()
let done: () => void

class Player {
  onended?: () => void
  async play() {
    calls.push('play')
    done = () => this.onended?.()
  }
  pause() { calls.push('pause') }
  removeAttribute() {}
}

beforeEach(() => {
  calls.length = 0
  vi.stubGlobal('window', {})
  vi.stubGlobal('Audio', Player)
  vi.stubGlobal('fetch', fetch)
  vi.mocked(binary).mockResolvedValue(new Uint8Array([1, 2, 3]))
})
afterEach(() => {
  vi.resetAllMocks()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe('移动端背诵朗读', () => {
  it('其他设备合成期间短暂等待，重读先核对素材键，替换录音后下载新版本', async () => {
    const key = 'a'.repeat(64)
    const next = 'b'.repeat(64)
    vi.mocked(request)
      .mockResolvedValueOnce({ status: 'waiting', key })
      .mockResolvedValueOnce({ status: 'ready', key })
      .mockResolvedValueOnce({ status: 'ready', key })
      .mockResolvedValueOnce({ status: 'ready', key: next })
    vi.useFakeTimers()
    for (let n = 0; n < 3; n++) {
      const result = read()
      await vi.advanceTimersByTimeAsync(600)
      done()
      await result
    }
    expect(calls).toEqual(['play', 'pause', 'play', 'pause', 'play', 'pause'])
    expect(vi.mocked(binary).mock.calls.map(call => call[1])).toEqual(
      [key, next].map(id => speech + '?issue_id=issue&key=' + id),
    )
    expect(fetch).not.toHaveBeenCalled()
  })

  it('先开始播放再上传，切题立即停播且不等待上传结果', async () => {
    vi.mocked(request).mockResolvedValue(generate)
    let finish!: (response: Response) => void
    fetch.mockResolvedValueOnce(mp3()).mockImplementationOnce(() => {
      calls.push('upload')
      return new Promise(resolve => { finish = resolve })
    })
    const controller = new AbortController()
    const result = read(controller.signal)
    await vi.waitFor(() => expect(calls).toEqual(['play', 'upload']))
    const [synthesis, upload] = fetch.mock.calls
    expect(synthesis[0]).toBe('http://127.0.0.1:9988/__panda/kids/synthesize')
    expect(JSON.parse(String(synthesis[1]?.body))).toEqual({
      text: 'Good morning!', voice: generate.voice, pitch: 0, rate: -20, edge: {},
    })
    expect(upload[1]?.headers).toMatchObject({
      'X-Kids-Url': device.baseUrl + '/api/device' + speech, 'X-Kids-Issue': 'issue',
      'X-Kids-Token': device.token, 'X-Kids-Lease': 'claim',
    })
    controller.abort()
    await result
    expect(calls.at(-1)).toBe('pause')
    finish(new Response(null, { status: 204 }))
  })

  it('合成完成前离开记忆页，仍上传但不再播放', async () => {
    vi.mocked(request).mockResolvedValue(generate)
    fetch.mockResolvedValueOnce(mp3()).mockResolvedValueOnce(new Response(null, { status: 204 }))
    const controller = new AbortController()
    const result = read(controller.signal)
    controller.abort()
    await result
    expect(fetch).toHaveBeenCalledTimes(2)
    expect(calls).toEqual([])
  })

  it('合成失败释放租约，系统语音不可用时只播放临时音频', async () => {
    vi.mocked(request).mockResolvedValueOnce(generate)
    fetch.mockResolvedValueOnce(new Response(null, { status: 503 }))
    const result = read()
    await vi.waitFor(() => expect(calls).toEqual(['play']))
    done()
    await result
    expect(request).toHaveBeenCalledWith(device, speech + '/fail', { issue_id: 'issue', lease: 'claim' })
    expect(binary).toHaveBeenCalledWith(device, speech + '?issue_id=issue')
    expect(fetch).toHaveBeenCalledTimes(1)
  })
})
