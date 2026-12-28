<script setup lang="ts">
// The head of a profile, as on a social network: the photo on the left; beside it the name, below it how many posts,
// and below that the associations whose member the user is today, or "Gost".
defineProps<{ name: string; photo: string | null; posts: number | null; memberOf: { id: string; name: string }[] | null; headingId: string }>()
defineEmits<{ 'photo-error': [] }>()
function initials(name: string) { return name.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase() }
function postsLabel(count: number) {
  return count + (count % 10 === 1 && count % 100 !== 11 ? ' objava' : count % 10 >= 2 && count % 10 <= 4 && (count % 100 < 12 || count % 100 > 14) ? ' objave' : ' objava')
}
</script>

<template>
  <div class="profile-head">
    <img v-if="photo" class="profile-photo" :src="photo" alt="" @error="$emit('photo-error')">
    <span v-else class="profile-photo" aria-hidden="true">{{ initials(name) }}</span>
    <div class="profile-facts">
      <h2 :id="headingId">{{ name }}</h2>
      <p class="profile-posts">{{ posts === null ? '…' : postsLabel(posts) }}</p>
      <ul v-if="memberOf?.length" class="profile-membership">
        <li v-for="association in memberOf" :key="association.id">Odobreno članstvo · {{ association.name }}</li>
      </ul>
      <p v-else-if="memberOf" class="profile-membership">Gost</p>
    </div>
  </div>
</template>
