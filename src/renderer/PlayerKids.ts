import type { PandaBridge } from '../shared/api'

type Kids = Pick<NonNullable<PandaBridge['kids']>, 'enabled' | 'blocked' | 'subscribe' | 'watching'>

/** 后台可能挂起 WebView 定时器，因此开启儿童模式时也要暂停投屏。 */
export function playbackBlocked(kids: Kids | undefined = window.panda.kids) {
  return Boolean(kids && (kids.blocked() || (kids.enabled() && document.hidden)))
}

/** 本地播放和 AirPlay 共用 video。DLNA 的计时由接收端状态接管。 */
export function bindKidsPlayback(kids: Kids, video: HTMLVideoElement, casting: () => boolean,
  onBlock: (blocked: boolean) => void) {
  let blocked = false
  let watching = false
  const report = (value: boolean) => {
    if (watching === value) return
    watching = value
    if (!casting()) kids.watching(value)
  }
  const stop = () => report(false)
  const preventPlay = () => {
    if (blocked || casting()) video.pause()
  }
  const progress = () => {
    preventPlay()
    report(!blocked && !casting() && !video.paused && !video.ended && !video.seeking &&
      video.readyState >= video.HAVE_FUTURE_DATA)
  }
  const update = () => {
    const next = playbackBlocked(kids)
    if (blocked === next) return
    blocked = next
    if (blocked) {
      video.pause()
      stop()
    }
    onBlock(blocked)
  }
  const startEvents = ['playing', 'seeked', 'timeupdate']
  const stopEvents = ['pause', 'waiting', 'seeking', 'ended', 'emptied', 'error']
  const unsubscribe = kids.subscribe(update)
  document.addEventListener('visibilitychange', update)
  video.addEventListener('play', preventPlay)
  for (const event of startEvents) video.addEventListener(event, progress)
  for (const event of stopEvents) video.addEventListener(event, stop)
  update()
  return () => {
    unsubscribe()
    document.removeEventListener('visibilitychange', update)
    video.removeEventListener('play', preventPlay)
    for (const event of startEvents) video.removeEventListener(event, progress)
    for (const event of stopEvents) video.removeEventListener(event, stop)
    stop()
  }
}
