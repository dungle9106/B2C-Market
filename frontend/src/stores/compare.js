import { defineStore } from 'pinia'

// "So sánh sản phẩm": up to MAX products picked on product pages, kept in the browser
const KEY = 'compare_items'
export const MAX_COMPARE = 4

function load() {
  try { return JSON.parse(localStorage.getItem(KEY)) || [] } catch { return [] }
}

export const useCompareStore = defineStore('compare', {
  state: () => ({ items: load() }),   // [{ id, name, thumbnailUrl }]
  getters: {
    ids: (s) => s.items.map(i => i.id),
    has: (s) => (id) => s.items.some(i => i.id === id)
  },
  actions: {
    save() { localStorage.setItem(KEY, JSON.stringify(this.items)) },
    /** false when the list is already full */
    add(p) {
      if (this.has(p.id)) return true
      if (this.items.length >= MAX_COMPARE) return false
      this.items.push({ id: p.id, name: p.name, thumbnailUrl: p.thumbnailUrl })
      this.save()
      return true
    },
    remove(id) {
      this.items = this.items.filter(i => i.id !== id)
      this.save()
    },
    clear() {
      this.items = []
      this.save()
    }
  }
})
