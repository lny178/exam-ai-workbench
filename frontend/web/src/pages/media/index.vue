<script setup lang="ts">
import { Camera, Document, Refresh, Search } from '@element-plus/icons-vue';
import { nextTick } from 'vue';
import HistoryList from './components/HistoryList.vue';
import RecognitionReview from './components/RecognitionReview.vue';
import ReportPanel from './components/ReportPanel.vue';
import UploadPanel from './components/UploadPanel.vue';
import { useExamWorkbench } from './useExamWorkbench';

const {
  mode,
  phase,
  image,
  pdf,
  pdfLoading,
  recognition,
  card,
  analysis,
  pageMatch,
  pending,
  records,
  selectedId,
  examStatus,
  examAvailable,
  error,
  batchProgress,
  batchRunning,
  busy,
  loggedIn,
  report,
  selectImage,
  selectPdfPage,
  updateRecognition,
  checkExamBackend,
  run,
  batchGradePdf,
  cancelBatch,
  confirmReview,
  cancelReview,
  overrideRecord,
  removeRecord,
  reset,
  selectRecord,
} = useExamWorkbench();

const modes = [
  { value: 'grade', label: '拍题判分', icon: Camera, hint: '拍照识别，按真题库标准答案判分' },
  { value: 'explain', label: '单题精讲', icon: Document, hint: '按年份科目题号定位原题与解析' },
  { value: 'answer', label: '答案速查', icon: Search, hint: '直接返回题库标准答案' },
] as const;

async function openQuestion(payload: { year: string; subject: string; no: number }) {
  mode.value = 'explain';
  updateRecognition('year', payload.year);
  updateRecognition('subject', payload.subject);
  updateRecognition('questionNo', payload.no);
  await nextTick();
  void run();
}
</script>

<template>
  <main class="exam-workbench">
    <header class="workbench-header">
      <div>
        <p class="eyebrow">
          EXAM WORKBENCH
        </p>
        <h1 class="workbench-title">
          拍题判分 · 学情工作台
        </h1>
        <p class="workbench-description">
          识别作答照片，匹配真题库原题，确定性判分并生成可溯源的学情报告。
        </p>
      </div>
      <el-button :icon="Refresh" :loading="busy" :disabled="!loggedIn || busy" @click="checkExamBackend">
        刷新题库状态
      </el-button>
    </header>

    <nav class="workbench-modes" aria-label="功能模式">
      <button
        v-for="item in modes" :key="item.value" type="button" class="mode-button"
        :class="{ active: mode === item.value }" :aria-pressed="mode === item.value"
        @click="mode = item.value"
      >
        <el-icon class="mode-icon">
          <component :is="item.icon" />
        </el-icon>
        <span><strong>{{ item.label }}</strong><small>{{ item.hint }}</small></span>
      </button>
    </nav>

    <div class="workbench-grid">
      <UploadPanel
        :mode="mode" :image="image" :pdf="pdf" :pdf-loading="pdfLoading" :recognition="recognition" :busy="busy"
        :logged-in="loggedIn" :exam-available="examAvailable" :batch-progress="batchProgress" :batch-running="batchRunning"
        @select-file="selectImage" @select-pdf-page="selectPdfPage" @update-field="updateRecognition" @submit="run"
        @batch-grade="batchGradePdf" @cancel-batch="cancelBatch" @reset="reset" @login="checkExamBackend"
      />
      <div class="result-column">
        <p v-if="error && phase !== 'review'" class="global-error" role="alert">
          {{ error }}
        </p>
        <RecognitionReview
          v-if="phase === 'review'" :pending="pending" :error="error"
          @confirm="confirmReview" @cancel="cancelReview"
        />
        <ReportPanel
          :mode="mode" :phase="phase" :card="card" :analysis="analysis" :page-match="pageMatch" :records="records" :report="report" :exam-status="examStatus"
          @open-question="openQuestion"
        />
      </div>
    </div>

    <HistoryList
      :records="records" :selected-id="selectedId"
      @select="selectRecord" @override="overrideRecord" @remove="removeRecord"
    />
  </main>
</template>

<style scoped lang="scss">
.exam-workbench { box-sizing: border-box; width: 100%; min-height: 100%; padding: var(--workspace-top-gap) var(--workspace-padding) 28px; font-family: 'PingFang SC', 'Microsoft YaHei', sans-serif; color: var(--el-text-color-primary); }
.workbench-header { display: flex; flex-wrap: wrap; gap: 16px; align-items: center; justify-content: space-between; margin-bottom: var(--workspace-section-gap); }
.eyebrow { margin: 0 0 10px; font: 600 10px/1.4 monospace; letter-spacing: 0.2em; color: var(--el-color-primary); }
.workbench-title { margin: 0; font-size: clamp(22px, 2vw, 28px); font-weight: 650; letter-spacing: -0.04em; }
.workbench-description { margin: 8px 0 0; font-size: 13px; line-height: 1.6; color: var(--el-text-color-secondary); }
.workbench-modes { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin-bottom: var(--workspace-section-gap); }
.mode-button { display: flex; gap: 12px; align-items: center; min-width: 0; padding: 12px 16px; font-family: inherit; text-align: left; cursor: pointer; background: var(--el-bg-color); border: 1px solid var(--el-border-color-light); border-radius: 10px; transition: border-color 0.15s ease, background 0.15s ease; }
.mode-button:hover { border-color: var(--el-color-primary-light-5); }
.mode-button.active { background: var(--el-color-primary-light-9); border-color: var(--el-color-primary); }
.mode-icon { font-size: 23px; color: var(--el-text-color-secondary); }
.mode-button.active .mode-icon { color: var(--el-color-primary); }
.mode-button strong { display: block; margin-bottom: 4px; font-size: 14px; font-weight: 600; color: var(--el-text-color-primary); }
.mode-button small { font-size: 11px; color: var(--el-text-color-secondary); }
.workbench-grid { display: grid; grid-template-columns: minmax(300px, 380px) minmax(0, 1fr); align-items: start; gap: 20px; }
.result-column { display: grid; gap: 16px; min-width: 0; }
.global-error { padding: 12px 14px; margin: 0; font-size: 12px; line-height: 1.7; color: var(--el-color-danger); background: var(--el-color-danger-light-9); border-radius: 10px; }
@container workspace (max-width: 1000px) { .workbench-grid { grid-template-columns: minmax(300px, .9fr) minmax(0, 1.1fr); gap: 16px; } }
@container workspace (max-width: 780px) { .workbench-grid { grid-template-columns: minmax(0, 1fr); } }
@container workspace (max-width: 560px) { .workbench-modes { gap: 6px; } .mode-button { flex-direction: column; gap: 8px; padding: 12px 6px; text-align: center; } .mode-button small { display: none; } .mode-button strong { margin: 0; font-size: 12px; } }
@media (prefers-reduced-motion: reduce) { .mode-button { transition: none; } }
</style>
