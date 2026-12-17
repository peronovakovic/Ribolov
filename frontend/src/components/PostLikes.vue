<script setup lang="ts">
import { ref } from 'vue'
import { likePost, likesLabel } from '../shared/api/posts'
import type { Post } from '../shared/api/posts'

// The actions under a post's photos, as on a social network: the heart likes the post or takes the like back, the bubble
// goes to its comments. Below them stands how many users like it.
const props = defineProps<{ post: Post }>()
const emit = defineEmits<{ comment: [] }>()
const likes = ref(props.post.likes)
const liked = ref(props.post.liked)
const busy = ref(false)
const error = ref('')

async function toggle() {
  if (busy.value) return
  const before = { likes: likes.value, liked: liked.value }
  // The heart answers at once; the server's count follows.
  liked.value = !before.liked
  likes.value = Math.max(0, before.likes + (liked.value ? 1 : -1))
  busy.value = true; error.value = ''
  try {
    const result = await likePost(props.post.id, liked.value)
    likes.value = result.likes; liked.value = result.liked
  } catch (cause) {
    likes.value = before.likes; liked.value = before.liked
    error.value = cause instanceof Error ? cause.message : 'Sviđanje nije zabilježeno.'
  } finally { busy.value = false }
}
</script>

<template>
  <div class="post-actions">
    <button type="button" class="post-icon post-like" :class="{ liked }" :aria-pressed="liked"
      :aria-label="liked ? 'Ne sviđa mi se više' : 'Sviđa mi se'" :title="liked ? 'Ne sviđa mi se više' : 'Sviđa mi se'" @click="toggle">
      <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path
        d="M12 21s-7.5-4.6-9.6-9.1C1 8.8 2.9 5 6.6 5c2.1 0 3.6 1.2 4.4 2.5h2C13.8 6.2 15.3 5 17.4 5 21.1 5 23 8.8 21.6 11.9 19.5 16.4 12 21 12 21z"/></svg>
    </button>
    <button type="button" class="post-icon post-comment-icon" aria-label="Komentiraj" title="Komentiraj" @click="emit('comment')">
      <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path
        d="M21 11.5a8.4 8.4 0 0 1-12.3 7.4L3 21l1.9-5.4A8.4 8.4 0 1 1 21 11.5z"/></svg>
    </button>
  </div>
  <p v-if="likes" class="post-likes">{{ likesLabel(likes) }}</p>
  <p v-if="error" class="error-text" role="alert">{{ error }}</p>
</template>
