import { deadline } from '../../shared/request-deadline'
import { MemoryCache } from '../memory-cache'
import { getNativeConfigSync } from '../native-bridge'
import { binary, deviceUrl, request, type Device } from './api'

type Claim = { key: string } & (
  | { status: 'ready' | 'waiting' | 'failed' }
  | { status: 'generate'; lease: string; voice: string; rate: number; pitch: number; edge: Record<string, string> }
)

const cache = new MemoryCache<Blob>(64, 16 * 1024 * 1024)
const maxAsset = 8 * 1024 * 1024

async function native(action: 'synthesize' | 'upload', body: Blob | string, headers: Record<string, string> = {}) {
  const { token, origin } = getNativeConfigSync()
  if (!token) throw new Error('当前环境不支持语音合成')
  const timeout = deadline(undefined, action === 'synthesize' ? 30_000 : 20_000)
  try {
    const response = await fetch(`${origin}/__panda/kids/${action}`, {
      method: 'POST', signal: timeout.signal, redirect: 'error', body,
      headers: { 'X-Panda-Token': token, 'Content-Type': typeof body === 'string' ? 'application/json' : 'audio/mpeg', ...headers },
    })
    if (response.status !== (action === 'synthesize' ? 200 : 204)) throw new Error('语音请求失败')
    return await response.blob()
  } finally { timeout.dispose() }
}

function play(audio: Blob, signal: AbortSignal): Promise<void> {
  if (signal.aborted) return Promise.resolve()
  return new Promise((resolve, reject) => {
    const player = new Audio()
    const url = URL.createObjectURL(audio)
    const timeout = setTimeout(fail, 10_000)
    let closed = false
    function finish() {
      if (closed) return
      closed = true
      signal.removeEventListener('abort', stop)
      clearTimeout(timeout)
      player.onended = player.onerror = null
      player.pause()
      player.removeAttribute('src')
      URL.revokeObjectURL(url)
    }
    function stop() { finish(); resolve() }
    function fail() { finish(); reject(new Error('朗读音频播放失败')) }
    signal.addEventListener('abort', stop, { once: true })
    player.onended = stop
    player.onerror = fail
    player.src = url
    void player.play().then(() => clearTimeout(timeout), fail)
  })
}

async function readAsset(device: Device, path: string, issue: string, text: string, signal: AbortSignal) {
  const claim = () => request<Claim>(device, path + '/claim', { issue_id: issue })
  let result = await claim()
  for (const ms of [600, 1200, 2400, 4000]) {
    if (result.status !== 'waiting' || signal.aborted) break
    await new Promise(resolve => setTimeout(resolve, ms))
    if (signal.aborted) return
    result = await claim()
  }
  const { key } = result
  if (!/^[0-9a-f]{64}$/.test(key)) throw new Error('朗读素材编号无效')
  const id = device.baseUrl + '/' + key
  if (result.status === 'ready') {
    if (signal.aborted) return
    let audio = cache.get(id)
    if (!audio) {
      audio = await download(device, path, issue, key)
      cache.set(id, audio, audio.size)
    }
    try { await play(audio, signal) }
    catch (error) { cache.delete(id); throw error }
    return
  }
  if (result.status !== 'generate') throw new Error('朗读素材尚未就绪')
  const { lease, voice, rate, pitch, edge } = result
  const release = () => request(device, path + '/fail', { issue_id: issue, lease })
    .catch(() => console.warn('未能释放语音合成任务，将等待租约到期'))
  let audio: Blob
  try {
    audio = await native('synthesize', JSON.stringify({ text, voice, rate, pitch, edge }))
    if (!audio.size || audio.size > maxAsset || !audio.type.startsWith('audio/mpeg')) throw new Error('合成音频无效')
  } catch (error) {
    void release()
    throw error
  }
  // 切题只停止播放，已经领取的合成和上传独立完成。服务端接受后才缓存。
  const playback = play(audio, signal)
  void native('upload', audio, {
    'X-Kids-Url': deviceUrl(device, path), 'X-Kids-Token': device.token,
    'X-Kids-Issue': issue, 'X-Kids-Lease': lease,
  }).then(() => cache.set(id, audio, audio.size), () => {
    console.warn('朗读素材上传失败')
    return release()
  })
  await playback
}

async function download(device: Device, path: string, issue: string, key?: string) {
  const bytes = await binary(device, path + '?issue_id=' + encodeURIComponent(issue) + (key ? '&key=' + key : ''))
  if (!bytes.length || bytes.length > (key ? maxAsset : 12 * 1024 * 1024)) throw new Error('朗读音频大小无效')
  return new Blob([bytes.slice()], { type: 'audio/mpeg' })
}

function systemSpeech(text: string, signal: AbortSignal): Promise<boolean> {
  const synth = window.speechSynthesis
  if (!synth || signal.aborted) return Promise.resolve(false)
  const lang = /[\u3400-\u9fff]/.test(text) ? 'zh-CN' : 'en-US'
  const voice = synth.getVoices().find(v => v.localService && v.lang.replace('_', '-') === lang)
  if (!voice) return Promise.resolve(false)
  return new Promise(resolve => {
    const utterance = new SpeechSynthesisUtterance(text)
    const timeout = setTimeout(failed, 5000)
    function finish(ok: boolean) {
      clearTimeout(timeout)
      signal.removeEventListener('abort', failed)
      utterance.onerror = utterance.onend = null
      if (!ok) synth.cancel()
      resolve(ok)
    }
    function failed() { finish(false) }
    utterance.lang = lang
    utterance.voice = voice
    utterance.rate = 0.8
    utterance.onstart = () => clearTimeout(timeout)
    utterance.onend = () => finish(true)
    utterance.onerror = failed
    signal.addEventListener('abort', failed, { once: true })
    try { synth.speak(utterance) }
    catch { failed() }
  })
}

export async function speak(device: Device, taskId: string, issueId: string, stem: string, signal: AbortSignal) {
  const path = '/tasks/' + encodeURIComponent(taskId) + '/speech'
  if (signal.aborted) return
  try {
    await readAsset(device, path, issueId, stem, signal)
    return
  } catch {
    if (signal.aborted) return
    console.warn('朗读素材不可用，尝试本机语音')
  }
  if (await systemSpeech(stem, signal) || signal.aborted) return
  try {
    await play(await download(device, path, issueId), signal)
  } catch {
    if (!signal.aborted) throw new Error('暂时无法朗读，请点重读重试或直接答题')
  }
}
