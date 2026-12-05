import {useEffect,useRef,useState} from 'react';
import {useMutation,useQuery,useQueryClient} from '@tanstack/react-query';
import {toast} from 'sonner';
import {api} from './api';
import {Accordion,AccordionContent,AccordionItem,AccordionTrigger} from '@/components/ui/accordion';
import {SaveStatus,type SaveState} from '@/components/ui/save-status';
import {Button} from '@/components/ui/button';
import {Card,CardContent} from '@/components/ui/card';
import {Checkbox} from '@/components/ui/checkbox';
import {Field,FieldContent,FieldDescription,FieldError,FieldGroup,FieldLabel,FieldLegend,FieldSet,FieldTitle} from '@/components/ui/field';
import {Input} from '@/components/ui/input';
import {Separator} from '@/components/ui/separator';
import {Textarea} from '@/components/ui/textarea';
import {Switch} from '@/components/ui/switch';
import {NumberValueButton} from '@/components/rules/RulePrimitives';
import {useViewPref} from '@/lib/view-prefs';

const typeOptions:[string,string][]=[['single','单选'],['multiple','多选'],['boolean','判断'],['text','填空'],['subjective','主观题']];
const inIntRange=(v:unknown,min:number,max:number)=>{const n=Number(v);return v!==''&&v!==null&&v!==undefined&&Number.isInteger(n)&&n>=min&&n<=max;};

export default function BankAutomationPanel({sessionId}:{sessionId:number}){
 const client=useQueryClient();
 const query=useQuery({queryKey:['bankAutomation',sessionId],queryFn:()=>api('/api/bank-automation'),refetchInterval:5000});
 const [accordionValue,setAccordionValue]=useViewPref<string>('bank.automationOpen','');
 const [dirty,setDirty]=useState(false),[form,setForm]=useState<any>({sources:[],autoAi:false,minimum:30,batch:10,masteryAttempts:5,masteryAccuracy:90,topic:'',types:['single','text']});
 const [saveError,setSaveError]=useState(''),[failedSignature,setFailedSignature]=useState('');
 const signature=JSON.stringify(form);
 const latestSignature=useRef(signature);
 latestSignature.current=signature;
 useEffect(()=>{if(query.data&&!dirty)setForm((old:any)=>({...old,...query.data}));},[query.data,dirty]);
 const field=(key:string,value:any)=>{setDirty(true);setSaveError('');setForm((f:any)=>({...f,[key]:value}));};
 const save=useMutation({
  mutationFn:(body:any)=>api('/api/bank-automation','PUT',body),
  onMutate:()=>setSaveError(''),
  onSuccess:(r,body)=>{
   client.setQueryData(['bankAutomation',sessionId],r);
   if(latestSignature.current===JSON.stringify(body)){
    setForm((old:any)=>({...old,...r}));
    setDirty(false);
    setFailedSignature('');
   }
  },
  onError:(e:any,body)=>{
   setSaveError(e?.message||'自动保存失败，请重试');
   setFailedSignature(JSON.stringify(body));
   toast.error(e.message);
  },
 });
 const types:string[]=form.types||[];
 const trimmedSources=(form.sources||[]).map((s:any)=>({name:String(s?.name||'').trim(),url:String(s?.url||'').trim()}));
 const hasDraftSource=trimmedSources.some((s:any)=>!s.name||!s.url);
 const sourceNameTooLong=trimmedSources.some((s:any)=>s.name.length>40);
 const sourceInvalidUrl=trimmedSources.some((s:any)=>s.url&&!/^https?:\/\/\S+/.test(s.url));
 const sourceDupName=new Set(trimmedSources.map((s:any)=>s.name).filter(Boolean)).size!==trimmedSources.filter((s:any)=>s.name).length;
 const sourceDupUrl=new Set(trimmedSources.map((s:any)=>s.url).filter(Boolean)).size!==trimmedSources.filter((s:any)=>s.url).length;
 const sourcesValid=!hasDraftSource&&!sourceNameTooLong&&!sourceInvalidUrl&&!sourceDupName&&!sourceDupUrl;
 const missingTopic=!!form.autoAi&&!String(form.topic||'').trim();
 const topicTooLong=String(form.topic||'').trim().length>2000;
 // 即使出题范围尚未填写，也允许先保存「自动补题」开关，填好范围与模型 API 后自动生效
 const valid=sourcesValid&&inIntRange(form.minimum,1,500)&&inIntRange(form.batch,1,20)&&inIntRange(form.masteryAttempts,1,100)&&inIntRange(form.masteryAccuracy,50,100)&&!topicTooLong&&(!form.autoAi||types.length>0);
 useEffect(()=>{if(!dirty||!valid||save.isPending||failedSignature===signature)return;const timer=window.setTimeout(()=>save.mutate(form),800);return()=>window.clearTimeout(timer);},[signature,dirty,valid,save.isPending,failedSignature]);
 const sync=useMutation({
  mutationFn:()=>api('/api/bank-automation/sync','POST',{}),
  onSuccess:()=>{
   client.invalidateQueries({queryKey:['bankAutomation',sessionId]});
   client.invalidateQueries({queryKey:['bank']});
   client.invalidateQueries({queryKey:['bank-meta']});
   toast.message('已开始同步，完成后可刷新题库');
  },
  onError:(e:any)=>toast.error(e.message),
 });
 const status=query.data?.status;
 const saveState:SaveState=save.isPending?'saving':saveError?'error':dirty?(valid?'pending':'saved'):'saved';
 return <Card className="mt-3 gap-0 overflow-hidden py-0 shadow-none">
  <Accordion type="single" collapsible value={accordionValue} onValueChange={setAccordionValue}>
   <AccordionItem value="automation" className="border-0">
   <AccordionTrigger className="px-4 py-3.5 hover:no-underline">
    <span className="me-auto text-start text-sm font-semibold">远程题库与自动补题</span>
    <SaveStatus state={saveState}/>
   </AccordionTrigger>
   <AccordionContent className="border-t p-0">
   <CardContent className="p-4 sm:p-5">
    <FieldGroup className="gap-4">
    <FieldSet className="gap-2.5">
     <div className="flex items-center justify-between gap-2">
      <div className="min-w-0">
       <FieldLegend className="mb-0">远程 JSON 题库</FieldLegend>
       <FieldDescription className="mt-0.5 text-xs">每 15 分钟同步，移除来源后已下载题目保留在本地。</FieldDescription>
      </div>
      <Button type="button" variant="outline" size="sm" className="shrink-0" disabled={form.sources.length>=20} onClick={()=>field('sources',[...form.sources,{name:'',url:'',enabled:true}])}>添加来源</Button>
     </div>
     {form.sources.length>0&&<div className="space-y-2">
      {form.sources.map((source:any,i:number)=><div key={i} className="grid gap-2 rounded-xl border border-border/60 bg-muted/20 p-3 lg:grid-cols-[9rem_minmax(0,1fr)_auto_auto] lg:items-center">
       <Input aria-label="远程题库名称" placeholder="名称" value={source.name} onChange={e=>field('sources',form.sources.map((s:any,j:number)=>i===j?{...s,name:e.target.value}:s))}/>
       <Input aria-label="远程 JSON 地址" placeholder="https://…/questions.json" value={source.url} onChange={e=>field('sources',form.sources.map((s:any,j:number)=>i===j?{...s,url:e.target.value}:s))}/>
       <Field orientation="horizontal" className="w-auto gap-2"><Checkbox id={`source-enabled-${i}`} checked={source.enabled!==false} onCheckedChange={checked=>field('sources',form.sources.map((s:any,j:number)=>i===j?{...s,enabled:checked===true}:s))}/><FieldLabel htmlFor={`source-enabled-${i}`} className="font-normal">启用</FieldLabel></Field>
       <Button type="button" variant="ghost" size="sm" onClick={()=>field('sources',form.sources.filter((_:any,j:number)=>i!==j))}>移除来源</Button>
      </div>)}
     </div>}
     {hasDraftSource&&<FieldDescription className="text-xs text-amber-600 dark:text-amber-400">请填写完整的远程题库名称（1–40 字）和 http/https 地址，填完后会自动保存。</FieldDescription>}
     {sourceNameTooLong&&<FieldError>远程题库名称不能超过 40 个字</FieldError>}
     {sourceInvalidUrl&&<FieldError>远程地址须以 http:// 或 https:// 开头</FieldError>}
     {sourceDupName&&<FieldError>远程题库名称不能重复</FieldError>}
     {sourceDupUrl&&<FieldError>同一远程地址只能配置一次</FieldError>}
    </FieldSet>

    <Separator/>

    <FieldSet className="gap-0">
     <Field orientation="horizontal" className="items-center justify-between py-2.5">
      <FieldContent><FieldTitle className="text-sm font-semibold">题目掌握后自动补题</FieldTitle></FieldContent>
      <Switch aria-label="题目掌握后自动补题" className="w-8! shrink-0" checked={!!form.autoAi} onCheckedChange={v=>field('autoAi',v)}/>
     </Field>
     {form.autoAi&&<>
      <Field orientation="horizontal" className="items-center justify-between border-t border-border/60 py-3"><FieldContent><FieldTitle>最少启用题数</FieldTitle></FieldContent><NumberValueButton label="最少启用题数" value={Number(form.minimum)||30} min={1} max={500} unit="题" presets={[10,20,30,50,100]} onChange={v=>field('minimum',v)}/></Field>
      <Field orientation="horizontal" className="items-center justify-between border-t border-border/60 py-3"><FieldContent><FieldTitle>每批补充题数</FieldTitle></FieldContent><NumberValueButton label="每批补充题数" value={Number(form.batch)||10} min={1} max={20} unit="题" presets={[5,10,15,20]} onChange={v=>field('batch',v)}/></Field>
      <Field orientation="horizontal" className="items-center justify-between border-t border-border/60 py-3"><FieldContent><FieldTitle>至少作答次数</FieldTitle></FieldContent><NumberValueButton label="至少作答次数" value={Number(form.masteryAttempts)||5} min={1} max={100} unit="次" presets={[3,5,8,10,15]} onChange={v=>field('masteryAttempts',v)}/></Field>
      <Field orientation="horizontal" className="items-center justify-between border-t border-border/60 py-3"><FieldContent><FieldTitle>掌握正确率</FieldTitle></FieldContent><NumberValueButton label="掌握正确率" value={Number(form.masteryAccuracy)||90} min={50} max={100} unit="%" presets={[70,80,85,90,95,100]} onChange={v=>field('masteryAccuracy',v)}/></Field>
      <Field orientation="responsive" className="border-t border-border/60 py-3">
       <FieldContent><FieldTitle>补题题型</FieldTitle>{form.autoAi&&types.length===0&&<FieldError>请至少选择一种题型</FieldError>}</FieldContent>
       <div className="flex flex-wrap gap-x-4 gap-y-2">
        {typeOptions.map(([value,label])=><Field key={value} orientation="horizontal" className="w-auto gap-2">
         <Checkbox id={`auto-type-${value}`} checked={types.includes(value)} onCheckedChange={checked=>field('types',checked?[...types,value]:types.filter((t:string)=>t!==value))}/>
         <FieldLabel htmlFor={`auto-type-${value}`} className="font-normal">{label}</FieldLabel>
        </Field>)}
       </div>
      </Field>
      <div className="space-y-1.5 border-t border-border/60 pt-3">
       <Textarea aria-label="自动补题范围" placeholder="例如：四年级上册数学，分数基础，附解析" value={form.topic} onChange={e=>field('topic',e.target.value)}/>
       {missingTopic&&<FieldDescription className="text-xs text-amber-600 dark:text-amber-400">开关已记住；填好出题范围并配置模型 API 后将在题量不足时自动补题。</FieldDescription>}
       {topicTooLong&&<FieldError>出题范围不能超过 2000 个字</FieldError>}
      </div>
     </>}
    </FieldSet>

    <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
     <div className="min-w-0 space-y-0.5 text-xs text-muted-foreground">
      {status?.at&&<p className="tabular-nums">上次执行：{new Date(status.at).toLocaleString()} {status.message||''}</p>}
      {(status?.sources||[]).map((s:any)=><p key={s.name}>{s.name}：{s.ok?`同步 ${s.imported} 题`:s.message}</p>)}
      {status?.generated!==undefined&&<p>自动补题 {status.generated} 题；暂停已掌握 {status.pausedMastered||0} 题</p>}
     </div>
     <Button type="button" variant="outline" size="sm" className="ms-auto shrink-0" disabled={dirty||sync.isPending||query.data?.running} onClick={()=>sync.mutate()}>{query.data?.running?'同步中…':'立即同步 / 补题'}</Button>
    </div>
    </FieldGroup>
   </CardContent>
   </AccordionContent>
   </AccordionItem>
  </Accordion>
 </Card>;
}
