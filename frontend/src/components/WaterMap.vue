<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import type { Water } from '../shared/api/waters'
import { map, tileLayer, marker, divIcon, latLngBounds } from 'leaflet'
import 'leaflet/dist/leaflet.css'

const props = defineProps<{ waters: Water[] }>()
const emit = defineEmits<{ select: [water: Water] }>()
const host = ref<HTMLElement>()
const failed = ref(false)
let view: ReturnType<typeof map> | undefined
let observer: ResizeObserver | undefined

onMounted(() => {
  if (!host.value) return
  const canvas = view = map(host.value, { scrollWheelZoom: false, maxZoom: 19, minZoom: 2 })
  canvas.attributionControl.setPrefix(false)
  const tiles = tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    attribution: '© <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a>',
    maxZoom: 19,
  })
  tiles.on('tileerror', () => { failed.value = true })
  tiles.on('tileload', () => { failed.value = false })
  tiles.addTo(canvas)
  const bounds = latLngBounds([])
  props.waters.forEach((water, index) => {
    if (water.latitude == null || water.longitude == null) return
    const pair: [number, number] = [water.latitude, water.longitude]
    bounds.extend(pair)
    const icon = divIcon({ className: 'water-pin', html: '<span><b>' + (index + 1) + '</b></span>', iconSize: [34, 34], iconAnchor: [17, 34] })
    const pin = marker(pair, { title: water.title, icon }).addTo(canvas)
    const label = document.createElement('span')
    label.textContent = water.title
    pin.bindTooltip(label, { direction: 'top', offset: [0, -34] })
    pin.getElement()?.setAttribute('aria-label', water.title)
    pin.on('click', () => emit('select', water))
  })
  const fit = () => {
    canvas.invalidateSize({ animate: false })
    if (host.value?.offsetWidth && bounds.isValid()) canvas.fitBounds(bounds, { padding: [38, 48], maxZoom: 13, animate: false })
  }
  fit()
  observer = new ResizeObserver(fit)
  observer.observe(host.value)
})
onBeforeUnmount(() => { observer?.disconnect(); view?.remove() })
</script>

<template>
  <div class="water-map">
    <div ref="host" class="water-canvas" role="region" aria-label="Karta pristupnih tačaka"></div>
    <p v-if="failed" role="status">Podloga karte se nije učitala. Lokacije su dostupne u tekstualnom pregledu.</p>
    <p v-else>Oznake prikazuju tačke pristupa. Granice ribolovnih područja nisu ucrtane.</p>
  </div>
</template>

<style scoped>
.water-map{min-width:0;position:relative;isolation:isolate}
.water-canvas{height:clamp(335px,51vh,600px);border-radius:18px;background:#dce8df;outline:1px solid #c6d7cc}
.water-map p{margin:10px 4px;font-size:13px;line-height:1.5;color:#51695f}
.water-map :deep(.water-pin span){display:grid;place-items:center;width:34px;height:34px;border:3px solid white;border-radius:50% 50% 50% 0;transform:rotate(-45deg);color:transparent;background:#175440;box-shadow:0 2px 7px #0f2f2855}
.water-map :deep(.water-pin){display:grid;place-items:center;font:700 14px system-ui;color:white}
.water-map :deep(.water-pin:hover span),.water-map :deep(.water-pin:focus span){background:#a84922}
.water-map :deep(.water-pin b){transform:rotate(45deg);color:white}
@media(max-width:720px){.water-canvas{height:285px}}
</style>
