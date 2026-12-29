<script setup lang="ts">
import { computed } from 'vue'
import { portalTime as dateLabel } from '../shared/api/portal'
import type { PermitView } from '../shared/api/issuedPermits'
import { amountLabel } from '../shared/api/membership'
import { durations } from '../shared/api/permits'
import { permitQrSvg } from '../shared/permitQr'

// DOZ-13: the printed copy of a permit. It carries no date of birth; the state comes from the check, not from the paper.
const props = defineProps<{ permit: PermitView; issuer: string; terms: string | null }>()
const qr = computed(() => permitQrSvg(props.permit.number))
</script>

<template>
  <article class="permit-document" :aria-label="'Dokument dozvole broj ' + permit.number">
    <header><p>{{ issuer }}</p><h4>Dozvola za sportski ribolov</h4></header>
    <div class="permit-document-body">
      <!-- The SVG is drawn from the permit number alone. -->
      <div class="permit-qr" role="img" :aria-label="'QR kod dozvole ' + permit.number" v-html="qr"></div>
      <dl>
        <div><dt>Broj dozvole</dt><dd class="identifier permit-number">{{ permit.number }}</dd></div>
        <div><dt>Nosilac</dt><dd>{{ permit.holder }}</dd></div>
        <div><dt>Dozvola</dt><dd>{{ permit.product.name }} · {{ durations[permit.product.duration] }}</dd></div>
        <div><dt>Područja</dt><dd>{{ permit.product.areas.map(area => area.name).join(', ') }}</dd></div>
        <div><dt>Važi od</dt><dd>{{ dateLabel(permit.startsAt) }}</dd></div>
        <div><dt>Važi do</dt><dd>{{ dateLabel(permit.endsAt) }} (Sarajevo)</dd></div>
        <div><dt>Iznos</dt><dd>{{ amountLabel(permit.amount) }}</dd></div>
        <div><dt>Izdata</dt><dd>{{ dateLabel(permit.issuedAt) }}</dd></div>
      </dl>
    </div>
    <p v-if="terms" class="permit-terms"><strong>Uslovi:</strong> {{ terms }}</p>
    <footer>Vrijeme važenja je prikazano za zonu Europe/Sarajevo. Dozvola važi samo uz lični dokument nosioca. Važenje, opoziv i zabrane ribočuvar provjerava u sistemu
      skeniranjem QR koda, koji sadrži samo broj dozvole. Odštampani primjerak sam ne dokazuje da dozvola nije opozvana.</footer>
  </article>
</template>
