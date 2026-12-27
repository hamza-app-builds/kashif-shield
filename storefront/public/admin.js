/* Kashif Shield Admin Console — session-only credentials, DOM-safe rendering. */
(() => {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const state = { api: '', token: '', records: [], preview: null, sqliteDb: null, sqliteTables: [] };
  const SESSION_TOKEN = 'kashif_admin_token';
  const SESSION_API = 'kashif_admin_api';
  const SESSION_SNAPSHOT = 'kashif_snapshot_build';
  const esc = (v) => String(v ?? '');
  function msg(id, text, kind='') { const el=$(id); el.textContent=text; el.className='message '+kind; }
  function apiUrl(path) { return state.api.replace(/\/+$/,'') + path; }
  async function api(path, options={}) {
    const headers = new Headers(options.headers || {});
    headers.set('X-Admin-Token', state.token);
    if (options.body && !headers.has('Content-Type')) headers.set('Content-Type','application/json');
    const res = await fetch(apiUrl(path), {...options, headers, cache:'no-store'});
    const data = await res.json().catch(()=>({error:'استجابة غير مفهومة من الخادم'}));
    if (!res.ok) throw new Error(data.error || ('HTTP '+res.status));
    return data;
  }
  function setConnected(on) {
    $('connection-state').textContent=on?'متصل بالخادم':'غير متصل';
    $('connection-state').className='status '+(on?'online':'offline');
  }
  function showAdmin() {
    $('login-panel').classList.add('hidden'); $('admin-app').classList.remove('hidden'); $('logout').classList.remove('hidden');
    $('session-info').textContent='جلسة مدير نشطة في علامة التبويب الحالية. المفتاح لا يُحفظ في التخزين الدائم.';
  }
  function logout() {
    sessionStorage.removeItem(SESSION_TOKEN); sessionStorage.removeItem(SESSION_API); sessionStorage.removeItem(SESSION_SNAPSHOT);
    state.token=''; state.api=''; state.records=[]; state.preview=null; setConnected(false);
    $('admin-app').classList.add('hidden'); $('login-panel').classList.remove('hidden'); $('logout').classList.add('hidden');
    $('admin-token').value=''; $('session-info').textContent='لا توجد جلسة مدير نشطة.';
  }
  $('login').addEventListener('click', async()=>{
    state.api=$('api-url').value.trim().replace(/\/+$/,''); state.token=$('admin-token').value.trim();
    if(!/^https:\/\//i.test(state.api)){msg('login-message','أدخل رابط HTTPS صحيحًا.','error');return;}
    if(state.token.length<12){msg('login-message','مفتاح الإدارة غير صالح أو قصير.','error');return;}
    try {
      await api('/api/v1/admin/analytics');
      sessionStorage.setItem(SESSION_TOKEN,state.token); sessionStorage.setItem(SESSION_API,state.api);
      setConnected(true); showAdmin(); msg('login-message','تم التحقق من صلاحية المدير.','success'); await loadOverview();
    } catch(e) { setConnected(false); msg('login-message',e.message,'error'); }
  });
  $('logout').addEventListener('click',logout); $('clear-session').addEventListener('click',logout);
  document.querySelectorAll('.nav-btn').forEach(b=>b.addEventListener('click',()=>{
    document.querySelectorAll('.nav-btn').forEach(x=>x.classList.toggle('active',x===b));
    document.querySelectorAll('.view').forEach(x=>x.classList.toggle('active',x.id==='view-'+b.dataset.view));
    if(b.dataset.view==='datasets') loadDatasets().catch(showError);
    if(b.dataset.view==='moderation') loadModeration().catch(showError);
    if(b.dataset.view==='family') loadFamily().catch(showError);
    if(b.dataset.view==='system') runHealth().catch(showError);
  }));
  function showError(e){ setConnected(false); alert('تعذر إتمام العملية: '+e.message); }
  async function finishSnapshotBuild(started) {
    if(!started)return null;
    let current=started;
    if(current.snapshot_id)sessionStorage.setItem(SESSION_SNAPSHOT,current.snapshot_id);
    while(current.building && !current.published) {
      const result=await api('/api/v1/admin/datasets/snapshot/next',{
        method:'POST',
        body:JSON.stringify({snapshot_id:current.snapshot_id})
      });
      current=result.snapshot;
      msg('dataset-message','جارٍ إنشاء صفحات المزامنة الآمنة: '
        +(current.next_page||0)+'/'+(current.page_count||0)+' صفحة…');
    }
    if(!current.published)throw new Error(current.error||'لم تكتمل لقطة المزامنة؛ أعد المحاولة من زر إعادة البناء.');
    sessionStorage.removeItem(SESSION_SNAPSHOT);
    return current;
  }
  function makeTable(headers, rows) {
    const table=document.createElement('table'), thead=document.createElement('thead'), tr=document.createElement('tr');
    headers.forEach(h=>{const th=document.createElement('th');th.textContent=h;tr.append(th)}); thead.append(tr);table.append(thead);
    const tbody=document.createElement('tbody');
    rows.forEach(row=>{const r=document.createElement('tr');row.forEach(cell=>{const td=document.createElement('td'); if(cell instanceof Node)td.append(cell);else td.textContent=esc(cell);r.append(td)});tbody.append(r)});
    table.append(tbody);return table;
  }
  function statCards(target, items) { const box=$(target);box.replaceChildren();items.forEach(([n,l])=>{const c=document.createElement('div');c.className='stat';const b=document.createElement('b');b.textContent=Number(n||0).toLocaleString('en-US');const s=document.createElement('span');s.textContent=l;c.append(b,s);box.append(c)}); }
  async function loadOverview(){
    const d=await api('/api/v1/admin/analytics'),s=d.summary||{};
    statCards('overview-stats',[[s.total_callers,'إجمالي الأرقام'],[s.verified_callers,'أرقام موثقة'],[s.flagged_scams,'أرقام عالية الخطورة'],[s.total_lookups,'عمليات البحث'],[s.active_family_links,'روابط العائلة النشطة'],[s.pending_submissions,'طلبات تنتظر المراجعة']]);
    $('top-scams').replaceChildren(makeTable(['الرقم','الاسم','البلاغات','درجة الخطر'],(d.top_reported_scams||[]).map(x=>[x.phone,x.name_ar,x.report_count,(x.spam_score||0)+'%'])));
    $('top-lookups').replaceChildren(makeTable(['الرقم','عدد مرات البحث'],(d.top_searched_numbers||[]).map(x=>[x.phone,x.searches])));
    setConnected(true);
  }
  $('refresh-overview').addEventListener('click',()=>loadOverview().catch(showError));

  function parseDelimited(text, delimiter) {
    const rows=[]; let row=[],cell='',quoted=false;
    for(let i=0;i<text.length;i++){const ch=text[i],next=text[i+1];
      if(ch==='"'&&quoted&&next==='"'){cell+='"';i++;}
      else if(ch==='"'){quoted=!quoted;}
      else if(ch===delimiter&&!quoted){row.push(cell);cell='';}
      else if((ch==='\n'||ch==='\r')&&!quoted){if(ch==='\r'&&next==='\n')i++;row.push(cell);if(row.some(v=>v.trim()))rows.push(row);row=[];cell='';}
      else cell+=ch;
    }
    if(cell.length||row.length){row.push(cell);rows.push(row);}
    if(!rows.length)return [];
    const heads=rows.shift().map(h=>h.trim().toLowerCase());
    return rows.map(r=>Object.fromEntries(heads.map((h,i)=>[h,(r[i]||'').trim()])));
  }
  function parseFileText(text, name) {
    const ext=name.split('.').pop().toLowerCase();
    if(ext==='json'||text.trim().startsWith('{')||text.trim().startsWith('[')){const x=JSON.parse(text);return Array.isArray(x)?x:(x.records||[]);}
    return parseDelimited(text,ext==='tsv'?'\t':',');
  }
  async function loadSqlJs() {
    if(window.initSqlJs)return window.initSqlJs;
    await new Promise((resolve,reject)=>{const s=document.createElement('script');s.src='https://cdnjs.cloudflare.com/ajax/libs/sql.js/1.10.3/sql-wasm.js';s.onload=resolve;s.onerror=()=>reject(new Error('تعذر تحميل محرك قراءة SQLite. استخدم CSV أو JSON إذا لم يتوفر الإنترنت.'));document.head.append(s);});
    return window.initSqlJs;
  }
  $('ds-file').addEventListener('change',async ev=>{
    state.records=[];state.preview=null;state.sqliteDb=null;$('publish-dataset').disabled=true;$('sqlite-options').classList.add('hidden');
    const f=ev.target.files?.[0];if(!f)return;
    if(f.size>5*1024*1024){msg('dataset-message','حجم الملف أكبر من 5 ميجابايت؛ قسّم القاعدة إلى ملفات أصغر.','error');return;}
    try{
      const ext=f.name.split('.').pop().toLowerCase();
      if(['db','sqlite','sqlite3'].includes(ext)){
        msg('dataset-message','جارٍ قراءة قاعدة SQLite محليًا داخل المتصفح…');
        const init=await loadSqlJs(),SQL=await init({locateFile:file=>'https://cdnjs.cloudflare.com/ajax/libs/sql.js/1.10.3/'+file});
        state.sqliteDb=new SQL.Database(new Uint8Array(await f.arrayBuffer()));
        const q=state.sqliteDb.exec("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name");
        state.sqliteTables=(q[0]?.values||[]).map(x=>String(x[0]));
        if(!state.sqliteTables.length)throw new Error('لم يتم العثور على جداول في ملف SQLite.');
        $('sqlite-table').replaceChildren(...state.sqliteTables.map(n=>{const o=document.createElement('option');o.value=n;o.textContent=n;return o;}));
        $('sqlite-options').classList.remove('hidden'); extractSqliteTable(); msg('dataset-message','تم فتح قاعدة SQLite محليًا. اختر الجدول المطلوب ثم نفّذ المعاينة.','success');
      } else {
        state.records=parseFileText(await f.text(),f.name);
        $('ds-text').value=JSON.stringify(state.records);
        msg('dataset-message','تم تحميل '+state.records.length.toLocaleString('en-US')+' سجل من الملف.','success');
      }
    }catch(e){msg('dataset-message',e.message,'error');}
  });
  function extractSqliteTable(){
    if(!state.sqliteDb)return;
    const table=$('sqlite-table').value;
    if(!state.sqliteTables.includes(table))return;
    const safe=table.replace(/"/g,'""');
    const q=state.sqliteDb.exec('SELECT * FROM "'+safe+'"');
    if(!q.length){state.records=[];return;}
    const cols=q[0].columns;state.records=q[0].values.map(row=>Object.fromEntries(cols.map((c,i)=>[c,row[i]??''])));
    $('ds-text').value='';msg('dataset-message','تم استخراج '+state.records.length.toLocaleString('en-US')+' سجل من الجدول '+table+'.','success');
  }
  $('sqlite-table').addEventListener('change',extractSqliteTable);
  $('ds-text').addEventListener('input',()=>{
    state.records=[];state.preview=null;$('publish-dataset').disabled=true;
  });
  $('preview-dataset').addEventListener('click',async()=>{
    try{
      if(!state.records.length)state.records=parseFileText($('ds-text').value,'upload.json');
      if(!state.records.length)throw new Error('لا توجد سجلات قابلة للقراءة.');
      if(state.records.length>2000)throw new Error('الحد الأقصى 2,000 سجل في الدفعة الواحدة لتوافق حدود D1 المجانية. قسّم الملف إلى دفعات أصغر.');
      if(!$('ds-name').value.trim()||!$('ds-source').value.trim()||!$('ds-license').value.trim())throw new Error('اسم القاعدة والمصدر والترخيص حقول إلزامية.');
      if(!$('legal-confirm').checked)throw new Error('يجب تأكيد امتلاك حق استخدام البيانات.');
      msg('dataset-message','جارٍ فحص الملف على الخادم دون حفظ أو نشر…');
      const data=await api('/api/v1/admin/datasets/preview',{method:'POST',body:JSON.stringify({name:$('ds-name').value,source:$('ds-source').value,license:$('ds-license').value,default_country:$('ds-country').value,records:state.records})});
      state.preview=data; $('publish-dataset').disabled=!(data.stats?.cleanCount>0);
      const s=data.stats||{};
      const box=$('dataset-preview');box.className='result';
      box.replaceChildren(makeTable(['المؤشر','العدد'],[['إجمالي السجلات',s.rawCount],['صالحة بعد التنظيف',s.cleanCount],['مرفوضة',s.rejectedInvalidPhone+s.rejectedJunkOrProfane],['مكررة',s.mergedDuplicates??0],['مؤشرات احتيال للمراجعة',s.flaggedScamCount]]));
      const p=document.createElement('p');p.textContent='عينة من السجلات بعد الفلترة (حتى 20 سجل):';box.append(p);
      box.append(makeTable(['الرقم','الاسم','التصنيف','المحافظة','الخطر'],(data.sample||[]).map(r=>[r.phone,r.name_ar,r.category,r.city,(r.spam_score||0)+'%'])));
      msg('dataset-message','اكتملت المعاينة. لم يتم نشر أي سجل حتى الآن.','success');
    }catch(e){state.preview=null;$('publish-dataset').disabled=true;msg('dataset-message',e.message,'error');}
  });
  $('publish-dataset').addEventListener('click',async()=>{
    if(!state.preview||!state.records.length)return;
    if(!confirm('سيتم اعتماد السجلات المقبولة ونشرها في مزامنة العملاء. هل راجعت المصدر والترخيص والمعاينة؟'))return;
    try{
      $('publish-dataset').disabled=true;msg('dataset-message','جارٍ الاعتماد والنشر…');
      const data=await api('/api/v1/admin/datasets/upload',{method:'POST',body:JSON.stringify({name:$('ds-name').value,source:$('ds-source').value,license:$('ds-license').value,default_country:$('ds-country').value,format:'json',records:state.records})});
      // The database import is committed; never allow a second publish click if snapshot building later needs retry.
      state.preview=null;$('publish-dataset').disabled=true;
      const completedSnapshot=await finishSnapshotBuild(data.global_snapshot);
      msg('dataset-message','تم نشر القاعدة وتحديث صفحات المزامنة لكل العملاء. رقم العملية: '+data.dataset_id+' — السجلات المقبولة: '+(data.ai_filter_stats?.cleanCount??0)+' — إجمالي الدليل: '+(completedSnapshot.count??0),'success');
      state.preview=null;await loadDatasets();await loadOverview();
    }catch(e){if(state.preview)$('publish-dataset').disabled=false;msg('dataset-message',e.message,'error');}
  });
  $('clear-dataset').addEventListener('click',()=>{state.records=[];state.preview=null;$('ds-file').value='';$('ds-text').value='';state.sqliteDb=null;$('sqlite-options').classList.add('hidden');$('dataset-preview').textContent='لم تتم معاينة أي ملف.';$('publish-dataset').disabled=true;msg('dataset-message','تم مسح النموذج.');});
  async function loadDatasets(){
    const d=await api('/api/v1/admin/datasets');
    const rows=(d.datasets||[]).map(x=>{const btn=document.createElement('button');btn.className='btn danger';btn.textContent='تراجع';btn.addEventListener('click',async()=>{if(!confirm('سيتم التراجع عن هذه الدفعة واستعادة السجلات السابقة إن أمكن. متابعة؟'))return;try{const result=await api('/api/v1/admin/datasets/'+encodeURIComponent(x.id),{method:'DELETE'});if(result.global_snapshot)await finishSnapshotBuild(result.global_snapshot);await loadDatasets();await loadOverview();}catch(e){alert(e.message);}});return [x.name,x.source||x.source_type,x.license||'—',x.clean_count,x.status,new Date(x.uploaded_at*1000).toLocaleString('ar-EG'),btn];});
    $('dataset-list').replaceChildren(makeTable(['اسم القاعدة','المصدر','الترخيص','السجلات','الحالة','تاريخ الرفع','إجراء'],rows));setConnected(true);
  }
  $('reload-datasets').addEventListener('click',()=>loadDatasets().catch(showError));
  $('rebuild-snapshot').addEventListener('click',async()=>{
    if(!confirm('سيعيد الخادم إنشاء لقطة كاملة من قاعدة الأرقام الحالية لتوزيعها على جميع العملاء. متابعة؟'))return;
    try{
      const pendingSnapshotId=sessionStorage.getItem(SESSION_SNAPSHOT);
      const d=pendingSnapshotId
        ? {snapshot:{snapshot_id:pendingSnapshotId,building:true,published:false}}
        : await api('/api/v1/admin/datasets/rebuild-snapshot',{method:'POST',body:'{}'});
      const completed=await finishSnapshotBuild(d.snapshot);
      msg('dataset-message','تم تحديث حزمة المزامنة لجميع العملاء. السجلات المنشورة: '+(completed.count??0),'success');
    }catch(e){msg('dataset-message',e.message,'error');}
  });

  async function loadModeration(){
    const d=await api('/api/v1/admin/submissions?status=pending');
    const rows=(d.submissions||[]).map(x=>{const actions=document.createElement('div');['approved','rejected'].forEach(dec=>{const b=document.createElement('button');b.className='btn '+(dec==='approved'?'primary':'danger');b.textContent=dec==='approved'?'قبول':'رفض';b.addEventListener('click',async()=>{try{await api('/api/v1/admin/submissions/review',{method:'POST',body:JSON.stringify({submission_id:x.id,decision:dec})});await loadModeration();await loadOverview();}catch(e){alert(e.message);}});actions.append(b);});return [x.submission_type,x.phone,x.name_ar||x.notes||'',x.source_channel,x.status,actions];});
    $('moderation-list').replaceChildren(rows.length?makeTable(['النوع','الرقم','الاسم/الملاحظة','المصدر','الحالة','القرار'],rows):document.createTextNode('لا توجد طلبات معلقة حاليًا.'));
  }
  $('reload-moderation').addEventListener('click',()=>loadModeration().catch(showError));

  async function loadFamily(){
    const d=await api('/api/v1/admin/analytics'),s=d.summary||{};
    statCards('family-stats',[[s.active_family_links,'روابط حماية نشطة'],[s.total_family_alerts,'تنبيهات عائلية مسجلة'],[s.pending_submissions,'طلبات تنتظر المراجعة']]);
  }
  $('reload-family').addEventListener('click',()=>loadFamily().catch(showError));

  $('upload-apk').addEventListener('click',async()=>{
    try{
      const file=$('apk-file').files?.[0];
      const slug=$('app-slug').value.trim();
      const version=$('app-version').value.trim();
      if(!file)throw new Error('اختر ملف APK من جهازك أولًا.');
      if(!file.name.toLowerCase().endsWith('.apk'))throw new Error('يجب اختيار ملف بامتداد APK.');
      if(file.size<4||file.size>25*1024*1024)throw new Error('حجم APK يجب أن يكون أقل من 25 ميجابايت.');
      if(!slug||!version)throw new Error('أدخل معرّف التطبيق ورقم الإصدار قبل الرفع.');
      msg('release-message','جارٍ رفع APK إلى R2 والتحقق من بصمته…');
      const data=await api('/api/v1/admin/store/apps/upload',{
        method:'POST',
        headers:{'Content-Type':'application/vnd.android.package-archive','X-App-Slug':slug,'X-App-Version':version},
        body:await file.arrayBuffer()
      });
      $('app-r2-key').value=data.apk_r2_key;
      $('app-sha').value=data.apk_sha256;
      $('app-size').value=data.apk_size_bytes;
      msg('release-message','تم رفع الملف والتحقق من SHA-256. احفظ بيانات الإصدار الآن لإظهاره في المتجر.','success');
    }catch(e){msg('release-message',e.message,'error');}
  });

  $('publish-app').addEventListener('click',async()=>{
    try{
      const payload={slug:$('app-slug').value.trim(),name_ar:$('app-name').value.trim(),latest_version:$('app-version').value.trim(),version_code:Number($('app-vcode').value),apk_r2_key:$('app-r2-key').value.trim(),apk_sha256:$('app-sha').value.trim(),apk_size_bytes:Number($('app-size').value||0),virustotal_url:$('app-vt').value.trim(),description_ar:$('app-description').value,changelog_ar:$('app-changelog').value};
      if(!payload.latest_version||!Number.isInteger(payload.version_code)||payload.version_code<1)throw new Error('رقم الإصدار وVersion Code مطلوبان.');
      if(!payload.apk_r2_key||!payload.apk_sha256||!payload.apk_size_bytes)throw new Error('ارفع ملف APK وتحقق من بصمته قبل نشر الإصدار.');
      if(!/^[a-f0-9]{64}$/i.test(payload.apk_sha256))throw new Error('SHA-256 يجب أن يتكون من 64 رمزًا سداسيًا.');
      const d=await api('/api/v1/admin/store/apps',{method:'POST',body:JSON.stringify(payload)});
      msg('release-message','تم حفظ بيانات الإصدار '+d.slug+'. لم يتم رفع ملف APK نفسه.','success');
    }catch(e){msg('release-message',e.message,'error');}
  });

  async function runHealth(){
    const [res,d]=await Promise.all([
      fetch(apiUrl('/api/v1/health'),{cache:'no-store'}),
      api('/api/v1/admin/audit?limit=30').catch(e=>({error:e.message,logs:[]})),
    ]);
    const health=await res.json();
    const box=$('health-result');box.className='result';box.textContent=JSON.stringify({http_status:res.status,...health},null,2);
    const audit=$('audit-list');
    if(audit) audit.replaceChildren(d.logs?.length?makeTable(['العملية','النوع','المعرّف','التفاصيل','التاريخ'],d.logs.map(x=>[x.action,x.entity_type,x.entity_id,x.details_json,new Date(x.created_at*1000).toLocaleString('ar-EG')])):document.createTextNode(d.error||'لا توجد عمليات مسجلة بعد.'));
    setConnected(res.ok);
  }
  $('run-health').addEventListener('click',()=>runHealth().catch(showError));

  const savedApi=sessionStorage.getItem(SESSION_API),savedToken=sessionStorage.getItem(SESSION_TOKEN);
  if(savedApi&&savedToken){state.api=savedApi;state.token=savedToken;$('api-url').value=savedApi;$('admin-token').value=savedToken;api('/api/v1/admin/analytics').then(()=>{showAdmin();setConnected(true);loadOverview().catch(showError);}).catch(logout);}
})();