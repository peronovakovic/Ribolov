import type { CatchItem } from './api/journal'
import { calendarDate } from './api/people'

// The card and default text use an explicit set of fields. Neither needs a journal ID, location or notes.
type Facts = Pick<CatchItem, 'species' | 'caughtOn' | 'weightKg' | 'lengthCm' | 'released'>
const format = new Intl.NumberFormat('sr-Latn-BA', { maximumFractionDigits: 3 })
export function catchFacts(item: Facts) {
  const measures = [
    item.weightKg != null ? format.format(item.weightKg) + ' kg' : '',
    item.lengthCm != null ? format.format(item.lengthCm) + ' cm' : '',
  ].filter(Boolean).join('  ·  ')
  return {
    species: item.species,
    date: calendarDate(item.caughtOn),
    measures,
    outcome: item.released ? 'Vraćena u vodu' : 'Zadržana',
  }
}

// Posts require an image. Render a local illustration when the angler prefers to keep every photo private.
export async function catchCard(facts: ReturnType<typeof catchFacts>): Promise<File> {
  const canvas = document.createElement('canvas')
  canvas.width = 1200
  canvas.height = 650
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error('Priprema kartice nije dostupna.')
  function shape(path: string, color: string) {
    ctx!.fillStyle = color
    ctx!.fill(new Path2D(path))
  }
  const sky = ctx.createLinearGradient(0, 0, 0, 480)
  sky.addColorStop(0, '#e1f0e7')
  sky.addColorStop(1, '#fdf1d7')
  ctx.fillStyle = sky
  ctx.fillRect(0, 0, 1200, 650)
  ctx.fillStyle = '#f7bd79'
  ctx.beginPath()
  ctx.arc(974, 207, 131, 0, 2 * Math.PI)
  ctx.fill()
  shape('M0 411L238 393L320 401L548 339L635 360L790 272L873 295L990 225L1031 231L1200 126V650H0Z', '#accabd')
  shape('M0 422L282 406L425 427L620 391L809 301L967 337L1110 239L1200 212V650H0Z', '#78ab98')
  shape('M0 460L410 440L734 392L902 363L1044 311L1200 242V650H0Z', '#387866')
  for (let i = 0; i < 22; i++) {
    ctx.save()
    ctx.translate(1200 - i * 16, 265 + 6 * i)
    const scale = (1.35 - i * .047) * (i % 3 === 0 ? 1.35 : .85)
    ctx.scale(scale, scale)
    shape('M0 -90L-19 -38L-10 -41L-25 -12L-14 -16L-31 14H31L14 -16L25 -12L10 -41L19 -38Z', '#245e4e')
    ctx.restore()
  }
  shape('M0 440Q455 482 1200 391V650H0Z', '#23604f')
  shape('M0 456Q587 488 1200 419V650H0Z', '#123e35')
  shape('M722 494L1084 473L851 495ZM746 546L1068 519L914 546ZM907 579L1150 560L1049 577Z', '#41836d')
  ctx.save()
  ctx.translate(923, 329)
  ctx.rotate(-.38)
  shape('M-88 0Q6 -98 136 0Q18 91 -88 9L-159 54Q-134 10 -157 -45Z', '#103f36')
  shape('M-83 7Q28 -14 128 4Q24 85 -83 7', '#b2d9ba')
  shape('M-34 -32L-38 -69L35 -46ZM-21 10L-32 42L11 15Z', '#226554')
  shape('M78 -26Q53 -2 82 27Q62 -4 78 -26', '#f3e4b4')
  ctx.fillStyle = '#fff2d7'
  ctx.beginPath()
  ctx.arc(98,-9,5,0,Math.PI*2)
  ctx.fill()
  ctx.restore()
  ctx.fillStyle = '#154437'
  ctx.font = 'bold 31px system-ui'
  ctx.fillText('RIBOLOV     /     ' + facts.date, 68, 95)
  ctx.font = 'bold 90px Georgia, serif'
  const name = facts.species
  if (ctx.measureText(name).width <= 655) ctx.fillText(name, 63, 246)
  else {
    ctx.font = 'bold 53px Georgia, serif'
    const lines: string[] = []
    let line = ''
    for (const character of name) {
      if (ctx.measureText(line + character).width > 630) { lines.push(line); line = '' }
      line += character
    }
    lines.push(line)
    const height = Math.min(61, 238 / lines.length)
    ctx.font = 'bold ' + Math.floor(height * .93) + 'px Georgia, serif'
    lines.forEach((text, i) => ctx.fillText(text.trim(), 65, 126 + height * (i + 1), 650))
  }
  ctx.fillStyle = '#fff6df'
  ctx.font = 'bold 51px system-ui'
  ctx.fillText(facts.measures || facts.outcome, 65, facts.measures ? 541 : 573, 680)
  if (facts.measures) {
    ctx.font = '32px system-ui'
    ctx.fillStyle = '#bddece'
    ctx.fillText(facts.outcome, 67, 600)
  }
  return new Promise((resolve, reject) => canvas.toBlob(blob => {
    if (blob) resolve(new File([blob], 'ulov.png', { type: 'image/png' }))
    else reject(new Error('Karticu nije moguće pripremiti.'))
  }, 'image/png'))
}
