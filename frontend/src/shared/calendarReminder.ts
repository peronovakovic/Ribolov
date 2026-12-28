import { kinds, eventPeriod } from './api/calendar'
import type { Entry } from './api/calendar'

function compact(instant: number) {
  return new Date(instant).toISOString().replace(/[-:]/g, '').replace(/\.\d+Z$/, 'Z')
}

function escapeText(text: string) {
  return text.replace(/\\/g, '\\\\').replace(/\r\n?|\n/g, '\\n').replace(/[,;]/g, '\\$&').replace(/[\x00-\x1f\x7f]/g, '')
}

// Fold at 75 octets, including the continuation space. Never split a UTF-8 character.
function fold(line: string) {
  const encoder = new TextEncoder()
  let result = '', size = 0
  for (const letter of line) {
    const bytes = encoder.encode(letter).length
    if (size + bytes > 75) { result += '\r\n '; size = 1 }
    result += letter
    size += bytes
  }
  return result
}

const sarajevoHour = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', hourCycle: 'h23', timeZone: 'Europe/Sarajevo' })
function morning(day: string, advance: number) {
  const nine = Date.parse(day + 'T09:00:00Z') - advance * 86400000
  return nine - (Number(sarajevoHour.format(nine)) - 9) * 3600000
}

export function reminders(entry: Entry, now: number) {
  const options = [1, 3, 7].map(days => ({
    at: morning(entry.firstDay, days),
    label: days === 1 ? 'Dan ranije u 09:00' : days + ' dana ranije u 09:00',
  }))
  if (entry.startsAt) options.push({ at: Date.parse(entry.startsAt) - 3600000, label: 'Sat prije početka' })
  if (entry.lastDay && entry.firstDay !== entry.lastDay && entry.until && morning(entry.lastDay, 0) < Date.parse(entry.until))
    options.push({ at: morning(entry.lastDay, 0), label: 'Posljednji dan u 09:00' })
  return options.filter(option => option.at > now)
}

export function downloadReminder(entry: Entry, at: number) {
  const title = escapeText(entry.kind === 'BAN' ? entry.title : kinds[entry.kind] + ' · ' + entry.title)
  const description = [entry.association, eventPeriod(entry), entry.details, 'Provjerite važeće zabrane i promjene na portalu.'].filter(Boolean).join('\n')
  const lines = [
    'BEGIN:VCALENDAR', 'VERSION:2.0', 'PRODID:-//Ribolov//Ribolovacki kalendar//BS', 'BEGIN:VEVENT',
    'UID:' + entry.id + '@ribolov', 'DTSTAMP:' + compact(Date.now()), 'SUMMARY:' + title,
    'LOCATION:' + escapeText(entry.area), 'DESCRIPTION:' + escapeText(description),
  ]
  if (entry.startsAt) {
    lines.push('DTSTART:' + compact(Date.parse(entry.startsAt)))
    if (entry.kind === 'BAN' && entry.until) lines.push('DTEND:' + compact(Date.parse(entry.until)))
  } else {
    lines.push('DTSTART;VALUE=DATE:' + entry.firstDay.replaceAll('-', ''))
    if (entry.lastDay) lines.push('DTEND;VALUE=DATE:' + compact(Date.parse(entry.lastDay) + 86400000).slice(0, 8))
  }
  lines.push('TRANSP:TRANSPARENT', 'BEGIN:VALARM', 'ACTION:DISPLAY', 'TRIGGER;VALUE=DATE-TIME:' + compact(at),
    'DESCRIPTION:' + title, 'END:VALARM', 'END:VEVENT', 'END:VCALENDAR')
  const file = new Blob([lines.map(fold).join('\r\n') + '\r\n'], { type: 'text/calendar;charset=utf-8' })
  const link = document.createElement('a')
  link.download = 'ribolov-' + entry.firstDay + '.ics'
  link.href = URL.createObjectURL(file)
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 30000)
}
