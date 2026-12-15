/** A running scan; `stop` releases the camera. */
export interface QrScan { stop(): void }

interface DetectedCode { rawValue: string }
interface CodeDetector { detect(source: HTMLVideoElement): Promise<DetectedCode[]> }
interface CodeDetectorClass { new (options: { formats: string[] }): CodeDetector; getSupportedFormats(): Promise<string[]> }
type Decode = (data: Uint8ClampedArray, width: number, height: number, options?: { inversionAttempts?: 'dontInvert' }) => { data: string } | null

/** The browser gives the camera only to a page served securely; otherwise the number is typed. */
export function cameraAvailable(): boolean {
  return window.isSecureContext && typeof navigator.mediaDevices?.getUserMedia === 'function'
}

/**
 * Shows the rear camera in `video` and calls `found` once, with the text of the first QR code read, after the camera
 * has been released. The browser's own detector reads where it exists, as in Chrome on Android; elsewhere the page
 * decodes the frames itself.
 */
export async function scanQr(video: HTMLVideoElement, found: (text: string) => void): Promise<QrScan> {
  const stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' } }, audio: false })
  let stopped = false
  let timer = 0
  const stop = () => {
    stopped = true
    window.clearTimeout(timer)
    stream.getTracks().forEach(track => track.stop())
    video.srcObject = null
  }
  try {
    video.muted = true
    video.setAttribute('playsinline', '')
    video.srcObject = stream
    await video.play()
    const read = await reader(video)
    const tick = async () => {
      if (stopped) return
      const text = await read().catch(() => null)
      if (stopped) return
      if (text) { stop(); found(text); return }
      timer = window.setTimeout(() => { void tick() }, 150)
    }
    void tick()
  } catch (cause) {
    stop()
    throw cause
  }
  return { stop }
}

async function reader(video: HTMLVideoElement): Promise<() => Promise<string | null>> {
  const Detector = (window as unknown as { BarcodeDetector?: CodeDetectorClass }).BarcodeDetector
  if (Detector) {
    try {
      if ((await Detector.getSupportedFormats()).includes('qr_code')) {
        const detector = new Detector({ formats: ['qr_code'] })
        return async () => (await detector.detect(video))[0]?.rawValue || null
      }
    } catch { /* the page decodes the frames itself */ }
  }
  // Loaded only where it is needed; the package is CommonJS with its function as the default export.
  const loaded: unknown = (await import('jsqr')).default
  const decode = (typeof loaded === 'function' ? loaded : (loaded as { default: unknown }).default) as Decode
  const canvas = document.createElement('canvas')
  const context = canvas.getContext('2d', { willReadFrequently: true })
  if (!context) throw new Error('Canvas is not available')
  return async () => {
    const width = video.videoWidth
    const height = video.videoHeight
    if (!width || !height) return null
    // A frame of at most 720 pixels holds a permit's QR and keeps decoding fast on a phone.
    const scale = Math.min(1, 720 / Math.max(width, height))
    canvas.width = Math.round(width * scale)
    canvas.height = Math.round(height * scale)
    context.drawImage(video, 0, 0, canvas.width, canvas.height)
    const image = context.getImageData(0, 0, canvas.width, canvas.height)
    return decode(image.data, image.width, image.height, { inversionAttempts: 'dontInvert' })?.data || null
  }
}

export function cameraProblem(cause: unknown): string {
  const name = cause instanceof DOMException ? cause.name : ''
  if (name === 'NotAllowedError' || name === 'SecurityError')
    return 'Pristup kameri nije dozvoljen. Dozvolite kameru za ovu stranicu u postavkama preglednika ili unesite broj dozvole.'
  if (name === 'NotFoundError' || name === 'OverconstrainedError') return 'Kamera nije pronađena. Unesite broj dozvole.'
  if (name === 'NotReadableError') return 'Kameru trenutno koristi druga aplikacija. Zatvorite je ili unesite broj dozvole.'
  return 'Kamera se nije pokrenula. Unesite broj dozvole.'
}
