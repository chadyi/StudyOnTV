import { t } from '@/i18n';
import {useQuery} from '@tanstack/react-query';
import {ShieldCheck,RefreshCw,Copy,CircleCheck,CircleAlert,CircleHelp,Settings} from 'lucide-react';
import {toast} from 'sonner';
import {Button} from '@/components/ui/button';
import {api} from './api';
import {copyText} from './lib/clipboard';
import {Panel,Row} from './RulesPage';
import {keepAliveChecks,keepAliveSummary,brandTip,debugStatus,debugText,type CheckLevel} from './keepalive';

const VIA:Record<string,string>={get boot() { return t('keepalive.t001'); },get accessibility() { return t('keepalive.t002'); },get job() { return t('keepalive.t003'); },get update() { return t('keepalive.t004'); },get app() { return t('keepalive.t005'); }};
const LEVEL:Record<CheckLevel,{icon:any,label:string,className:string}> = {
 ok:{icon:CircleCheck,get label() { return t('device.t137'); },className:'text-green-600 dark:text-green-400'},
 warn:{icon:CircleAlert,get label() { return t('keepalive.t006'); },className:'text-amber-600 dark:text-amber-400'},
 unknown:{icon:CircleHelp,get label() { return t('keepalive.t007'); },className:'text-muted-foreground'}
};
const BANNER:Record<CheckLevel,string> = {
 ok:'border-green-600/30 bg-green-600/10 text-green-700 dark:text-green-400',
 warn:'border-amber-600/30 bg-amber-600/10 text-amber-700 dark:text-amber-400',
 unknown:'border-border bg-secondary/50 text-muted-foreground'
};

function uptime(minutes:number){
 if(!Number.isFinite(minutes)||minutes<0)return t('keepalive.t008');
 const hours=Math.floor(minutes/60),rest=Math.round(minutes%60);
 return hours?t('keepalive.t009', { p1: hours, p2: rest }):t('keepalive.t010', { p1: rest });
}

function selfCheckText(device:any){
 const lines=[t('keepalive.t011'),t('keepalive.deviceLine', { p1: device.name||t('keepalive.t012'), p2: device.flavor==='tv'?t('common.t020'):t('common.t021'), p3: device.version })];
 if(device.keepalive)lines.push(t('keepalive.modelLine', { p1: [device.keepalive.manufacturer,device.keepalive.model].filter(Boolean).join(' ')||t('keepalive.t008'), p2: device.keepalive.android||t('keepalive.t008') }));
 lines.push(t('keepalive.t013', { p1: keepAliveSummary(device).text }));
 for(const check of keepAliveChecks(device))lines.push(`- ${check.title}：${check.detail}`);
 lines.push(debugText(device));
 if(device.monitor?.lastError)lines.push(t('keepalive.t014', { p1: device.monitor.lastError }));
 return lines.join('\n');
}

export default function KeepAlivePanel({sessionId}:{sessionId:number}){
 const device=useQuery({queryKey:['device',sessionId],queryFn:()=>api('/api/device'),refetchInterval:5000});
 const data=device.data;
 const checks=keepAliveChecks(data);
 const summary=keepAliveSummary(data);
 const debug=debugStatus(data);
 const LevelIcon=LEVEL[summary.level].icon;
 const autostart=data?.autostart;
 const openSystemSettings=async()=>{
  try{
   const result=await api('/api/system-settings','POST',{});
   if(result?.ok===false)toast.error(t('keepalive.t015'));
   else toast.success(t('keepalive.t016'));
  }catch(e:any){toast.error(e.message||t('keepalive.t017'));}
 };
 const copy=async()=>{
  if(!data)return;
  const result=await copyText(selfCheckText(data));
  if(result==='ok')toast.success(t('keepalive.t018'));
  else toast.error(t('common.t013'));
 };

 return <Panel title={t('keepalive.t019')} icon={ShieldCheck} description={t('keepalive.t020')} hint={device.isFetching?t('keepalive.t021'):undefined}>
  <div className="py-3">
  {device.error&&<p role="alert" className="rounded-xl border border-destructive/30 bg-destructive/10 p-3 text-sm text-destructive">{t('keepalive.t022')}{(device.error as any).message||t('children.t006')}</p>}
  {!data&&device.isLoading&&<p className="text-sm text-muted-foreground py-3">{t('keepalive.t023')}</p>}
  {data&&!data.keepalive&&<p className="rounded-xl border bg-secondary/40 p-3 text-sm text-muted-foreground">{t('keepalive.t024')}</p>}

  {data?.keepalive&&<>
   <div role="status" className={`flex items-start gap-3 rounded-xl border p-4 mb-2 ${BANNER[summary.level]}`}>
    <LevelIcon className="size-5 shrink-0 mt-0.5"/>
    <div className="min-w-0">
     <div className="font-semibold text-sm">{summary.text}</div>
     <p className="mt-1 text-xs leading-5 opacity-90">{summary.level==='ok'?t('keepalive.t025'):summary.level==='warn'?t('keepalive.t026'):t('keepalive.t027')}</p>
    </div>
   </div>

   {checks.map(check=>{
    const style=LEVEL[check.level],Icon=style.icon;
    return <Row key={check.id} title={check.title} note={check.detail}>
     <span className={`inline-flex shrink-0 whitespace-nowrap items-center gap-1.5 text-sm ${style.className}`}><Icon className="size-4 shrink-0"/>{style.label}</span>
    </Row>;
   })}

   <div className="rounded-xl border bg-secondary/30 p-4 mt-4">
    <h4 className="text-sm font-medium">{t('keepalive.t028')}</h4>
    <p className="mt-1 text-xs leading-5 text-muted-foreground">{t('keepalive.t029')}</p>
    <dl className="mt-3 grid gap-x-6 gap-y-2 text-sm sm:grid-cols-2">
     <div className="flex justify-between gap-3"><dt className="text-muted-foreground">{t('keepalive.t030')}</dt><dd>{debug.developer?t('keepalive.t031'):t('device.t151')}</dd></div>
     <div className="flex justify-between gap-3"><dt className="text-muted-foreground">{t('keepalive.t032')}</dt><dd>{debug.usb?t('keepalive.t031'):t('device.t151')}</dd></div>
    </dl>
   </div>

   {autostart&&<div className="rounded-xl border bg-secondary/30 p-4 mt-4">
    <h4 className="text-sm font-medium">{t('keepalive.t033')}</h4>
    <dl className="mt-3 grid gap-x-6 gap-y-2 text-sm sm:grid-cols-2">
     <div className="flex justify-between gap-3"><dt className="text-muted-foreground">{t('keepalive.t001')}</dt><dd>{!autostart.known?t('device.t136'):autostart.bootBroadcast?t('keepalive.t034'):t('keepalive.t035')}</dd></div>
     <div className="flex justify-between gap-3"><dt className="text-muted-foreground">{t('keepalive.t036')}</dt><dd>{autostart.via?(VIA[autostart.via]||autostart.via):t('keepalive.t037')}</dd></div>
     <div className="flex justify-between gap-3"><dt className="text-muted-foreground">{t('keepalive.t038')}</dt><dd>{Number(autostart.startedAfterSeconds)>=0?t('keepalive.t039', { p1: Math.round(Number(autostart.startedAfterSeconds)) }):t('keepalive.t037')}</dd></div>
     <div className="flex justify-between gap-3"><dt className="text-muted-foreground">{t('keepalive.t040')}</dt><dd>{uptime(Number(autostart.uptimeMinutes))}</dd></div>
    </dl>
    {autostart.pending&&<p className="mt-3 rounded-lg bg-amber-600/10 px-3 py-2 text-xs leading-5 text-amber-700 dark:text-amber-400">{t('keepalive.t041')}</p>}
    {!autostart.known&&<p className="mt-3 text-xs leading-5 text-muted-foreground">{t('keepalive.t042')}</p>}
   </div>}

   <div className="rounded-xl border border-amber-600/25 bg-amber-600/5 p-4 mt-4">
    <h4 className="text-sm font-medium">{t('keepalive.t043')}</h4>
    <p className="mt-2 text-sm leading-6 text-muted-foreground">{brandTip(data)}</p>
    <p className="mt-2 text-xs leading-5 text-muted-foreground">{t('keepalive.t044')}</p>
   </div>

   {!!data.monitor?.lastError&&<Row title={t('device.t145')} note={data.monitor.lastError}><span className="text-xs text-muted-foreground">{t('keepalive.t045')}</span></Row>}

   <div className="flex flex-wrap gap-2 pt-4">
    <Button variant="outline" onClick={()=>device.refetch()} disabled={device.isFetching}><RefreshCw className={device.isFetching?'animate-spin':''}/>{device.isFetching?t('keepalive.t046'):t('keepalive.t047')}</Button>
    <Button variant="ghost" onClick={copy}><Copy/>{t('keepalive.t048')}</Button>
    <Button variant="ghost" onClick={openSystemSettings}><Settings/>{t('keepalive.t049')}</Button>
   </div>
   {data.keepalive&&<p className="mt-3 text-xs leading-5 text-muted-foreground">{t('keepalive.t050')}{[data.keepalive.manufacturer,data.keepalive.model].filter(Boolean).join(' ')||t('keepalive.t051')} · Android {data.keepalive.android||t('keepalive.t008')} {t('keepalive.t052')}{data.version}</p>}
  </>}
  </div>
 </Panel>;
}