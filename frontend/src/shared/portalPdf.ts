// Loaded only on demand. All document content, including the fonts and QR, stays in the browser.
import pdfMake from 'pdfmake/build/pdfmake'
import type { Content, ContentStack, ContentText, TDocumentDefinitions } from 'pdfmake/interfaces'
import regular from 'pdfmake/build/fonts/Roboto/Roboto-Regular.ttf?inline'
import medium from 'pdfmake/build/fonts/Roboto/Roboto-Medium.ttf?inline'
import { amountLabel, shiftDate } from './api/membership'
import { calendarDate } from './api/people'
import { durations } from './api/permits'
import { cardStatusLabels, portalTime } from './api/portal'
import type { MembershipCardData, OwnPermit } from './api/portal'
import { permitQrSvg } from './permitQr'

pdfMake.setUrlAccessPolicy(() => false)
pdfMake.addVirtualFileSystem({
  'Roboto-Regular.ttf': regular.split(',')[1],
  'Roboto-Medium.ttf': medium.split(',')[1],
})

const green = '#174b3c'
const ink = '#143c33'
const muted = '#466159'
const wash = '#edf4ef'

// Decorative landscape, without any variable data or external resources.
const landscape = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 144 46">
  <circle cx="106" cy="14" r="9" fill="#f5bf82"/>
  <path fill="#578779" d="M0 45L46 19 56 22 75 9 105 24 144 8V46H0Z"/>
  <path fill="#307061" d="M15 46L50 29 75 31 103 20 117 23 144 16V46Z"/>
  <path fill="#103c33" d="M0 40Q41 27 69 33T144 26V46H0Z"/>
  <path fill="#a3c9b4" d="M86 35Q58 37 71 40Q94 43 98 46H74Q74 44 62 41T86 35"/>
  <path fill="#103c33" d="M124 9L116 27H120L113 37H135L129 27H132Z M137 4L130 22H133L127 34H144L140 22H143Z"/>
</svg>`

function text(value: string, size: number, bold = false, color = ink): ContentText {
  // Allow even a single very long name or reference to wrap within its column.
  return { text: value, fontSize: size, bold, color, wordBreak: /\S{22}/u.test(value) ? 'break-all' : 'normal' }
}

function field(label: string, value: string, size: number, color = ink): ContentStack {
  return { stack: [
    { ...text(label.toUpperCase(), Math.min(10, size * 0.72), true, muted), characterSpacing: 0.6 },
    { ...text(value, size, true, color), marginTop: 3 },
  ] }
}

function band(fillColor: string, stack: Content[], padding: number): Content {
  return {
    table: { widths: ['*'], body: [[{ stack, fillColor, margin: padding }]] },
    layout: { hLineWidth: () => 0, vLineWidth: () => 0, paddingTop: () => 0, paddingBottom: () => 0,
      paddingLeft: () => 0, paddingRight: () => 0 },
  }
}

async function save(definition: TDocumentDefinitions, filename: string, signal: AbortSignal) {
  if (signal.aborted) return
  const blob = await pdfMake.createPdf(definition).getBlob()
  if (signal.aborted) return
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  // Mobile browsers can start consuming the URL after the click handler returns.
  window.setTimeout(() => URL.revokeObjectURL(url), 60_000)
}

export function downloadPermit(own: OwnPermit, checkedAt: string, signal: AbortSignal) {
  const { permit, issuer, terms } = own
  const title = 'Dozvola za sportski ribolov'
  return save({
    info: { title, author: 'Ribolov' },
    pageSize: 'A4',
    pageMargins: [38, 36, 38, 72],
    defaultStyle: { lineHeight: 1.14 },
    content: [
      band(green, [
        { ...text(title, 24, true, '#ffffff'), marginBottom: 6 },
        text(issuer, 14, true, '#ffdaab'),
      ], 19),
      {
        margin: [0, 22, 0, 18], columnGap: 20, columns: [
          { width: '*', stack: [
            field('Broj dozvole', permit.number, 23, green),
            { ...field('Nosilac', permit.holder, 18), marginTop: 13 },
            { ...field('Dozvola', permit.product.name, 14), marginTop: 13 },
            { ...text(durations[permit.product.duration], 11, false, muted), marginTop: 2 },
          ] },
          { width: 156, stack: [{ svg: permitQrSvg(permit.number), width: 156, height: 156 }] },
        ],
      },
      band(wash, [{ columns: [
        field('Važi od', portalTime(permit.startsAt), 15),
        field('Važi do', portalTime(permit.endsAt), 15),
      ], columnGap: 16 }], 15),
      { ...field('Područja', permit.product.areas.map(area => area.name).join(', '), 14), marginTop: 19 },
      { columns: [
        field('Iznos', amountLabel(permit.amount), 14),
        field('Izdata', portalTime(permit.issuedAt), 14),
      ], margin: [0, 18, 0, 20], columnGap: 16 },
      ...(terms ? [
        { ...text('USLOVI KORIŠTENJA', 10, true, muted), characterSpacing: 0.6, marginBottom: 5 },
        { ...text(terms, 12), marginBottom: 17 },
      ] : []),
      band(wash, [
        text('Dozvola važi samo uz lični dokument nosioca.', 12, true),
        { ...text('QR kod sadrži samo broj dozvole. Ribočuvar u sistemu provjerava važenje, opoziv i zabrane ribolova. Sačuvana kopija ne prikazuje naknadne promjene.', 11, false, muted), marginTop: 5 },
      ], 14),
    ],
    footer: (page, pages) => ({
      margin: [38, 14, 38, 0], columns: [
        text('Preuzeto ' + portalTime(checkedAt) + ' · Sva vremena su za Sarajevo.', 9, false, muted),
        { ...text(permit.number + '   /   ' + page + ' od ' + pages, 9, true), width: 'auto' },
      ],
    }),
  }, 'dozvola-' + permit.number + '.pdf', signal)
}

export function downloadMembershipCard(card: MembershipCardData, signal: AbortSignal) {
  const title = 'Članska kartica'
  const period = calendarDate(card.startDate) + ' - ' + calendarDate(shiftDate(card.endDate, -1))
  const statusColor = card.status === 'ACTIVE' ? '#116345' : card.status === 'UPCOMING' ? '#235377' : '#8a381d'
  return save({
    info: { title, author: 'Ribolov' },
    // Wallet width, with room for additional lines for long holder and association names.
    pageSize: { width: 85.6 * 72 / 25.4, height: 'auto' },
    pageMargins: 0,
    content: [
      band(green, [
        { columns: [
          { ...text(title.toUpperCase(), 9, true, '#ffdaab'), characterSpacing: 0.8, marginTop: 4 },
          { width: 82, svg: landscape, height: 26 },
        ] },
        { ...text(card.organizationName, 12, true, '#ffffff'), marginTop: 3 },
      ], 11),
      { margin: [11, 9, 11, 10], stack: [
        text(card.holder, 15, true),
        { ...text(card.category, 10, false, muted), marginTop: 2 },
        { canvas: [{ type: 'line', x1: 0, y1: 0, x2: 220, y2: 0, lineWidth: 0.6, lineColor: '#cddcd2' }], margin: [0, 7, 0, 7] },
        { columns: [
          field('Članski broj', card.memberNumber, 12),
          field('Status članstva', cardStatusLabels[card.status], 10.5, statusColor),
        ], columnGap: 6 },
        { ...field('Period članstva', period, 10.5), marginTop: 7 },
      ] },
      band(wash, [
        text('Za ribolov je potrebna zasebna dozvola.', 9.5, true),
        { ...text('Stanje na ' + portalTime(card.generatedAt) + ' (Sarajevo)', 8.5, false, muted), marginTop: 3 },
      ], 11),
    ],
  }, 'clanska-kartica-' + card.memberNumber + '-' + card.startDate.slice(0, 4) + '.pdf', signal)
}
