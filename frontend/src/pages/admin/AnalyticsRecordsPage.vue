<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { appLocale, t } from '@/i18n'
import { analyticsApi, type AnalyticsFilters } from '@/api/admin/analytics'
import type { AnalyticsRecords, AnalyticsEvents } from '@/api/admin/online'
const route=useRoute(),router=useRouter(),data=ref<AnalyticsRecords>(),events=ref<AnalyticsEvents>(),error=ref(''),eventError=ref(''),loading=ref(false),eventLoading=ref(false)
const inspectedId=ref(''),inspectedPage=ref(1)
const filters=ref<AnalyticsFilters>({libraries:[],locations:[]})
const draft=ref<Record<string,string>>({}),applied=ref<Record<string,string>>({})
let revision=0,eventRevision=0,controller:AbortController | undefined,eventController:AbortController | undefined,disposed=false,filtersLoaded=false
const cohorts=computed(()=>draft.value.kind==='waitlist'?['ALL','CONVERTED','EXPIRED','PENDING','COMPLETE','INCOMPLETE','TERMINATED','NOTIFIED_TERMINATED','NOTIFIED_CONVERTED','PENDING_NOTIFIED']:['ALL','CHECKED','NO_SHOW','CANCELLED','ACTIVE','DETERMINED'])
const time=(v:string)=>new Date(v).toLocaleString(appLocale.value,{timeZone:'Asia/Shanghai'})
const label=(key:string)=>key ? t('admin.explore.'+key) : '—'
const back=computed(()=>{const value=typeof route.query.returnTo==='string'?route.query.returnTo:'';return /^\/admin\/analytics(?:\?|$)/.test(value)?value:'/admin/analytics'})
function clearAccess(failure:any){
  if(['A0301','A0601','A0602','A0603'].includes(failure?.code)){
    revision++;eventRevision++;controller?.abort();eventController?.abort()
    loading.value=false;eventLoading.value=false;data.value=undefined;events.value=undefined
  }
}
const failureText=(failure:any)=>failure?.reason==='ANALYTICS_BUSY'?t('admin.online.busy'):failure?.message || t('admin.online.unavailable')
async function load(){
  const token=++revision;controller?.abort();controller=new AbortController();eventController?.abort();eventRevision++;eventLoading.value=false;events.value=undefined;eventError.value='';loading.value=true;error.value=''
  try{
    const q:Record<string,string>={};for(const [key,value] of Object.entries(route.query)){if(value==null)continue;if(typeof value!=='string')throw new Error(t('admin.online.invalid'));q[key]=value}
    const submitted={libraryId:'',floor:'',area:'',state:'',reason:'',conversionSource:'',...q,kind:q.kind || 'reservation',cohort:q.cohort || 'ALL'}
    draft.value={...submitted}
    const kind=submitted.kind
    if(!['reservation','waitlist'].includes(kind!) || !cohorts.value.includes(draft.value.cohort!) || (q.page && !/^[1-9]\d*$/.test(q.page)))throw new Error(t('admin.online.invalid'))
    if(!filtersLoaded){const result=await analyticsApi.filters(controller.signal);if(disposed||token!==revision)return;filters.value=result.data.data;filtersLoaded=true}
    const result=await analyticsApi.records(kind as 'reservation'|'waitlist',{dateFrom:q.dateFrom || '',dateTo:q.dateTo || '',libraryId:q.libraryId || undefined,floor:q.floor==null||q.floor===''?undefined:Number(q.floor),area:q.area || undefined,cohort:submitted.cohort,state:q.state || undefined,reason:q.reason || undefined,conversionSource:q.conversionSource || undefined,page:Number(q.page || 1),pageSize:20},controller.signal)
    if(disposed||token!==revision)return
    data.value=result.data.data;applied.value=submitted
  }catch(failure){if(!disposed && token===revision && !controller.signal.aborted){clearAccess(failure);error.value=failureText(failure)}}
  finally{if(token===revision)loading.value=false}
}
async function submit(page=1){
  const target=router.resolve({query:{...draft.value,page:String(page),returnTo:back.value}})
  if(target.fullPath===route.fullPath)await load()
  else await router.push(target)
}
async function inspect(id:string,page=1){
  inspectedId.value=id;inspectedPage.value=page
  const token=++eventRevision;eventController?.abort();eventController=new AbortController();eventLoading.value=true;eventError.value=''
  try{const result=await analyticsApi.events(id,page,eventController.signal);if(!disposed&&token===eventRevision)events.value=result.data.data}
  catch(failure){if(!disposed&&token===eventRevision&&!eventController.signal.aborted){clearAccess(failure);eventError.value=failureText(failure)}}
  finally{if(token===eventRevision)eventLoading.value=false}
}
watch(()=>route.fullPath,()=>void load(),{immediate:true})
onUnmounted(()=>{disposed=true;revision++;eventRevision++;controller?.abort();eventController?.abort()})
</script>
<template>
  <main class="max-w-7xl mx-auto space-y-5 min-w-0">
    <RouterLink :to="back" class="underline">{{ t('admin.explore.back') }}</RouterLink>
    <h1 class="page-heading">{{ t('admin.explore.records') }}</h1>
    <p class="text-sm">{{ t('admin.explore.freshRecords') }}</p>
    <form class="flex flex-wrap gap-3 items-end bg-white border rounded-xl p-4" @submit.prevent="submit()">
      <label>{{ t('admin.explore.kind') }}<select v-model="draft.kind" class="border rounded p-2 block" @change="draft.cohort='ALL';draft.state='';draft.reason='';draft.conversionSource=''"><option value="reservation">{{ t('admin.explore.roots') }}</option><option value="waitlist">{{ t('admin.explore.waitlists') }}</option></select></label>
      <label>{{ t('admin.AnalyticsPage.label6') }}<input v-model="draft.dateFrom" required type="date" class="border rounded p-2 block"></label>
      <label>{{ t('admin.AnalyticsPage.label7') }}<input v-model="draft.dateTo" required type="date" class="border rounded p-2 block"></label>
      <label>{{ t('admin.AnalyticsPage.label8') }}<select v-model="draft.libraryId" class="border rounded p-2 block"><option value="">{{ t('admin.AnalyticsPage.message11') }}</option><option v-for="l in filters.libraries" :key="l.id" :value="l.id">{{ l.name }}</option></select></label>
      <label>{{ t('admin.AnalyticsPage.label9') }}<input v-model="draft.floor" type="number" min="-32768" max="32767" class="border rounded p-2 block w-24"></label>
      <label>{{ t('admin.AnalyticsPage.label10') }}<select v-model="draft.area" class="border rounded p-2 block"><option value="">{{ t('admin.AnalyticsPage.option3') }}</option><option v-for="a in ['QUIET','DISCUSSION','COMPUTER']" :key="a" :value="a">{{ t('admin.AnalyticsPage.'+a) }}</option></select></label>
      <label>{{ t('admin.explore.cohort') }}<select v-model="draft.cohort" class="border rounded p-2 block"><option v-for="c in cohorts" :key="c" :value="c">{{ label(c) }}</option></select></label>
      <template v-if="draft.kind==='waitlist'">
        <label>{{ t('admin.explore.state') }}<select v-model="draft.state" class="border rounded p-2 block"><option value="">{{ label('ALL') }}</option><option v-for="s in ['WAITING','NOTIFIED','CONVERTED','EXPIRED']" :key="s" :value="s">{{ label(s) }}</option></select></label>
        <label>{{ t('admin.online.terminalReasons') }}<select v-model="draft.reason" class="border rounded p-2 block"><option value="">{{ label('ALL') }}</option><option v-for="r in ['CANCELLED','WAIT_EXPIRED','OFFER_EXPIRED','INELIGIBLE','CONVERTED']" :key="r" :value="r">{{ t('admin.online.'+r) }}</option></select></label>
        <label>{{ t('admin.explore.source') }}<select v-model="draft.conversionSource" class="border rounded p-2 block"><option value="">{{ label('ALL') }}</option><option value="WAITLIST_CONFIRM">{{ t('admin.online.confirmSource') }}</option><option value="RESERVATION_MATCH">{{ t('admin.online.matchSource') }}</option></select></label>
      </template>
      <button class="border rounded px-3 py-2" :disabled="loading">{{ t('admin.AnalyticsPage.text5') }}</button>
    </form>
    <p v-if="error" role="alert">{{ error }} <span v-if="data">{{ t('admin.online.stale') }}</span> <button :disabled="loading" class="underline" @click="load">{{ t('admin.online.retry') }}</button></p>
    <template v-if="data">
      <p class="text-sm break-words">{{ data.dateFrom }} — {{ data.dateTo }} · {{ data.filter.libraryName || t('admin.AnalyticsPage.message11') }} · {{ data.filter.floor ?? '—' }} · {{ data.filter.area ? t('admin.AnalyticsPage.'+data.filter.area) : '—' }} · {{ label(applied.cohort || 'ALL') }}<template v-if="applied.state"> · {{ t('admin.explore.state') }}: {{ label(applied.state) }}</template><template v-if="applied.reason"> · {{ t('admin.online.terminalReasons') }}: {{ t('admin.online.'+applied.reason) }}</template><template v-if="applied.conversionSource"> · {{ t('admin.explore.source') }}: {{ label(applied.conversionSource) }}</template> · {{ t('admin.explore.total') }} {{ data.total }} · {{ t('admin.online.cutoff') }} {{ time(data.metadata.asOf) }}</p>
      <p v-if="applied.kind==='reservation'" class="text-xs">{{ t('admin.explore.rootOnly') }}</p>
      <div class="overflow-auto border rounded-xl bg-white"><table class="w-full text-left text-sm"><thead><tr><th class="p-3">{{ t('admin.explore.id') }}</th><th>{{ t('admin.explore.location') }}</th><th>{{ t('admin.explore.slot') }}</th><th>{{ t('admin.explore.state') }}</th><th v-if="applied.kind==='waitlist'">{{ t('admin.explore.process') }}</th></tr></thead><tbody><tr v-for="r in data.items" :key="r.id" class="border-t"><td class="p-3 max-w-44 break-all">{{ r.id }}</td><td class="p-3">{{ r.libraryName }} · {{ r.seatNo }} · {{ r.floor }} · {{ t('admin.AnalyticsPage.'+r.area) }}</td><td class="p-3 whitespace-nowrap">{{ r.date }}<br>{{ r.startTime }} — {{ r.endTime }}</td><td class="p-3">{{ label(r.status) }}</td><td v-if="applied.kind==='waitlist'" class="p-3"><p>{{ r.complete ? t('admin.online.completeProcesses') : t('admin.online.incompleteProcesses') }}</p><p>{{ r.reason ? t('admin.online.'+r.reason) : '—' }} · {{ r.source ? label(r.source) : '—' }}</p><button class="underline" :disabled="eventLoading" @click="inspect(r.id)">{{ t('admin.explore.timeline') }}</button></td></tr></tbody></table></div>
      <p v-if="!data.items.length">{{ t('admin.online.empty') }}</p>
      <nav class="flex gap-4"><button :disabled="loading || data.page<=1" @click="submit(data.page-1)">{{ t('admin.explore.prev') }}</button><span>{{ data.page }} / {{ Math.max(1,Math.ceil(data.total/data.pageSize)) }}</span><button :disabled="loading || data.page*data.pageSize>=data.total" @click="submit(data.page+1)">{{ t('admin.explore.next') }}</button></nav>
    </template>
    <p v-if="eventError" role="alert">{{ eventError }} <span v-if="events">{{ t('admin.online.stale') }}</span><button :disabled="eventLoading" class="underline" @click="inspect(inspectedId,inspectedPage)">{{ t('admin.online.retry') }}</button></p>
    <section v-if="events" class="border rounded-xl bg-white p-4 space-y-3" :aria-label="t('admin.explore.timeline')">
      <h2 class="font-semibold break-all">{{ t('admin.explore.timeline') }} · {{ events.waitlistId }}</h2><p>{{ t('admin.online.cutoff') }} {{ time(events.metadata.asOf) }}</p>
      <p v-if="!events.complete" class="text-amber-800">{{ t('admin.online.insufficient') }}</p>
      <ol><li v-for="e in events.items" :key="e.id" class="border-t py-3 text-sm break-words">{{ time(e.occurredAt) }} · {{ label(e.type==='TERMINATED'?'eventTerminated':e.type) }} · {{ e.fromStatus ? label(e.fromStatus) : '—' }} → {{ label(e.toStatus) }} · {{ e.reason ? t('admin.online.'+e.reason) : '—' }} · {{ e.source ? label(e.source) : '—' }}<p>{{ e.offeredStartTime || '—' }} — {{ e.offeredEndTime || '—' }} · {{ e.notificationDeadline ? time(e.notificationDeadline) : '—' }}</p><p v-if="e.reservationId">{{ t('admin.explore.relatedReservation') }} {{ e.reservationId }}</p></li></ol>
      <nav class="flex gap-3"><button :disabled="eventLoading || events.page===1" @click="inspect(events.waitlistId,events.page-1)">{{ t('admin.explore.prev') }}</button><span>{{ events.page }} / {{ Math.max(1,Math.ceil(events.total/events.pageSize)) }}</span><button :disabled="eventLoading || events.page*events.pageSize>=events.total" @click="inspect(events.waitlistId,events.page+1)">{{ t('admin.explore.next') }}</button></nav>
    </section>
  </main>
</template>
