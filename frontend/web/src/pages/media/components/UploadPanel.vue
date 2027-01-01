<script setup lang="ts">
import type { WorkbenchMode } from '../types';
import type { BatchProgress } from '../useExamWorkbench';
import type { CompressedImage } from '../utils/image';
import type { ImageRecognition } from '@/api/exam/types';
import { onBeforeUnmount, onMounted, ref } from 'vue';

defineProps<{
  mode: WorkbenchMode;
  image: CompressedImage | null;
  pdf: { page: number; totalPages: number } | null;
  pdfLoading: boolean;
  recognition: ImageRecognition;
  busy: boolean;
  loggedIn: boolean;
  examAvailable: boolean;
  batchProgress: BatchProgress | null;
  batchRunning: boolean;
}>();
const emit = defineEmits<{
  selectFile: [file: File];
  selectPdfPage: [page: number];
  updateField: [key: keyof ImageRecognition, value: string | number | boolean | null];
  submit: [];
  batchGrade: [];
  cancelBatch: [];
  reset: [];
  login: [];
}>();

const fileInput = ref<HTMLInputElement | null>(null);
const dragging = ref(false);

function pickFile() {
  fileInput.value?.click();
}

function handleChange(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0];
  if (file)
    emit('selectFile', file);
  (event.target as HTMLInputElement).value = '';
}

function handleDrop(event: DragEvent) {
  dragging.value = false;
  const file = event.dataTransfer?.files?.[0];
  if (file)
    emit('selectFile', file);
}

function handlePaste(event: ClipboardEvent) {
  const file = Array.from(event.clipboardData?.files || []).find(item => item.type.startsWith('image/'));
  if (file)
    emit('selectFile', file);
}

function formatBytes(bytes: number): string {
  return bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(2)} MB` : `${Math.round(bytes / 1024)} KB`;
}

onMounted(() => window.addEventListener('paste', handlePaste));
onBeforeUnmount(() => window.removeEventListener('paste', handlePaste));
</script>

<template>
  <section class="input-panel" aria-label="作答输入">
    <div class="section-heading">
      <span class="step">01</span>
      <h2 class="section-title">
        {{ mode === 'grade' ? '上传作答照片 / PDF' : '定位真题' }}
      </h2>
    </div>

    <div v-if="!loggedIn" class="form-notice">
      <p>登录后可使用拍题判分与真题库检索。</p>
      <el-button type="primary" plain @click="emit('login')">
        登录后使用
      </el-button>
    </div>
    <div v-else-if="!examAvailable" class="form-notice">
      <p>真题服务不可用，请确认后端已加载 真题模块。</p>
    </div>

    <template v-if="mode === 'grade'">
      <div
        class="dropzone" :class="{ dragging, 'has-image': Boolean(image) }"
        @dragover.prevent="dragging = true" @dragleave.prevent="dragging = false" @drop.prevent="handleDrop"
      >
        <template v-if="image">
          <img :src="image.previewUrl" alt="已上传的作答照片预览" class="preview-image">
          <div class="preview-meta">
            <span>{{ image.width }} × {{ image.height }}</span>
            <span>压缩后 {{ formatBytes(image.bytes) }}</span>
          </div>
          <div class="preview-actions">
            <el-button size="small" plain @click="pickFile">
              重新选择
            </el-button>
            <el-button size="small" text @click="emit('reset')">
              移除
            </el-button>
          </div>
        </template>
        <button v-else type="button" class="dropzone-trigger" :disabled="busy || pdfLoading" @click="pickFile">
          <el-icon class="drop-icon">
            <UploadFilled />
          </el-icon>
          <strong>点击上传 / 拖拽 / 粘贴题目照片或 PDF</strong>
          <small>支持 JPG、PNG、WEBP 照片与 PDF 试卷（PDF 自动按页转成图片识别），上传前自动压缩</small>
        </button>
      </div>
      <div v-if="pdf" class="pdf-bar">
        <span class="pdf-info">PDF 第 {{ pdf.page }} / {{ pdf.totalPages }} 页{{ pdfLoading ? '（正在切换…）' : '' }}</span>
        <div class="pdf-actions">
          <el-button size="small" :disabled="busy || pdfLoading || pdf.page <= 1" @click="emit('selectPdfPage', pdf.page - 1)">
            上一页
          </el-button>
          <el-button size="small" :disabled="busy || pdfLoading || pdf.page >= pdf.totalPages" @click="emit('selectPdfPage', pdf.page + 1)">
            下一页
          </el-button>
        </div>
      </div>
      <div v-if="pdf && mode === 'grade'" class="batch-bar">
        <el-button
          v-if="!batchRunning" type="success" plain class="batch-button"
          :disabled="!loggedIn || !examAvailable || busy" @click="emit('batchGrade')"
        >
          整份 PDF 判分（全部 {{ pdf.totalPages }} 页）
        </el-button>
        <template v-else>
          <span class="batch-progress">正在判分第 {{ batchProgress?.page }} / {{ batchProgress?.total }} 页 · 已收录 {{ batchProgress?.questions }} 题</span>
          <el-button size="small" type="danger" plain @click="emit('cancelBatch')">
            停止
          </el-button>
        </template>
      </div>
      <div v-if="recognition.questionNos?.length" class="detected-numbers">
        <span class="detected-label">本页识别题号（{{ recognition.questionNos.length }}）：</span>
        <span v-for="no in recognition.questionNos" :key="no" class="detected-chip">{{ no }}</span>
      </div>
      <input
        ref="fileInput" type="file" accept="image/jpeg,image/png,image/webp,application/pdf,.pdf" class="sr-only"
        @change="handleChange"
      >
    </template>

    <div class="field-group">
      <p class="group-title">
        {{ mode === 'grade' ? '识别结果校对（选填）' : '检索条件' }}
      </p>
      <div class="field-pair">
        <el-form-item label="年份">
          <el-input
            :model-value="recognition.year" placeholder="如 2025" clearable
            @update:model-value="emit('updateField', 'year', String($event))"
          />
        </el-form-item>
        <el-form-item label="科目">
          <el-input
            :model-value="recognition.subject" placeholder="如 数学文" clearable
            @update:model-value="emit('updateField', 'subject', String($event))"
          />
        </el-form-item>
      </div>
      <div class="field-pair">
        <el-form-item label="题号">
          <el-input-number
            :model-value="recognition.questionNo ?? undefined" :min="1" :max="200" :precision="0"
            controls-position="right" placeholder="选填" class="full-width"
            @update:model-value="emit('updateField', 'questionNo', $event === undefined ? null : Number($event))"
          />
        </el-form-item>
        <el-form-item v-if="mode === 'grade'" label="手写作答">
          <el-input
            :model-value="recognition.studentAnswer" placeholder="如 C（可不填，由识图提取）" clearable
            @update:model-value="emit('updateField', 'studentAnswer', String($event))"
          />
        </el-form-item>
      </div>
      <p class="field-help">
        {{ mode === 'grade'
          ? '识图只负责提取题干与作答，答案始终来自真题库。识别不准时可直接在此修正。'
          : '输入年份、科目与题号即可精确定位原题，答案直接来自题库，不经过大模型生成。' }}
      </p>
    </div>

    <el-button
      type="primary" size="large" class="submit-button" :disabled="!loggedIn || !examAvailable || busy"
      :loading="busy" @click="emit('submit')"
    >
      {{ busy ? '正在处理…' : mode === 'grade' ? '开始拍题判分' : mode === 'explain' ? '查看单题精讲' : '查询答案' }}
    </el-button>
    <p class="field-help">
      低置信度或含公式的题目不会静默判分，会先展示原题请你核对确认。
    </p>
  </section>
</template>

<style scoped lang="scss">
.input-panel { min-width: 0; padding: var(--workspace-panel-padding); background: var(--el-bg-color); border: 1px solid var(--el-border-color-light); border-radius: var(--lm-radius-lg); }
.section-heading { display: flex; gap: 10px; align-items: center; margin-bottom: 16px; }
.step { font: 600 11px/24px monospace; color: var(--el-color-primary); }
.section-title { margin: 0; font-size: 16px; font-weight: 600; }
.full-width { width: 100%; }
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0, 0, 0, 0); white-space: nowrap; }
.dropzone { display: grid; min-height: 188px; margin-bottom: 18px; overflow: hidden; place-items: center; background: var(--el-fill-color-lighter); border: 1px dashed var(--el-border-color); border-radius: var(--lm-radius); transition: border-color 0.15s ease, background 0.15s ease; }
.dropzone.dragging { background: var(--el-color-primary-light-9); border-color: var(--el-color-primary); }
.dropzone.has-image { display: flex; flex-direction: column; gap: 10px; padding: 12px; }
.dropzone-trigger { display: flex; flex-direction: column; gap: 8px; align-items: center; width: 100%; padding: 24px 16px; font-family: inherit; text-align: center; cursor: pointer; background: none; border: 0; }
.dropzone-trigger:disabled { cursor: not-allowed; opacity: 0.6; }
.drop-icon { font-size: 34px; color: var(--el-color-primary); }
.dropzone-trigger strong { font-size: 13px; font-weight: 600; color: var(--el-text-color-primary); }
.dropzone-trigger small { max-width: 280px; font-size: 11px; line-height: 1.6; color: var(--el-text-color-secondary); }
.preview-image { width: 100%; max-height: 220px; object-fit: contain; border-radius: 8px; }
.preview-meta { display: flex; gap: 14px; font-size: 11px; color: var(--el-text-color-secondary); }
.preview-actions { display: flex; gap: 8px; }
.pdf-bar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; justify-content: space-between; margin: -8px 0 16px; padding: 8px 12px; font-size: 12px; background: var(--el-color-primary-light-9); border-radius: 10px; }
.pdf-info { font-weight: 600; color: var(--el-color-primary); }
.pdf-actions { display: flex; gap: 6px; }
.batch-bar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; justify-content: space-between; margin: -6px 0 14px; }
.batch-button, .batch-progress { font-size: 12px; }
.batch-progress { color: var(--el-color-success); font-weight: 600; }
.detected-numbers { display: flex; flex-wrap: wrap; gap: 5px; align-items: center; margin: -6px 0 14px; font-size: 11px; color: var(--el-text-color-secondary); }
.detected-label { font-weight: 600; }
.detected-chip { padding: 1px 7px; color: var(--el-color-primary); background: var(--el-color-primary-light-9); border-radius: 5px; }
.field-group { padding-top: 14px; border-top: 1px solid var(--el-border-color-lighter); }
.group-title { margin: 0 0 12px; font-size: 13px; font-weight: 600; }
.field-pair { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.field-pair > * { min-width: 0; }
.field-help { margin: 4px 0 12px; font-size: 12px; line-height: 1.7; color: var(--el-text-color-secondary); }
.submit-button { width: 100%; margin-top: 4px; font-weight: 600; }
.form-notice { padding: 14px; margin-bottom: 16px; font-size: 13px; line-height: 1.7; background: var(--el-fill-color-light); border-radius: 10px; }
.form-notice p { margin: 0 0 10px; overflow-wrap: anywhere; }
:deep(.el-form-item__label) { font-size: 13px; font-weight: 500; }
:deep(.el-form-item) { margin-bottom: 14px; }
@container workspace (max-width: 480px) { .field-pair { grid-template-columns: 1fr; } }
</style>
