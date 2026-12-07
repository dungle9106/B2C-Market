import React, { useEffect, useRef, useState } from 'react'
import { ActivityIndicator, Image, Modal, PanResponder, Pressable, Text, View } from 'react-native'
import { get, post, errorText } from '../api'
import { C } from '../ui'

// Slider puzzle before sign-up (same server check as the web): drag the knob until the piece fills the hole.
// The knob's x on the track is the piece's x on the picture, both in picture pixels (shown 1:1 in dp).
const KNOB = 44

export default function SliderCaptcha({ visible, onSolved, onCancel }) {
  const [c, setC] = useState(null)
  const [x, setX] = useState(0)
  const [state, setState] = useState('')   // '' | ok | ko
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const drag = useRef({ at: 0, trail: [], x: 0, busy: false, c: null })
  const solved = useRef(onSolved)   // the pan handlers are made once: always call the latest callback
  solved.current = onSolved

  async function load() {
    setC(null); setError(''); setState(''); setX(0)
    drag.current.x = 0
    try {
      const data = await get('/auth/captcha')
      if (!data.enabled) return solved.current(null)
      drag.current.c = data
      setC(data)
    } catch (e) {
      setError(errorText(e))
    }
  }

  useEffect(() => { if (visible) load() }, [visible])

  async function release() {
    const d = drag.current
    if (d.x < 3) { d.x = 0; setX(0); return }
    d.busy = true
    try {
      const r = await post('/auth/captcha/verify', { id: d.c.id, x: d.x, durationMs: Date.now() - d.at, trail: d.trail.slice(-60) })
      if (r.ok) { setState('ok'); setTimeout(() => solved.current(r.token), 500) }
      else { setState('ko'); setMessage(r.message); setTimeout(load, 900) }   // one try per picture
    } catch (e) {
      setState('ko'); setMessage(errorText(e)); setTimeout(load, 1200)
    } finally {
      d.busy = false
    }
  }

  const pan = useRef(PanResponder.create({
    onStartShouldSetPanResponder: () => !!drag.current.c && !drag.current.busy,
    onPanResponderGrant: () => { drag.current.at = Date.now(); drag.current.trail = [0] },
    onPanResponderMove: (_, g) => {
      const cc = drag.current.c
      const nx = Math.max(0, Math.min(cc.width - cc.pieceSize, g.dx))
      drag.current.x = nx
      drag.current.trail.push(Math.round(nx))
      setX(nx)
    },
    onPanResponderRelease: release,
    onPanResponderTerminate: release,
  })).current

  const knobColor = state === 'ok' ? '#1e8c4b' : state === 'ko' ? '#c82828' : C.primary
  return (
    <Modal visible={visible} transparent animationType="fade" onRequestClose={onCancel}>
      <View style={{ flex: 1, backgroundColor: 'rgba(0,0,0,0.45)', alignItems: 'center', justifyContent: 'center', padding: 16 }}>
        <View style={{ backgroundColor: 'white', borderRadius: 8, padding: 16 }}>
          <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
            <Text style={{ fontSize: 16, fontWeight: '600' }}>Xác nhận để tiếp tục</Text>
            <Pressable onPress={onCancel} hitSlop={10}><Text style={{ fontSize: 20, color: C.muted }}>✕</Text></Pressable>
          </View>
          {!c ? (
            <View style={{ width: 310, height: 160, alignItems: 'center', justifyContent: 'center' }}>
              {error ? <Text style={{ color: C.danger }}>{error}</Text> : <ActivityIndicator color={C.primary} />}
            </View>
          ) : (
            <>
              <View style={{ width: c.width, height: c.height, borderRadius: 4, overflow: 'hidden' }}>
                <Image source={{ uri: c.image }} style={{ width: c.width, height: c.height }} />
                <Image source={{ uri: c.piece }} style={{ position: 'absolute', top: c.pieceY, left: x, width: c.pieceSize, height: c.pieceSize }} />
                {state ? (
                  <Text style={{ position: 'absolute', left: 0, right: 0, bottom: 0, padding: 6, textAlign: 'center', color: 'white',
                    backgroundColor: state === 'ok' ? 'rgba(30,140,75,0.85)' : 'rgba(200,40,40,0.85)' }}>
                    {state === 'ok' ? '✓ Xác minh thành công' : message}
                  </Text>
                ) : null}
              </View>
              <View style={{ width: c.width, height: KNOB, marginTop: 12, backgroundColor: '#f2f3f5', borderRadius: 4, borderWidth: 1, borderColor: '#e3e5e8', justifyContent: 'center' }}>
                <View style={{ position: 'absolute', left: 0, top: 0, bottom: 0, width: x + KNOB / 2, backgroundColor: state === 'ok' ? '#d4f2df' : state === 'ko' ? '#fbdcdc' : '#ffe3dc', borderRadius: 4 }} />
                {x === 0 ? <Text style={{ textAlign: 'center', paddingLeft: KNOB, color: '#555' }}>Kéo qua để hoàn thiện bức hình</Text> : null}
                <View {...pan.panHandlers} style={{ position: 'absolute', left: x, top: -1, width: KNOB, height: KNOB, borderRadius: 4, backgroundColor: knobColor, alignItems: 'center', justifyContent: 'center' }}>
                  <Text style={{ color: 'white', fontSize: 20 }}>{state === 'ok' ? '✓' : state === 'ko' ? '✕' : '→'}</Text>
                </View>
              </View>
              <Pressable onPress={load} style={{ marginTop: 10 }}><Text style={{ color: '#2673dd' }}>↻ Đổi hình khác</Text></Pressable>
            </>
          )}
        </View>
      </View>
    </Modal>
  )
}
