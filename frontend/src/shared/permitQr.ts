import { renderSVG } from 'uqr'

/**
 * The QR of a permit names the kind of document, the version of its format and the permit number: no personal data and
 * no web address (DOZ-13, OFF-01). The holder and the state come only from an authenticated check on the server. A signed
 * format for checks without a network replaces this one with the field application.
 */
const PREFIX = 'RIBOLOV:DOZ:1:'
const NUMBER = /^(\d{4})-?(\d{6})$/

export function permitQrSvg(number: string): string {
  return renderSVG(PREFIX + number, { ecc: 'M', border: 2 })
}

/** A permit number read from a scanned code or typed by hand, or why the text is not one. */
export type PermitReading = { number: string } | { problem: string }

export function readScannedCode(text: string): PermitReading {
  const value = text.trim()
  if (value.startsWith(PREFIX)) {
    const found = NUMBER.exec(value.slice(PREFIX.length))
    if (found) return { number: found[1] + '-' + found[2] }
  }
  if (value.startsWith('RIBOLOV:')) return { problem: 'Ovaj QR nije dozvola za ribolov ili je u formatu koji ova verzija ne čita. Unesite broj s dozvole.' }
  return { problem: 'Ovaj QR nije QR dozvole za ribolov. Skenirajte QR s dozvole ili unesite njen broj.' }
}

/** A typed number with or without the dash, as on the phone's numeric keyboard; the text of a QR is read as well. */
export function readTypedNumber(text: string): PermitReading {
  const value = text.trim()
  if (value.startsWith('RIBOLOV:')) return readScannedCode(value)
  const found = NUMBER.exec(value)
  return found ? { number: found[1] + '-' + found[2] } : { problem: 'Unesite broj dozvole u obliku GGGG-NNNNNN, na primjer 2026-000123.' }
}
