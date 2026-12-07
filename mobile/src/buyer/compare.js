// "So sánh sản phẩm": the products picked on product pages (up to MAX), kept on the device
import { useSyncExternalStore } from 'react'
import * as SecureStore from 'expo-secure-store'

export const MAX_COMPARE = 4
const KEY = 'compare_items'
let items = []
const listeners = new Set()
const emit = () => listeners.forEach(l => l())

SecureStore.getItemAsync(KEY).then(v => { if (v) { items = JSON.parse(v); emit() } }).catch(() => {})

function set(next) {
  items = next
  emit()
  SecureStore.setItemAsync(KEY, JSON.stringify(items)).catch(() => {})
}

export const compareStore = {
  has: (id) => items.some(i => i.id === id),
  /** false when the list is already full */
  add(p) {
    if (compareStore.has(p.id)) return true
    if (items.length >= MAX_COMPARE) return false
    set([...items, { id: p.id, name: p.name, thumbnailUrl: p.thumbnailUrl }])
    return true
  },
  remove: (id) => set(items.filter(i => i.id !== id)),
  clear: () => set([])
}

export function useCompare() {
  return useSyncExternalStore(cb => { listeners.add(cb); return () => listeners.delete(cb) }, () => items)
}
