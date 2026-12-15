import { useCallback, useLayoutEffect, useState, useSyncExternalStore } from 'react'
import { createPortal } from 'react-dom'
import { registerBackHandler } from '../../renderer/router'
import { request, uuid } from './api'
import type { KidsController } from './controller'
import { Parent } from './Parent'
import { Quiz } from './Quiz'

export function KidsLayer({ kids }: { kids: KidsController }) {
  const { config, parent, eventId, failure } = useSyncExternalStore(kids.subscribe, kids.snapshot)
  const [unlock, setUnlock] = useState<{ event: string; taskId?: string }>()
  const visible = parent || !!eventId || failure
  const verifying = !!eventId && unlock?.event === eventId
  const close = useCallback(() => {
    setUnlock(undefined)
    kids.close()
  }, [kids])
  const complete = useCallback(async () => {
    if (eventId) await kids.complete(eventId)
    setUnlock(undefined)
  }, [eventId, kids])
  const override = useCallback(async () => {
    if (!config.device || !eventId) return
    if (unlock?.taskId) {
      await request(config.device, '/tasks/' + encodeURIComponent(unlock.taskId) + '/override', { request_id: uuid() })
    }
    await complete()
  }, [config, unlock, eventId, complete])
  useLayoutEffect(() => {
    if (!visible) return
    const root = document.getElementById('root')!
    root.setAttribute('inert', '')
    root.setAttribute('aria-hidden', 'true')
    const unregister = registerBackHandler(() => {
      if (parent || verifying) close()
      return true
    })
    return () => {
      root.removeAttribute('inert')
      root.removeAttribute('aria-hidden')
      unregister()
    }
  }, [visible, parent, verifying, close])

  if (!visible) return null
  return createPortal(<div role="dialog" aria-modal="true" aria-label={eventId ? '儿童答题' : '家长设置'}
    style={{
      position: 'fixed',
      // 弹层挂在 body 下，无法继承移动端应用容器的安全区。
      inset: 'var(--android-sat, 0px) var(--android-sar, 0px) var(--android-sab, 0px) var(--android-sal, 0px)',
      zIndex: 2147483647, background: 'var(--c-bg)', overflow: 'hidden',
    }}>
    {failure ? <section className="mobile-boot" role="alert">
      <p>无法保存观看进度，请检查设备剩余空间后重试。</p>
      <button onClick={kids.retry}>重试保存</button>
    </section> : <>
      {eventId && config.device && kids.ready() && <div style={{ height: '100%' }} hidden={verifying}>
        <Quiz key={eventId} hidden={verifying} config={config.device} eventId={eventId} onPassed={complete}
          onParent={taskId => setUnlock({ event: eventId, taskId })} />
      </div>}
      {(verifying || (parent && !eventId)) && <Parent key={eventId ?? 'settings'} config={config}
        onSave={kids.save} onClose={close} onOverride={verifying ? override : undefined} />}
    </>}
  </div>, document.body)
}
