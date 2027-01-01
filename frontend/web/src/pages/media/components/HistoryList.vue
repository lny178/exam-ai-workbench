<script setup lang="ts">
import type { AnswerRecord } from '../types';
import { ref } from 'vue';

defineProps<{
  records: readonly AnswerRecord[];
  selectedId: string;
}>();
const emit = defineEmits<{
  select: [id: string];
  override: [id: string, answer: string];
  remove: [id: string];
}>();

const editingId = ref('');
const draftAnswer = ref('');
const timeFormat = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit' });

const statusLabels = {
  correct: '正确',
  incorrect: '错误',
  unsupported: '仅展示',
  needs_confirm: '待确认',
} as const;

function startEdit(record: AnswerRecord) {
  editingId.value = record.id;
  draftAnswer.value = record.studentAnswer;
}

function submitEdit(id: string) {
  if (!draftAnswer.value.trim())
    return;
  emit('override', id, draftAnswer.value.trim());
  editingId.value = '';
}
</script>

<template>
  <section class="history-section" aria-label="本次作答记录">
    <div class="history-heading">
      <h2 class="history-title">
        作答记录
      </h2>
      <span v-if="records.length" class="history-count">{{ records.length }} 条</span>
    </div>
    <p v-if="!records.length" class="history-empty">
      还没有作答记录。确认判分后，题目、作答与得分会保存在这里，可随时改判。
    </p>
    <div v-else class="history-list">
      <div
        v-for="record in records" :key="record.id" class="history-row"
        :class="{ selected: selectedId === record.id }" @click="emit('select', record.id)"
      >
        <span class="status-badge" :class="record.status">{{ statusLabels[record.status] }}</span>
        <div class="history-main">
          <strong>{{ record.card.year }} · {{ record.card.subject }} · 第 {{ record.card.no }} 题</strong>
          <span>作答 {{ record.studentAnswer || '—' }} / 标准答案 {{ record.card.answerLetter || record.card.answer || '—' }}</span>
        </div>
        <div v-if="editingId === record.id" class="edit-box" @click.stop>
          <el-input v-model="draftAnswer" size="small" placeholder="新答案" class="edit-input" @keyup.enter="submitEdit(record.id)" />
          <el-button size="small" type="primary" @click="submitEdit(record.id)">
            保存
          </el-button>
          <el-button size="small" text @click="editingId = ''">
            取消
          </el-button>
        </div>
        <template v-else>
          <span class="history-score">{{ record.status === 'correct' ? `+${record.score}` : '0' }} 分</span>
          <time class="history-time">{{ timeFormat.format(record.createdAt) }}</time>
          <div class="row-actions" @click.stop>
            <el-button size="small" text @click="startEdit(record)">
              改判
            </el-button>
            <el-button size="small" text type="danger" @click="emit('remove', record.id)">
              删除
            </el-button>
          </div>
        </template>
      </div>
    </div>
  </section>
</template>

<style scoped lang="scss">
.history-section { margin-top: 24px; }
.history-heading { display: flex; gap: 10px; align-items: center; margin-bottom: 12px; }
.history-title { margin: 0; font-size: 15px; font-weight: 600; }
.history-count { font-size: 12px; color: var(--el-text-color-secondary); }
.history-empty { padding: 22px; margin: 0; font-size: 12px; color: var(--el-text-color-secondary); text-align: center; border: 1px dashed var(--el-border-color); border-radius: var(--lm-radius); }
.history-list { display: grid; gap: 8px; }
.history-row { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; padding: 12px 16px; cursor: pointer; background: var(--el-bg-color); border: 1px solid var(--el-border-color-light); border-radius: 10px; }
.history-row.selected, .history-row:hover { border-color: var(--el-color-primary-light-5); }
.status-badge { flex-shrink: 0; padding: 5px 9px; font-size: 11px; font-weight: 600; border-radius: 6px; color: var(--el-text-color-secondary); background: var(--el-fill-color-light); }
.status-badge.correct { color: var(--el-color-success); background: var(--el-color-success-light-9); }
.status-badge.incorrect { color: var(--el-color-danger); background: var(--el-color-danger-light-9); }
.history-main { display: grid; flex: 1; min-width: 160px; gap: 4px; }
.history-main strong { font-size: 13px; font-weight: 600; }
.history-main span { font-size: 11px; color: var(--el-text-color-secondary); }
.history-score { font-size: 12px; font-weight: 600; }
.history-time { font-size: 11px; color: var(--el-text-color-placeholder); }
.row-actions { display: flex; gap: 4px; }
.edit-box { display: flex; gap: 8px; align-items: center; }
.edit-input { width: 120px; }
</style>
