import { extractEmbeddedListen } from './question-import-parsers.ts';

function normalizeDocLanguage(raw:string):string{
 const v=raw.trim();
 const lower=v.toLowerCase();
 if(!v)return '';
 if(['zh-cn','zh-hk','zh-tw','en-us','en-gb'].includes(lower)){
  return lower.slice(0,2)+'-'+lower.slice(3).toUpperCase();
 }
 if(lower==='en'||v==='英语'||v==='英文'||v==='美式英语')return 'en-US';
 if(v==='英式英语')return 'en-GB';
 if(lower==='zh'||v==='中文'||v==='普通话')return 'zh-CN';
 if(v==='粤语')return 'zh-HK';
 return '';
}

function looksEnglishListen(text:string):boolean{
 return /[A-Za-z]/.test(text)&&!/[\u4e00-\u9fff]/.test(text);
}

export function parseQuestionText(text:string):any[]{
 const normalized=text.replace(/\r/g,'').replace(/^\uFEFF/,'').trim();
 if(!normalized)throw new Error('文档没有可提取的文字；扫描版 PDF 请先转为文字。');
 const chunks=normalized.split(/\n(?=\s*(?:\d+[.、．)]|【\d+】)\s*)/).filter(Boolean);
 const questions:any[]=[];const failures:number[]=[];
 chunks.forEach((chunk,index)=>{
  const answer=chunk.match(/(?:^|\n)\s*(?:参考答案|正确答案|答案)\s*[:：]\s*([^\n]+)/);
  if(!answer){failures.push(index+1);return;}
  let body=chunk.slice(0,answer.index).replace(/^\s*(?:\d+[.、．)]|【\d+】)\s*/,'').trim();
  const afterAnswer=chunk.slice((answer.index||0)+answer[0].length);
  const tip=chunk.match(/(?:^|\n)\s*(?:解析|解答)\s*[:：]\s*([\s\S]*)/);
  let listen='';
  let language='';
  const listenLabel='(?:听力原文|听力文本|听力内容|听力材料|朗读原文|朗读内容|朗读文本|录音原文|录音内容|录音文本|录音材料|播放内容|语音内容|音频原文|音频文本|音频内容|audio\\s*script|listening\\s*text|listen\\s*text|audio\\s*text|listening|transcript|script|听力|朗读)';
  // 不把 A: / B: 当作选项终止边界，避免英文听力对话说话人 A:/B: 截断听力原文并被误拆为选项
  const listenStop='(?=\\n\\s*(?:[A-H][.、．)]|(?:朗读语言|语言|参考答案|正确答案|答案|解析|解答|问题|题目|题干)\\s*[:：]|(?:请|听录音|根据(?:录音|听力|对话|短文)|Listen\\b))|$)';
  const listenLineRe=new RegExp(`(?:^|\\n)\\s*(?:[【\\[]\\s*${listenLabel}\\s*[】\\]]\\s*[:：]?|${listenLabel}\\s*[:：])\\s*\\n?([\\s\\S]*?)${listenStop}`,'i');
  const langLineRe=/(?:^|\n)\s*(?:朗读语言|语言)\s*[:：]\s*([^\n]+)/;
  const lm=body.match(listenLineRe)||afterAnswer.match(listenLineRe);
  if(lm){
   listen=lm[1].trim().slice(0,1000);
   body=body.replace(listenLineRe,'').trim();
  }
  const lgm=body.match(langLineRe)||afterAnswer.match(langLineRe);
  if(lgm){
   language=normalizeDocLanguage(lgm[1]);
   body=body.replace(langLineRe,'').trim();
  }
  // 兼容旧版 WebView（不依赖 String.prototype.matchAll），并优先按完整选项序列匹配，避免题干内嵌几何点 A、B、C 或对话 A: 误拆
  const findMatches=(re:RegExp,src:string)=>{
   const out:Array<{index:number;text:string;letter:string}>=[];
   let m:RegExpExecArray|null;
   while((m=re.exec(src))!==null){
    out.push({index:m.index,text:m[0],letter:m[1]});
    if(m[0].length===0)re.lastIndex++;
   }
   return out;
  };
  const lineOptMatches=findMatches(/(?:^|\n)\s*([A-H])[.、．:：)]\s*/g,body);
  const inlineOptMatches=findMatches(/(?:^|\n|\s+)([A-H])[.．)]\s*/g,body);
  const pickMonotonic=(list:Array<{index:number;text:string;letter:string}>)=>{
   const start=list.findIndex(x=>x.letter==='A');
   if(start<0)return [] as Array<{index:number;text:string;letter:string}>;
   const seq=[list[start]];
   for(let i=start+1;i<list.length;i++){
    const prevCode=seq[seq.length-1].letter.charCodeAt(0);
    const curCode=list[i].letter.charCodeAt(0);
    if(curCode===prevCode+1)seq.push(list[i]);
   }
   return seq;
  };
  const lineSeq=pickMonotonic(lineOptMatches);
  const inlineSeq=pickMonotonic(inlineOptMatches);
  const matches=lineSeq.length>=2?lineSeq:inlineSeq;
  const raw=answer[1].trim();
  const tipText=tip?.[1].replace(listenLineRe,'').replace(langLineRe,'').trim()||'';
  const q:any={q:body,difficulty:2,tip:tipText};
  if(matches.length>=2){
   q.q=body.slice(0,matches[0].index).trim();
   q.a=matches.map((m,i)=>body.slice(m.index+m.text.length,matches[i+1]?.index??body.length).trim());
   const letters=raw.toUpperCase().replace(/[\s,，、;；]/g,'');
   if(!/^[A-H]+$/.test(letters)){failures.push(index+1);return;}
   const indices=[...new Set(letters.split('').map(letter=>matches.findIndex(m=>m.letter===letter)))];
   if(indices.some(i=>i<0)){failures.push(index+1);return;}
   q.type=indices.length>1?'multiple':'single';
   if(q.type==='multiple')q.correctIndices=indices;else q.k=indices[0];
  }else if(['正确','错误','对','错','√','×'].includes(raw)){
   q.type='boolean';q.a=['正确','错误'];q.k=['正确','对','√'].includes(raw)?0:1;
  }else {q.type='text';q.answers=raw.split(/[|｜]/).map(s=>s.trim()).filter(Boolean);}
  const embedded=extractEmbeddedListen(q.q);
  if(embedded.listen){
   if(!listen)listen=embedded.listen;
   q.q=embedded.q;
  }
  if(listen){
   q.listen=listen;
   if(!q.q)q.q='听录音作答';
   if(!language&&looksEnglishListen(listen))language='en-US';
  }
  if(language)q.language=language;
  if(!q.q){failures.push(index+1);return;}questions.push(q);
 });
 if(failures.length)throw new Error(`第 ${failures.slice(0,5).join('、')} 段无法识别。每题请用“1. 题干”、A./B. 选项、“答案：A”（多选 AB，填空直接写答案）、“解析：…”的格式。可编辑后重新解析。`);
 if(!questions.length)throw new Error('没有识别到题目，请检查文档格式。');
 return questions;
}

/** 兼容老版本 Android WebView（Chrome < 76 缺少 Blob.text / arrayBuffer） */
export function readFileText(file:File):Promise<string>{
 if(typeof file.text==='function')return file.text();
 return new Promise((resolve,reject)=>{
  const reader=new FileReader();
  reader.onload=()=>resolve(typeof reader.result==='string'?reader.result:'');
  reader.onerror=()=>reject(new Error('文件读取失败，请重试'));
  reader.readAsText(file);
 });
}

export function readFileArrayBuffer(file:File):Promise<ArrayBuffer>{
 if(typeof file.arrayBuffer==='function')return file.arrayBuffer();
 return new Promise((resolve,reject)=>{
  const reader=new FileReader();
  reader.onload=()=>resolve(reader.result instanceof ArrayBuffer?reader.result:new ArrayBuffer(0));
  reader.onerror=()=>reject(new Error('文件读取失败，请重试'));
  reader.readAsArrayBuffer(file);
 });
}

export async function extractDocument(file:File):Promise<string>{
 const extension=file.name.split('.').pop()?.toLowerCase();
 if(extension==='doc'){
  throw new Error('暂不支持旧版 .doc 格式，请先在 Word / WPS 中另存为 .docx 或 PDF，或直接复制题目文字粘贴。');
 }
 if(extension==='docx'){
  const mammoth=await import('mammoth/mammoth.browser');
  const result=await mammoth.extractRawText({arrayBuffer:await readFileArrayBuffer(file)});
  return result.value;
 }
 if(extension==='pdf'){
  const pdf=await import('pdfjs-dist');
  const worker=await import('pdfjs-dist/build/pdf.worker.min.mjs?url');
  pdf.GlobalWorkerOptions.workerSrc=worker.default;
  const document=await pdf.getDocument({data:new Uint8Array(await readFileArrayBuffer(file)),isEvalSupported:false}).promise;
  try{
   if(document.numPages>150)throw new Error('文档超过 150 页，请拆分导入。');
   const pages:string[]=[];
   for(let page=1;page<=document.numPages;page++){
    const content=await(await document.getPage(page)).getTextContent();
    pages.push(content.items.map((item:any)=>item.str+(item.hasEOL?'\n':' ')).join(''));
   }
   return pages.join('\n');
  }finally{await document.destroy();}
 }
 const text=(await readFileText(file)).replace(/^\uFEFF/,'');
 if(/\u0000/.test(text.slice(0,8192))){
  throw new Error('暂不支持该文件格式，请选择 .docx、PDF、JSON 或纯文本文件。');
 }
 return text;
}
