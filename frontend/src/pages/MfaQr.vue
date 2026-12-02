<script setup lang="ts">
import { ref, watchEffect } from 'vue'
import { encode } from 'uqr'

const props = defineProps<{ uri: string; label: string }>()
const canvas = ref<HTMLCanvasElement>()
const visible = ref(false)

watchEffect(() => {
  const image = canvas.value
  const context = image?.getContext('2d')
  if (!image || !context) return
  visible.value = false
  try {
    const { data } = encode(props.uri, { border: 4, ecc: 'M' })
    const modulePixels = 8
    image.width = image.height = data.length * modulePixels
    context.fillStyle = 'white'
    context.fillRect(0, 0, image.width, image.height)
    context.fillStyle = 'black'
    data.forEach((row, y) => row.forEach((filled, x) => {
      if (filled) context.fillRect(x * modulePixels, y * modulePixels, modulePixels, modulePixels)
    }))
    visible.value = true
  } catch {
    // 仍保留手动设置密钥，扫码失败不会中断开户或管理员登录。
    context.clearRect(0, 0, image.width, image.height)
  }
})
</script>

<template>
  <canvas ref="canvas" v-show="visible" class="authenticator-qr" role="img" :aria-label="label" />
</template>

<style scoped>
.authenticator-qr {
  display: block;
  width: min(100%, 10.5rem);
  aspect-ratio: 1;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-control);
  image-rendering: pixelated;
}
</style>
