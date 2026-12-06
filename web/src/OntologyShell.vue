<script setup lang="ts">
/**
 * Stardog 对齐：本体子菜单壳。panel = overview | classes | attributes | relationships | axioms
 */
import OntologyView from './OntologyView.vue'

defineProps<{
  panel: 'overview' | 'classes' | 'attributes' | 'relationships' | 'axioms'
}>()
</script>

<template>
  <OntologyView :panel="panel" />
</template>
