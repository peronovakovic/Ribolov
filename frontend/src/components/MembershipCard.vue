<script setup lang="ts">
import { shiftDate } from '../shared/api/membership'
import { calendarDate } from '../shared/api/people'
import { portalTime } from '../shared/api/portal'
import type { CardStatus, MembershipCardData } from '../shared/api/portal'

defineProps<{ card: MembershipCardData }>()
const labels: Record<CardStatus, string> = {
  ACTIVE: 'Aktivno', INACTIVE: 'Neaktivno', UPCOMING: 'Još nije počelo',
  EXPIRED: 'Isteklo', SUSPENDED: 'Suspendovano', TERMINATED: 'Prekinuto'
}
</script>

<template>
  <article class="member-card" aria-label="Članska kartica">
    <header class="card-landscape" :class="{ 'long-name': card.organizationName.length > 36 }">
      <svg viewBox="0 0 440 128" aria-hidden="true" class="card-hills">
        <circle fill="#efb679" cx="373" cy="41" r="22"/>
        <path fill="#477769" d="M127 114 274 50l24 9 37-25 55 25 50-27v96H127Z"/>
        <path fill="#296154" d="M97 113 229 74l27 10 55-12 29 4 65-30 35 9v73H97Z"/>
        <path fill="#123f36" d="M0 103c104-14 151 2 214-10s88-2 137-5 71-18 89-18v58H0Z"/>
        <path fill="#77a595" d="M312 89c64 6-76 12-25 16 62 3 95 11 118 23H269c62-11-29-10-24-21 3-9 114-10 67-18Z"/>
        <path fill="#efcf9c" d="M318 93c7 3-29 5-44 7l-5 2c22-3 61-6 49-9Zm-29 13c27 1 68 7 84 15-10-8-63-16-84-15Z"/>
        <path stroke="#fff4db" stroke-width="1.4" stroke-linecap="round" fill="none" d="M304 21q5 0 8 4 2-5 7-6m-30 11q4 0 6 3 2-4 6-4"/>
        <g fill="#123f36">
          <path d="m403 32-6 17h3l-7 16h5l-8 16h26l-8-16h5l-7-16h3Zm20-12-7 22h4l-8 19h5l-10 20h32l-10-20h5l-8-19h4Z"/>
        </g>
      </svg>
      <div class="card-title">
        <svg viewBox="0 0 32 24" width="31" height="24" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round">
          <path d="M2 11c7-8 15-8 23 0l5-5v11l-5-5C17 19 9 19 2 11Zm9-5c3 3 3 7 0 10m1-11 7-3-1 5M4 21q3-2 6 0t6 0 6 0 6 0"/>
          <circle fill="currentColor" stroke="none" cx="7.7" cy="10.4" r="1.25"/>
        </svg>
        <h3>Članska kartica</h3>
      </div>
      <p>{{ card.organizationName }}</p>
    </header>
    <div class="card-body">
      <div class="card-person"><strong>{{ card.holder }}</strong><span>{{ card.category }}</span></div>
      <dl>
        <div><dt>Članski broj</dt><dd class="card-number">{{ card.memberNumber }}</dd></div>
        <div><dt>Status članstva</dt><dd class="card-state" :class="card.status">
          <svg v-if="card.status === 'ACTIVE'" width="15" height="15" viewBox="0 0 16 16" aria-hidden="true">
            <circle cx="8" cy="8" r="8" fill="currentColor"/><path d="m4.5 8 2.2 2.2L11.5 5.6" fill="none" stroke="white" stroke-width="1.8"/>
          </svg>
          {{ labels[card.status] }}
        </dd></div>
        <div class="card-period"><dt>Period članstva</dt><dd>{{ calendarDate(card.startDate) }} – {{ calendarDate(shiftDate(card.endDate, -1)) }}</dd></div>
      </dl>
    </div>
    <footer>
      <strong>Za ribolov je potrebna zasebna dozvola.</strong>
      <span>Generisano {{ portalTime(card.generatedAt) }} (Sarajevo)</span>
    </footer>
  </article>
</template>

<style scoped>
.member-card{background:#fffef9;color:#163c32;border-radius:16px;overflow:hidden;overflow-wrap:anywhere;
  border:1px solid #b5c8bc;box-shadow:0 6px 18px #143f3220;break-inside:avoid;text-align:left}
.card-landscape{position:relative;isolation:isolate;overflow:hidden;padding:21px 22px 30px;background:#174c40;color:#fff;min-height:120px}
.card-hills{position:absolute;right:0;bottom:0;width:100%;height:auto;z-index:-1}
.card-title{display:flex;align-items:center;gap:9px;color:#f6ce97}
.card-title h3{font-size:13px;line-height:1.25;letter-spacing:1.6px;text-transform:uppercase;margin:0}
.card-landscape p{margin:10px 0 0;max-width:70%;font-size:21px;line-height:1.21;letter-spacing:-.3px;font-weight:700;text-shadow:0 1px 3px #153b33}
@media screen{.card-landscape.long-name{padding-bottom:70px}.card-landscape.long-name p{font-size:18px;max-width:100%}}
.card-body{padding:21px 22px 19px}
.card-person{display:grid;gap:4px;font-size:15px;color:#4f675d}
.card-person strong{font-family:Georgia,serif;font-weight:600;font-size:clamp(23px,6.8vw,29px);line-height:1.15;letter-spacing:-.45px;color:#163c32}
.member-card dl{display:grid;grid-template-columns:1fr 1fr;gap:15px;margin:18px 0 0;padding:16px 0 0;border-top:1px solid #d5e0d6}
.member-card dt{color:#4f675d;font-size:11px;line-height:1.4;text-transform:uppercase;font-weight:600;letter-spacing:.7px}
.member-card dd{margin:5px 0 0;font-size:16px;font-weight:650;font-variant-numeric:tabular-nums}
.member-card .card-number{letter-spacing:1.4px;font-size:20px;line-height:1.35}
.member-card .card-state{display:inline-flex;align-items:center;gap:6px;background:#e7e9e6;color:#434f49;
  font-size:14px;padding:5px 9px;border-radius:6px;line-height:1.25}
.card-state.ACTIVE{background:#dfeee4;color:#135333}
.card-state.UPCOMING{background:#e3eef7;color:#235377}
.card-state.SUSPENDED,.card-state.TERMINATED,.card-state.INACTIVE{background:#fbe7dc;color:#8a381d}
.card-period{grid-column:1/-1}
.member-card footer{display:grid;gap:5px;border-top:1px solid #dbe4d9;background:#f0f4ec;padding:14px 22px;margin:0;
  font-size:12px;color:#4f675d;line-height:1.4}
.member-card footer strong{font-size:14px;color:#173e32}
@media(max-width:400px){.card-body,.card-landscape,.member-card footer{padding-inline:16px}.member-card dl{gap:12px 6px}
  .member-card .card-number{font-size:18px;letter-spacing:.9px}.card-landscape p{max-width:72%;font-size:19px}}
@media screen and (max-width:360px){
  .member-card dl{grid-template-columns:45% 1fr}
  .member-card .card-state{font-size:13px;padding:5px 6px}
  .member-card dt{font-size:10px;letter-spacing:.35px}
  .card-landscape.long-name{padding-bottom:57px}
}
/* Wallet size for typical names. Extra lines expand the card instead of clipping a name. */
@media print{
  .member-card{width:85.6mm;min-height:54mm;max-width:100%;box-shadow:none;border:.6pt solid #263e36;border-radius:2.5mm;
    display:flex;flex-direction:column;background:white}
  .card-landscape{min-height:0;padding:2.4mm 3mm 1.8mm;background:white;border-bottom:.5pt solid #263e36}
  .card-hills{display:none}
  .card-title,.card-landscape,.card-body,.card-person,.card-person strong,.member-card dd,.member-card dt,.member-card footer,.member-card footer strong{color:#111}
  .card-title{gap:1.2mm}
  .card-title svg{width:5mm;height:3.5mm}
  .card-title h3{font-size:7.5pt;letter-spacing:.3mm}
  .card-landscape p{max-width:none;text-shadow:none;font-size:10pt;margin:.6mm 0 0}
  .card-body{padding:1.8mm 3mm;flex:1}
  .card-person{display:flex;flex-wrap:wrap;align-items:baseline;justify-content:space-between;gap:.5mm 2mm;font-size:8pt}
  .card-person strong{font-size:12pt;letter-spacing:0}
  .member-card dl{margin:1.4mm 0 0;padding:1.4mm 0 0;gap:1.6mm 2mm}
  .member-card dt{font-size:7pt;letter-spacing:.1mm}
  .member-card dd{font-size:8.5pt;margin:.4mm 0 0}
  .member-card .card-number{font-size:11.5pt;line-height:1.2}
  .member-card .card-state{color:#111;background:none;font-size:9.5pt;line-height:1.4;padding:0}
  .card-state svg{width:3.3mm;height:3.3mm}
  .card-period{display:flex;align-items:baseline;justify-content:space-between;flex-wrap:wrap;gap:1mm}
  .member-card footer{background:white;font-size:7pt;line-height:1.2;gap:.5mm;padding:1.5mm 3mm 2mm;border-top:.5pt solid #263e36}
  .member-card footer strong{font-size:8pt}
}
</style>
